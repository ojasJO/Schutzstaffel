package dev.cameramatch.dedicated

import dev.cameramatch.authority.AuthorityClock
import dev.cameramatch.core.Hosting
import dev.cameramatch.protocol.ApproveJoin
import dev.cameramatch.protocol.CalibrationResult
import dev.cameramatch.protocol.CalibrationStatus
import dev.cameramatch.protocol.ClientEnvelope
import dev.cameramatch.protocol.CreateRoom
import dev.cameramatch.protocol.Hello
import dev.cameramatch.protocol.Join
import dev.cameramatch.protocol.Ping
import dev.cameramatch.protocol.ProtocolVersion
import dev.cameramatch.protocol.Ready
import dev.cameramatch.protocol.RejectionReason
import dev.cameramatch.protocol.RequestSnapshot
import dev.cameramatch.protocol.Resume
import dev.cameramatch.protocol.RoomPhase
import dev.cameramatch.protocol.ServerEnvelope
import dev.cameramatch.protocol.Shot
import dev.cameramatch.protocol.StartCalibration
import dev.cameramatch.protocol.Welcome
import dev.cameramatch.transport.RoomHub
import dev.cameramatch.transport.RoomTls
import dev.cameramatch.transport.TlsRoomLink
import dev.cameramatch.transport.TlsRoomListener
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DedicatedLoopbackTest {
    @get:Rule val directory = TemporaryFolder()

    @Test
    fun dedicatedTlsRequiresApprovalAndKeepsRoomsIsolated() = withServer { _, connect ->
        connect().use { owner ->
            val first = owner.create()
            connect().use { other ->
                val second = other.create()
                assertNotEquals(first.roomId, second.roomId)
                assertNotEquals(first.roomLocator, second.roomLocator)
                assertEquals(6, first.roomLocator.length)

                connect().use { guest ->
                    guest.join(first.roomLocator)
                    val request = owner.await { it.hasAdmissionRequested() }.admissionRequested
                    assertEquals(request.requestId, guest.await { it.hasAdmissionPending() }.admissionPending.requestId)
                    other.approve(request.requestId)
                    assertEquals(RejectionReason.REJECTION_REASON_ADMISSION_DENIED, other.await { it.hasError() }.error.reason)
                    owner.approve(request.requestId)
                    val joined = guest.await { it.hasWelcome() }.welcome
                    assertEquals(first.roomId, joined.roomId)
                    assertEquals(2, joined.slot)
                    guest.send { setRequestSnapshot(RequestSnapshot.getDefaultInstance()) }
                    assertEquals(2, guest.await { it.hasSnapshot() }.snapshot.playersCount)
                    other.send { setRequestSnapshot(RequestSnapshot.getDefaultInstance()) }
                    assertEquals(1, other.await { it.hasSnapshot() }.snapshot.playersCount)
                }
            }
        }
    }

    @Test
    fun droppedAcknowledgementResumesSameLifeAndDeadlineIsExclusive() = withServer { clock, connect ->
        connect().use { owner ->
            val room = owner.create()
            val guest = connect()
            val joined = guest.use {
                guest.join(room.roomLocator)
                owner.approve(owner.await { it.hasAdmissionRequested() }.admissionRequested.requestId)
                val initial = guest.await { it.hasWelcome() }.welcome
                val lobby = owner.await { it.hasSnapshot() && it.snapshot.playersCount == 2 }.snapshot
                val ready = Ready.newBuilder().setRosterRevision(lobby.rosterRevision)
                    .setCameraReady(true).setModelReady(true).build()
                owner.control(1, lobby.matchId) { setReady(ready) }
                guest.control(1, lobby.matchId) { setReady(ready) }
                owner.control(2, lobby.matchId) {
                    setStartCalibration(StartCalibration.newBuilder().setRosterRevision(lobby.rosterRevision))
                }
                val status = CalibrationStatus.newBuilder().setRosterRevision(lobby.rosterRevision)
                    .setResult(CalibrationResult.CALIBRATION_RESULT_READY).build()
                owner.control(3, lobby.matchId) { setCalibrationStatus(status) }
                guest.control(2, lobby.matchId) { setCalibrationStatus(status) }
                val timing = owner.await { it.hasMatchStart() }.matchStart
                assertEquals(5000L, timing.startsAtMs)
                clock.set(timing.startsAtMs)
                val shot = Shot.newBuilder().setMatchId(lobby.matchId).setSequence(3)
                    .setShooterLifeId(1).setTargetSlot(1).setTargetLifeId(1).build()
                guest.send { setShot(shot) }
                val received = owner.await { it.hasEvent() && it.event.hasDamage() }.event.damage
                assertEquals(80, received.health)
                assertEquals(20, received.damage)
                // This connection never applies the command result before closing.
                initial
            }
            val paused = owner.await { it.hasSnapshot() && it.snapshot.hasPausedAtMs() }.snapshot
            assertEquals(5000L, paused.pausedAtMs)
            clock.set(6000)

            connect().use { resumed ->
                resumed.send {
                    setResume(Resume.newBuilder().setRoomId(joined.roomId).setReconnectToken(joined.reconnectToken))
                }
                val renewed = resumed.await { it.hasWelcome() }.welcome
                assertEquals(joined.slot, renewed.slot)
                assertEquals(joined.sessionGeneration + 1, renewed.sessionGeneration)
                assertNotEquals(joined.reconnectToken, renewed.reconnectToken)
                val snapshot = resumed.await { it.hasSnapshot() }.snapshot
                assertEquals(3L, snapshot.lastProcessedSequence)
                assertEquals(24, snapshot.playersList.last().ammo)
                assertEquals(1L, snapshot.playersList.last().lifeId)
                assertFalse(snapshot.playersList.last().hasProtectedUntilMs())
                assertEquals(306000L, snapshot.endsAtMs)
                val retry = Shot.newBuilder().setMatchId(snapshot.matchId).setSequence(3)
                    .setShooterLifeId(1).setTargetSlot(1).setTargetLifeId(1).build()
                resumed.send { setShot(retry) }
                val replay = resumed.await { it.hasCommandResult() }.commandResult
                assertEquals(24, replay.ammo)
                assertTrue(replay.accepted)

                clock.set(snapshot.endsAtMs)
                resumed.send { setShot(retry.toBuilder().setSequence(4)) }
                val atDeadline = resumed.await { it.hasCommandResult() }.commandResult
                assertFalse(atDeadline.accepted)
                assertEquals(RejectionReason.REJECTION_REASON_WRONG_PHASE, atDeadline.reason)
                resumed.send { setRequestSnapshot(RequestSnapshot.getDefaultInstance()) }
                val results = resumed.await { it.hasSnapshot() && it.snapshot.phase == RoomPhase.ROOM_PHASE_RESULTS }.snapshot
                assertEquals(80, results.playersList.first().health)
                assertEquals(1, results.playersList.last().acceptedShots)
            }

            connect().use { rejected ->
                rejected.send {
                    setResume(Resume.newBuilder().setRoomId(joined.roomId).setReconnectToken(joined.reconnectToken))
                }
                val refusal = rejected.await { it.hasError() }
                assertEquals(RejectionReason.REJECTION_REASON_UNAUTHENTICATED, refusal.error.reason)
            }
        }
    }

    private fun withServer(test: (AtomicLong, () -> Client) -> Unit) {
        val password = UUID.randomUUID().toString()
        val store = directory.root.toPath().resolve("loopback.p12")
        val keytool = Path.of(System.getProperty("java.home"), "bin",
            if (System.getProperty("os.name").startsWith("Windows")) "keytool.exe" else "keytool")
        val process = ProcessBuilder(
            keytool.toString(), "-genkeypair", "-alias", "loopback", "-storetype", "PKCS12",
            "-keystore", store.toString(), "-storepass:env", "CAMERA_MATCH_TEST_PASSWORD",
            "-dname", "CN=localhost", "-ext", "SAN=dns:localhost", "-validity", "2",
            "-keyalg", "EC", "-groupname", "secp256r1", "-noprompt",
        ).redirectErrorStream(true).also {
            it.environment()["CAMERA_MATCH_TEST_PASSWORD"] = password
        }.start()
        try {
            assertTrue("keytool did not complete", process.waitFor(20, TimeUnit.SECONDS))
            assertEquals(process.inputStream.bufferedReader().readText(), 0, process.exitValue())
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }

        val secret = password.toCharArray()
        val tls = RoomTls.serverFromPkcs12(Files.newInputStream(store), secret)
        val serverKeys = KeyStore.getInstance("PKCS12").apply { Files.newInputStream(store).use { load(it, secret) } }
        secret.fill('\u0000')
        val trustStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("loopback", serverKeys.getCertificate("loopback"))
        }
        val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        managers.init(trustStore)
        val clientContext = SSLContext.getInstance("TLS").apply { init(null, managers.trustManagers, null) }
        val clock = AtomicLong()
        RoomHub(Hosting.DEDICATED, idleRoomMs = 600_000, resultsRoomMs = 600_000,
            clock = AuthorityClock(clock::get)).use { hub ->
            TlsRoomListener(hub, tls, InetSocketAddress("127.0.0.1", 0)).use { listener ->
                test(clock) { Client(listener.localPort, clientContext) }
            }
        }
    }

    private class Client(port: Int, context: SSLContext) : AutoCloseable {
        private val received = LinkedBlockingQueue<ServerEnvelope>()
        private val link = TlsRoomLink.connect(
            Socket("127.0.0.1", port), "localhost", context,
            onMessage = { received.add(it) }, onLost = {},
        )

        init {
            send { setHello(Hello.newBuilder().setBuild(1)) }
            send { setPing(Ping.newBuilder().setNonce(1)) }
            await { it.hasPong() && it.pong.nonce == 1L }
        }

        fun create(): Welcome {
            send { setCreateRoom(CreateRoom.getDefaultInstance()) }
            return await { it.hasWelcome() }.welcome
        }

        fun join(locator: String) = send { setJoin(Join.newBuilder().setRoomLocator(locator)) }

        fun approve(request: Long) = send {
            setApproveJoin(ApproveJoin.newBuilder().setRequestId(request).setApproved(true))
        }

        fun control(sequence: Long, match: String, body: ClientEnvelope.Builder.() -> Unit) {
            send {
                setControlSequence(sequence)
                setControlMatchId(match)
                body()
            }
            assertTrue(await { it.hasCommandResult() && it.commandResult.sequence == sequence }.commandResult.accepted)
        }

        fun send(body: ClientEnvelope.Builder.() -> Unit) {
            assertTrue(link.send(ClientEnvelope.newBuilder().setMajor(ProtocolVersion.MAJOR)
                .setMinor(ProtocolVersion.MINOR).apply(body).build()))
        }

        fun await(accepts: (ServerEnvelope) -> Boolean): ServerEnvelope {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4)
            val observed = mutableListOf<ServerEnvelope.BodyCase>()
            while (true) {
                val next = received.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
                    ?: error("Expected TLS message; observed $observed")
                if (accepts(next)) return next
                observed.add(next.bodyCase)
            }
        }

        override fun close() = link.close()
    }
}
