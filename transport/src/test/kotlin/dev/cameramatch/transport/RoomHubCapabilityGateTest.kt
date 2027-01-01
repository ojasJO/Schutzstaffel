package dev.cameramatch.transport

import com.google.protobuf.ByteString
import dev.cameramatch.authority.AuthorityClock
import dev.cameramatch.core.Hosting
import dev.cameramatch.core.Mode
import dev.cameramatch.protocol.ApproveJoin
import dev.cameramatch.protocol.CalibrationResult
import dev.cameramatch.protocol.CalibrationStatus
import dev.cameramatch.protocol.ClientEnvelope
import dev.cameramatch.protocol.ConfigureRoom
import dev.cameramatch.protocol.CreateRoom
import dev.cameramatch.protocol.Hello
import dev.cameramatch.protocol.Join
import dev.cameramatch.protocol.MatchMode
import dev.cameramatch.protocol.ProtocolVersion
import dev.cameramatch.protocol.Ready
import dev.cameramatch.protocol.RejectionReason
import dev.cameramatch.protocol.Resume
import dev.cameramatch.protocol.RoomPhase
import dev.cameramatch.protocol.Rules
import dev.cameramatch.protocol.ServerEnvelope
import dev.cameramatch.protocol.Shot
import dev.cameramatch.protocol.StartCalibration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomHubCapabilityGateTest {
    private class TestPeer(
        hub: RoomHub,
        private val minor: Int = ProtocolVersion.MINOR,
        private val major: Int = ProtocolVersion.MAJOR,
    ) {
        val inbox = CopyOnWriteArrayList<ServerEnvelope>()
        val peer = hub.open(inbox::add)

        fun send(configure: ClientEnvelope.Builder.() -> Unit) {
            peer.receive(
                ClientEnvelope.newBuilder()
                    .setMajor(major)
                    .setMinor(minor)
                    .apply(configure)
                    .build(),
            )
        }

        fun latestWelcome() = inbox.last { it.hasWelcome() }.welcome
        fun latestSnapshot() = inbox.last { it.hasSnapshot() }.snapshot
        fun latestCommandResult() = inbox.last { it.hasCommandResult() }.commandResult
        fun latestError() = inbox.last { it.hasError() }.error
    }

    @Test
    fun aPhoneWithAnotherVersionLearnsTheRoomsVersionAndCannotJoin() {
        RoomHub(Hosting.LAN, clock = AuthorityClock { 0L }).use { hub ->
            val old = TestPeer(hub, minor = 1, major = ProtocolVersion.MAJOR - 1)
            old.send { setHello(Hello.newBuilder().setBuild(1)) }
            old.send { setCreateRoom(CreateRoom.getDefaultInstance()) }
            assertEquals(RejectionReason.REJECTION_REASON_PROTOCOL, old.latestError().reason)
            assertTrue(old.inbox.all { it.major == ProtocolVersion.MAJOR && it.hasError() })
            assertEquals(0, hub.activeRooms)
        }
    }

    @Test
    fun staleLobbyCommandsAreAcknowledgedAndDoNotBlockTheNextCommand() {
        RoomHub(Hosting.LAN, clock = AuthorityClock { 0L }).use { hub ->
            val host = TestPeer(hub)
            host.send { setHello(Hello.newBuilder().setBuild(1)) }
            host.send { setCreateRoom(CreateRoom.getDefaultInstance()) }
            val initial = host.latestSnapshot()
            val invite = checkNotNull(hub.invitation(host.peer))
            val guest = TestPeer(hub)
            guest.send { setHello(Hello.newBuilder().setBuild(1)) }
            guest.send { setJoin(Join.newBuilder().setRoomId(invite.id).setInvitation(ByteString.copyFromUtf8(invite.invitation))) }
            val current = host.latestSnapshot()
            assertTrue(current.rosterRevision > initial.rosterRevision)

            fun staleConfigure() = host.send {
                controlMatchId = current.matchId
                controlSequence = 1
                setConfigureRoom(ConfigureRoom.newBuilder().setRosterRevision(initial.rosterRevision)
                    .setRules(current.rules.toBuilder().setDurationMs(180_000)))
            }
            staleConfigure()
            val rejected = host.latestCommandResult()
            assertEquals(1L, rejected.sequence)
            assertEquals(RejectionReason.REJECTION_REASON_STALE_ROSTER, rejected.reason)
            staleConfigure()
            assertEquals(rejected, host.latestCommandResult())
            assertEquals(current.rules, host.latestSnapshot().rules)

            host.send {
                controlMatchId = current.matchId
                controlSequence = 2
                setStartCalibration(StartCalibration.newBuilder().setRosterRevision(initial.rosterRevision))
            }
            assertEquals(2L, host.latestCommandResult().sequence)
            assertEquals(RejectionReason.REJECTION_REASON_STALE_ROSTER, host.latestCommandResult().reason)

            host.send {
                controlMatchId = current.matchId
                controlSequence = 3
                setConfigureRoom(ConfigureRoom.newBuilder().setRosterRevision(current.rosterRevision)
                    .setRules(current.rules.toBuilder().setDurationMs(180_000)))
            }
            assertEquals(3L, host.latestCommandResult().sequence)
            assertTrue(host.latestCommandResult().accepted)
            assertEquals(180_000, host.latestSnapshot().rules.durationMs)
        }
    }

    @Test
    fun defaultRoomHubIsDuelOnlyAndPreservesOldMinorZeroClients() {
        val clock = AtomicLong(0)
        RoomHub(Hosting.LAN, clock = AuthorityClock(clock::get)).use { hub ->
            val host = TestPeer(hub, minor = 0)
            host.send { setHello(Hello.newBuilder().setBuild(1)) }

            // Unqualified group modes are rejected at room creation.
            host.send {
                setCreateRoom(
                    CreateRoom.newBuilder().setRules(
                        Rules.newBuilder().setMode(MatchMode.MATCH_MODE_FREE_FOR_ALL).setDurationMs(300_000),
                    ),
                )
            }
            assertEquals(RejectionReason.REJECTION_REASON_GROUP_UNQUALIFIED, host.latestError().reason)

            // Duel room creation works for minor=0 client with empty qualified_groups.
            host.send {
                setCreateRoom(
                    CreateRoom.newBuilder().setRules(
                        Rules.newBuilder().setMode(MatchMode.MATCH_MODE_DUEL).setDurationMs(300_000),
                    ),
                )
            }
            val welcome1 = host.latestWelcome()
            assertEquals(0, welcome1.qualifiedGroupsCount)
            val invitation = checkNotNull(hub.invitation(host.peer))

            // Configuring to an unqualified group mode is rejected with GROUP_UNQUALIFIED.
            val rev0 = host.latestSnapshot().rosterRevision
            host.send {
                controlMatchId = "1"
                controlSequence = 1
                setConfigureRoom(
                    ConfigureRoom.newBuilder()
                        .setRosterRevision(rev0)
                        .setRules(Rules.newBuilder().setMode(MatchMode.MATCH_MODE_TEAMS).setDurationMs(300_000)),
                )
            }
            val configResult = host.latestCommandResult()
            assertFalse(configResult.accepted)
            assertEquals(RejectionReason.REJECTION_REASON_GROUP_UNQUALIFIED, configResult.reason)

            // Old minor=0 guest joins and completes duel through shot, dedup, and reconnect.
            val guest = TestPeer(hub, minor = 0)
            guest.send { setHello(Hello.newBuilder().setBuild(1)) }
            guest.send {
                setJoin(
                    Join.newBuilder()
                        .setRoomId(invitation.id)
                        .setInvitation(ByteString.copyFromUtf8(invitation.invitation)),
                )
            }
            val rev = host.latestSnapshot().rosterRevision
            host.send {
                controlMatchId = "1"
                controlSequence = 2
                setReady(Ready.newBuilder().setRosterRevision(rev).setCameraReady(true).setModelReady(true))
            }
            guest.send {
                controlMatchId = "1"
                controlSequence = 1
                setReady(Ready.newBuilder().setRosterRevision(rev).setCameraReady(true).setModelReady(true))
            }
            host.send {
                controlMatchId = "1"
                controlSequence = 3
                setStartCalibration(StartCalibration.newBuilder().setRosterRevision(rev))
            }
            assertTrue(host.latestCommandResult().accepted)
            host.send {
                controlMatchId = "1"
                controlSequence = 4
                setCalibrationStatus(
                    CalibrationStatus.newBuilder()
                        .setRosterRevision(rev)
                        .setStage(0)
                        .setResult(CalibrationResult.CALIBRATION_RESULT_READY),
                )
            }
            guest.send {
                controlMatchId = "1"
                controlSequence = 2
                setCalibrationStatus(
                    CalibrationStatus.newBuilder()
                        .setRosterRevision(rev)
                        .setStage(0)
                        .setResult(CalibrationResult.CALIBRATION_RESULT_READY),
                )
            }

            clock.set(5_000)
            val shot = Shot.newBuilder()
                .setMatchId("1")
                .setSequence(5)
                .setShooterLifeId(1)
                .setLocalShotTimeMs(5_000)
                .setTargetSlot(2)
                .setTargetLifeId(1)
            host.send { setShot(shot) }
            assertTrue(host.latestCommandResult().accepted)
            assertEquals(24, host.latestCommandResult().ammo)

            // Duplicate shot does not double-consume ammo.
            host.send { setShot(shot) }
            assertTrue(host.latestCommandResult().accepted)
            assertEquals(24, host.latestCommandResult().ammo)

            // Disconnect and resume preserves sequence continuity.
            val token = welcome1.reconnectToken
            host.peer.close()
            val resumed = TestPeer(hub, minor = 0)
            resumed.send { setHello(Hello.newBuilder().setBuild(1)) }
            resumed.send {
                setResume(
                    Resume.newBuilder()
                        .setRoomId(invitation.id)
                        .setReconnectToken(token)
                        .setLastEventSeen(0),
                )
            }
            assertEquals(5L, resumed.latestSnapshot().lastProcessedSequence)
            clock.set(5_200)
            resumed.send {
                setShot(
                    Shot.newBuilder()
                        .setMatchId("1")
                        .setSequence(6)
                        .setShooterLifeId(1)
                        .setLocalShotTimeMs(5_200)
                        .setTargetSlot(2)
                        .setTargetLifeId(1),
                )
            }
            assertTrue(resumed.latestCommandResult().accepted)
            assertEquals(23, resumed.latestCommandResult().ammo)
        }
    }

    @Test
    fun qualifiedGroupAllowsExactQualifiedRosterAndRejectsUnqualifiedSize() {
        val clock = AtomicLong(0)
        RoomHub(
            hosting = Hosting.LAN,
            clock = AuthorityClock(clock::get),
            qualifiedGroups = setOf(QualifiedGroup(Mode.FREE_FOR_ALL, 4)),
        ).use { hub ->
            val host = TestPeer(hub)
            host.send { setHello(Hello.newBuilder().setBuild(1)) }
            host.send {
                setCreateRoom(
                    CreateRoom.newBuilder().setRules(
                        Rules.newBuilder().setMode(MatchMode.MATCH_MODE_TEAMS).setDurationMs(300_000),
                    ),
                )
            }
            assertEquals(RejectionReason.REJECTION_REASON_GROUP_UNQUALIFIED, host.latestError().reason)

            host.send {
                setCreateRoom(
                    CreateRoom.newBuilder().setRules(
                        Rules.newBuilder().setMode(MatchMode.MATCH_MODE_FREE_FOR_ALL).setDurationMs(300_000),
                    ),
                )
            }
            val welcome = host.latestWelcome()
            assertEquals(1, welcome.qualifiedGroupsCount)
            assertEquals(MatchMode.MATCH_MODE_FREE_FOR_ALL, welcome.getQualifiedGroups(0).mode)
            assertEquals(4, welcome.getQualifiedGroups(0).playerCount)
            val invitation = checkNotNull(hub.invitation(host.peer))

            val peers = mutableListOf(host)
            repeat(2) {
                val p = TestPeer(hub)
                p.send { setHello(Hello.newBuilder().setBuild(1)) }
                p.send {
                    setJoin(
                        Join.newBuilder()
                            .setRoomId(invitation.id)
                            .setInvitation(ByteString.copyFromUtf8(invitation.invitation)),
                    )
                }
                peers.add(p)
            }
            val rev3 = host.latestSnapshot().rosterRevision
            peers.forEach { p ->
                p.send {
                    controlMatchId = "1"
                    controlSequence = 1
                    setReady(Ready.newBuilder().setRosterRevision(rev3).setCameraReady(true).setModelReady(true))
                }
            }
            // 3 players is unqualified when only 4-player FFA is qualified.
            host.send {
                controlMatchId = "1"
                controlSequence = 2
                setStartCalibration(StartCalibration.newBuilder().setRosterRevision(rev3))
            }
            assertFalse(host.latestCommandResult().accepted)
            assertEquals(RejectionReason.REJECTION_REASON_GROUP_UNQUALIFIED, host.latestCommandResult().reason)

            // 4th player joins and readies; start now succeeds.
            val fourth = TestPeer(hub)
            fourth.send { setHello(Hello.newBuilder().setBuild(1)) }
            fourth.send {
                setJoin(
                    Join.newBuilder()
                        .setRoomId(invitation.id)
                        .setInvitation(ByteString.copyFromUtf8(invitation.invitation)),
                )
            }
            val rev4 = host.latestSnapshot().rosterRevision
            host.send {
                controlMatchId = "1"
                controlSequence = 3
                setReady(Ready.newBuilder().setRosterRevision(rev4).setCameraReady(true).setModelReady(true))
            }
            peers.drop(1).forEach { p ->
                p.send {
                    controlMatchId = "1"
                    controlSequence = 2
                    setReady(Ready.newBuilder().setRosterRevision(rev4).setCameraReady(true).setModelReady(true))
                }
            }
            fourth.send {
                controlMatchId = "1"
                controlSequence = 1
                setReady(Ready.newBuilder().setRosterRevision(rev4).setCameraReady(true).setModelReady(true))
            }
            host.send {
                controlMatchId = "1"
                controlSequence = 4
                setStartCalibration(StartCalibration.newBuilder().setRosterRevision(rev4))
            }
            assertTrue(host.latestCommandResult().accepted)
            assertEquals(RoomPhase.ROOM_PHASE_CALIBRATION, host.latestSnapshot().phase)
            assertEquals(1, host.latestSnapshot().calibrationSubject)

            // 5th player cannot join beyond qualified max.
            val fifth = TestPeer(hub)
            fifth.send { setHello(Hello.newBuilder().setBuild(1)) }
            fifth.send {
                setJoin(
                    Join.newBuilder()
                        .setRoomId(invitation.id)
                        .setInvitation(ByteString.copyFromUtf8(invitation.invitation)),
                )
            }
            assertEquals(RejectionReason.REJECTION_REASON_ROOM_FULL, fifth.latestError().reason)
        }
    }

    @Test
    fun concurrentAdmissionRaceCannotExceedQualifiedCapacity() {
        val clock = AtomicLong(0)
        RoomHub(
            hosting = Hosting.LAN,
            clock = AuthorityClock(clock::get),
            qualifiedGroups = setOf(QualifiedGroup(Mode.FREE_FOR_ALL, 3)),
        ).use { hub ->
            val host = TestPeer(hub)
            host.send { setHello(Hello.newBuilder().setBuild(1)) }
            host.send {
                setCreateRoom(
                    CreateRoom.newBuilder().setRules(
                        Rules.newBuilder().setMode(MatchMode.MATCH_MODE_FREE_FOR_ALL).setDurationMs(300_000),
                    ),
                )
            }
            val invitation = checkNotNull(hub.invitation(host.peer))

            val contenders = (1..4).map { TestPeer(hub) }
            contenders.forEach { it.send { setHello(Hello.newBuilder().setBuild(1)) } }
            val ready = CountDownLatch(contenders.size)
            val go = CountDownLatch(1)
            val pool = Executors.newFixedThreadPool(contenders.size)
            try {
                val futures = contenders.map { guest ->
                    pool.submit {
                        ready.countDown()
                        go.await(5, TimeUnit.SECONDS)
                        guest.send {
                            setJoin(
                                Join.newBuilder()
                                    .setRoomId(invitation.id)
                                    .setInvitation(ByteString.copyFromUtf8(invitation.invitation)),
                            )
                        }
                    }
                }
                assertTrue(ready.await(5, TimeUnit.SECONDS))
                go.countDown()
                futures.forEach { it.get(5, TimeUnit.SECONDS) }
            } finally {
                pool.shutdownNow()
            }

            val admitted = contenders.count { p -> p.inbox.any { it.hasWelcome() } }
            val rejectedFull = contenders.count { p -> p.inbox.any { it.hasError() && it.error.reason == RejectionReason.REJECTION_REASON_ROOM_FULL } }
            assertEquals(2, admitted)
            assertEquals(2, rejectedFull)
        }
    }

    @Test
    fun dedicatedAdmissionApproveRaceCannotBypassCapacity() {
        val clock = AtomicLong(0)
        RoomHub(Hosting.DEDICATED, clock = AuthorityClock(clock::get)).use { hub ->
            val host = TestPeer(hub)
            host.send { setHello(Hello.newBuilder().setBuild(1)) }
            host.send { setCreateRoom(CreateRoom.newBuilder()) }
            val roomId = host.latestWelcome().roomId

            val g1 = TestPeer(hub)
            val g2 = TestPeer(hub)
            g1.send { setHello(Hello.newBuilder().setBuild(1)) }
            g2.send { setHello(Hello.newBuilder().setBuild(1)) }
            g1.send { setJoin(Join.newBuilder().setRoomId(roomId)) }
            g2.send { setJoin(Join.newBuilder().setRoomId(roomId)) }

            val requestIds = host.inbox.filter { it.hasAdmissionRequested() }.map { it.admissionRequested.requestId }
            assertEquals(2, requestIds.size)

            host.send { setApproveJoin(ApproveJoin.newBuilder().setRequestId(requestIds[0]).setApproved(true)) }
            host.send { setApproveJoin(ApproveJoin.newBuilder().setRequestId(requestIds[1]).setApproved(true)) }

            assertNotNull(g1.inbox.firstOrNull { it.hasWelcome() })
            assertEquals(RejectionReason.REJECTION_REASON_ROOM_FULL, g2.latestError().reason)
        }
    }
}
