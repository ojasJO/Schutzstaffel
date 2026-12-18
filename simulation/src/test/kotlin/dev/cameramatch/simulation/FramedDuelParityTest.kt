package dev.cameramatch.simulation

import com.google.protobuf.ByteString
import dev.cameramatch.authority.CommandResponse
import dev.cameramatch.core.Command
import dev.cameramatch.core.Hosting
import dev.cameramatch.core.RoomState
import dev.cameramatch.core.Target
import dev.cameramatch.protocol.CalibrationResult
import dev.cameramatch.protocol.CalibrationStatus
import dev.cameramatch.protocol.ClientEnvelope
import dev.cameramatch.protocol.CreateRoom
import dev.cameramatch.protocol.GameplayEvent
import dev.cameramatch.protocol.Hello
import dev.cameramatch.protocol.Join
import dev.cameramatch.protocol.ProtocolVersion
import dev.cameramatch.protocol.Ready
import dev.cameramatch.protocol.RejectionReason
import dev.cameramatch.protocol.Rematch
import dev.cameramatch.protocol.RequestSnapshot
import dev.cameramatch.protocol.RoomPhase
import dev.cameramatch.protocol.ServerEnvelope
import dev.cameramatch.protocol.Shot
import dev.cameramatch.protocol.Snapshot
import dev.cameramatch.protocol.StartCalibration
import dev.cameramatch.transport.FrameCodec
import dev.cameramatch.transport.RoomHub
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentLinkedQueue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FramedDuelParityTest {
    @Test
    fun framedGuestAndInProcessHostMatchDirectAuthorityAcrossExactDeadlines() {
        val clock = TestClock()
        RoomHub(Hosting.LAN, idleRoomMs = 600_000, resultsRoomMs = 600_000, clock = clock).use { hub ->
            DuelHarness(Hosting.LAN).use { direct ->
                val start = direct.activeMatch()
                val host = Client(hub, framed = false)
                val guest = Client(hub, framed = true)
                host.send { setHello(Hello.newBuilder().setBuild(1)) }
                guest.send { setHello(Hello.newBuilder().setBuild(1)) }
                host.send { setCreateRoom(CreateRoom.getDefaultInstance()) }
                val invitation = checkNotNull(hub.invitation(host.peer))
                guest.send {
                    setJoin(Join.newBuilder().setRoomId(invitation.id)
                        .setInvitation(ByteString.copyFromUtf8(invitation.invitation)))
                }
                val lobby = host.snapshot()
                assertEquals(listOf(1, 2), lobby.playersList.map { it.slot })
                val matchId = lobby.matchId
                val ready = Ready.newBuilder().setRosterRevision(lobby.rosterRevision)
                    .setCameraReady(true).setModelReady(true).build()
                host.control(1, matchId) { setReady(ready) }
                guest.control(1, matchId) { setReady(ready) }
                host.control(2, matchId) {
                    setStartCalibration(StartCalibration.newBuilder().setRosterRevision(lobby.rosterRevision))
                }
                val calibration = CalibrationStatus.newBuilder().setRosterRevision(lobby.rosterRevision)
                    .setResult(CalibrationResult.CALIBRATION_RESULT_READY).build()
                host.control(3, matchId) { setCalibrationStatus(calibration) }
                guest.control(2, matchId) { setCalibrationStatus(calibration) }

                val invalid = Shot.newBuilder().setMatchId(matchId).setSequence(3).setShooterLifeId(1)
                    .setTargetSlot(1)
                clock.set(start)
                guest.send { setShot(invalid) }
                assertEquals(RejectionReason.REJECTION_REASON_BAD_REQUEST, guest.lastError())

                val hits = (start..start + 800 step 200).mapIndexed { index, at ->
                    clock.set(at)
                    val expected = direct.command(at, 2, Command.Shot(1, Target(1, 1)))
                    val shot = Shot.newBuilder().setMatchId(matchId).setSequence(3L + index)
                        .setShooterLifeId(1).setTargetSlot(1).setTargetLifeId(1).build()
                    guest.send { setShot(shot) }
                    assertResult(expected, guest)
                    compare(direct.state, guest.snapshot())
                    shot
                }
                guest.send { setShot(hits.last()) }
                assertResult(direct.retry(start + 800, 2), guest)
                assertEquals(1, host.events().count { it.hasEliminated() })

                val respawn = start + 5800
                clock.set(respawn)
                val staleTarget = hits.last().toBuilder().setSequence(8).build()
                guest.send { setShot(staleTarget) }
                assertResult(direct.command(respawn, 2, Command.Shot(1, Target(1, 1))), guest)
                compare(direct.state, guest.snapshot())
                assertEquals(100, guest.snapshot().playersList.first().health)

                val end = checkNotNull(direct.state.endsAt)
                clock.set(end)
                guest.send { setShot(staleTarget.toBuilder().setSequence(9).setTargetLifeId(2)) }
                assertResult(direct.command(end, 2, Command.Shot(1, Target(1, 2))), guest)
                compare(direct.state, guest.snapshot())
                host.control(4, matchId) { setRematch(Rematch.newBuilder().setPreviousMatchId(matchId)) }
                assertResult(direct.command(end, 1, Command.Rematch), host)
                compare(direct.state, guest.snapshot())
                assertEquals(0L, guest.snapshot().lastProcessedSequence)
            }
        }
    }

    private fun compare(expected: RoomState, actual: Snapshot) {
        assertEquals(expected.matchId.toString(), actual.matchId)
        assertEquals(RoomPhase.valueOf("ROOM_PHASE_${expected.phase}"), actual.phase)
        assertEquals(expected.revision, actual.revision)
        assertEquals(expected.lastEventId, actual.lastEvent)
        assertEquals(expected.startAt, actual.startsAtMs.takeIf { actual.hasStartsAtMs() })
        assertEquals(expected.endsAt, actual.endsAtMs.takeIf { actual.hasEndsAtMs() })
        assertEquals(expected.rosterRevision, actual.rosterRevision)
        assertEquals(expected.ownerSlot, actual.ownerSlot)
        assertEquals(expected.players.keys.sorted(), actual.playersList.map { it.slot })
        for (wire in actual.playersList) {
            val local = expected.players.getValue(wire.slot)
            assertEquals(local.lifeId, wire.lifeId)
            assertEquals(local.hp, wire.health)
            assertEquals(local.ammo, wire.ammo)
            assertEquals(local.eliminations, wire.eliminations)
            assertEquals(local.deaths, wire.deaths)
            assertEquals(local.confirmedHits, wire.confirmedHits)
            assertEquals(local.acceptedShots, wire.acceptedShots)
            assertEquals(local.nextFireAt, wire.nextFireAtMs)
            assertEquals(local.connected, wire.connected)
            assertEquals(local.respawnAt, wire.respawnAtMs.takeIf { wire.hasRespawnAtMs() })
            assertEquals(local.protectedUntil, wire.protectedUntilMs.takeIf { wire.hasProtectedUntilMs() })
        }
    }

    private fun assertResult(direct: CommandResponse, client: Client) {
        val wire = client.result()
        assertEquals(direct.sequence, wire.sequence)
        assertEquals(direct.revision, wire.revision)
        assertEquals(direct.reply?.accepted == true, wire.accepted)
        direct.reply?.ammo?.let { assertEquals(it, wire.ammo) }
        direct.reply?.nextFireAt?.let { assertEquals(it, wire.nextFireAtMs) }
    }

    private class Client(hub: RoomHub, private val framed: Boolean) {
        private val messages = ConcurrentLinkedQueue<ServerEnvelope>()
        val peer = hub.open(send = { response ->
            messages.add(if (framed) ServerEnvelope.parseFrom(roundTrip(response.toByteArray())) else response)
        })

        fun send(block: ClientEnvelope.Builder.() -> Unit) {
            val message = ClientEnvelope.newBuilder().setMajor(ProtocolVersion.MAJOR)
                .setMinor(ProtocolVersion.MINOR).apply(block).build()
            peer.receive(if (framed) ClientEnvelope.parseFrom(roundTrip(message.toByteArray())) else message)
        }

        fun control(sequence: Long, matchId: String, body: ClientEnvelope.Builder.() -> Unit) = send {
            setControlSequence(sequence)
            setControlMatchId(matchId)
            body()
        }

        fun snapshot(): Snapshot {
            send { setRequestSnapshot(RequestSnapshot.getDefaultInstance()) }
            return messages.last { it.hasSnapshot() }.snapshot
        }

        fun result() = messages.last { it.hasCommandResult() }.commandResult
        fun lastError() = messages.last { it.hasError() }.error.reason
        fun events(): List<GameplayEvent> = messages.filter { it.hasEvent() }.map { it.event }

        private fun roundTrip(payload: ByteArray): ByteArray {
            val framed = ByteArrayOutputStream().also { FrameCodec.write(it, payload) }.toByteArray()
            val input = framed.inputStream()
            val message = checkNotNull(FrameCodec.read(input))
            assertTrue(FrameCodec.read(input) == null)
            return message
        }
    }
}
