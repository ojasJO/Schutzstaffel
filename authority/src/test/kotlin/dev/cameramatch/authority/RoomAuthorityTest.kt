package dev.cameramatch.authority

import dev.cameramatch.core.Command
import dev.cameramatch.core.Mode
import dev.cameramatch.core.Phase
import dev.cameramatch.core.Reason
import dev.cameramatch.core.RoomState
import dev.cameramatch.core.Rules
import dev.cameramatch.core.Target
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomAuthorityTest {
    @Test
    fun canJoinGateEnforcesSerializedAdmissionUnderConcurrentJoins() {
        val clock = AtomicLong(0)
        RoomAuthority(
            initial = RoomState(rules = Rules(Mode.FREE_FOR_ALL)),
            clock = AuthorityClock(clock::get),
            canJoin = { state -> state.phase == Phase.LOBBY && state.players.size < 4 },
        ).use { authority ->
            val futures = (1..6).map { authority.join() }
            val welcomes = futures.map { it.get(5, TimeUnit.SECONDS) }
            assertEquals(4, welcomes.count { it != null })
            assertEquals(2, welcomes.count { it == null })
            assertEquals(setOf(1, 2, 3, 4), authority.snapshot.players.keys)
        }
    }

    @Test
    fun guardCommandRejectsUnqualifiedStartAndPreservesDeduplication() {
        val clock = AtomicLong(0)
        RoomAuthority(
            initial = RoomState(rules = Rules(Mode.FREE_FOR_ALL)),
            clock = AuthorityClock(clock::get),
            canJoin = { state -> state.phase == Phase.LOBBY && state.players.size < 4 },
            guardCommand = { state, slot, command ->
                if (command is Command.Start && state.phase == Phase.LOBBY && state.ownerSlot == slot && state.players.size != 4) {
                    CommandGuardRejection.GROUP_UNQUALIFIED
                } else {
                    null
                }
            },
        ).use { authority ->
            val p1 = checkNotNull(authority.join().get(5, TimeUnit.SECONDS))
            val p2 = checkNotNull(authority.join().get(5, TimeUnit.SECONDS))
            val p3 = checkNotNull(authority.join().get(5, TimeUnit.SECONDS))
            val rev = authority.snapshot.rosterRevision

            assertTrue(authority.command(p1.session, CommandRequest(1, 1, Command.Ready(rev, true))).get(5, TimeUnit.SECONDS).reply!!.accepted)
            assertTrue(authority.command(p2.session, CommandRequest(1, 1, Command.Ready(rev, true))).get(5, TimeUnit.SECONDS).reply!!.accepted)
            assertTrue(authority.command(p3.session, CommandRequest(1, 1, Command.Ready(rev, true))).get(5, TimeUnit.SECONDS).reply!!.accepted)

            val rejected = authority.command(p1.session, CommandRequest(1, 2, Command.Start)).get(5, TimeUnit.SECONDS)
            assertEquals(CommandStatus.PROCESSED, rejected.status)
            assertEquals(CommandGuardRejection.GROUP_UNQUALIFIED, rejected.guardRejection)
            assertNull(rejected.reply)
            assertEquals(Phase.LOBBY, authority.snapshot.phase)

            val deduplicated = authority.command(p1.session, CommandRequest(1, 2, Command.Start)).get(5, TimeUnit.SECONDS)
            assertEquals(rejected, deduplicated)

            val p4 = checkNotNull(authority.join().get(5, TimeUnit.SECONDS))
            val rev4 = authority.snapshot.rosterRevision
            assertTrue(authority.command(p1.session, CommandRequest(1, 3, Command.Ready(rev4, true))).get(5, TimeUnit.SECONDS).reply!!.accepted)
            assertTrue(authority.command(p2.session, CommandRequest(1, 2, Command.Ready(rev4, true))).get(5, TimeUnit.SECONDS).reply!!.accepted)
            assertTrue(authority.command(p3.session, CommandRequest(1, 2, Command.Ready(rev4, true))).get(5, TimeUnit.SECONDS).reply!!.accepted)
            assertTrue(authority.command(p4.session, CommandRequest(1, 1, Command.Ready(rev4, true))).get(5, TimeUnit.SECONDS).reply!!.accepted)

            val started = authority.command(p1.session, CommandRequest(1, 4, Command.Start)).get(5, TimeUnit.SECONDS)
            assertEquals(CommandStatus.PROCESSED, started.status)
            assertNull(started.guardRejection)
            assertTrue(started.reply!!.accepted)
            assertEquals(Phase.CALIBRATION, authority.snapshot.phase)
        }
    }

    @Test
    fun concurrentStartAndJoinAreSerializedWithoutBypassingPhaseGate() {
        val clock = AtomicLong(0)
        RoomAuthority(
            initial = RoomState(rules = Rules(Mode.DUEL)),
            clock = AuthorityClock(clock::get),
            canJoin = { state -> state.phase == Phase.LOBBY && state.players.size < 2 },
        ).use { authority ->
            val p1 = checkNotNull(authority.join().get(5, TimeUnit.SECONDS))
            val p2 = checkNotNull(authority.join().get(5, TimeUnit.SECONDS))
            val rev = authority.snapshot.rosterRevision
            assertTrue(authority.command(p1.session, CommandRequest(1, 1, Command.Ready(rev, true))).get(5, TimeUnit.SECONDS).reply!!.accepted)
            assertTrue(authority.command(p2.session, CommandRequest(1, 1, Command.Ready(rev, true))).get(5, TimeUnit.SECONDS).reply!!.accepted)

            val startFuture = authority.command(p1.session, CommandRequest(1, 2, Command.Start))
            val lateJoinFuture = authority.join()

            val startResult = startFuture.get(5, TimeUnit.SECONDS)
            val lateJoin = lateJoinFuture.get(5, TimeUnit.SECONDS)
            assertTrue(startResult.reply!!.accepted)
            assertNull(lateJoin)
            assertEquals(Phase.CALIBRATION, authority.snapshot.phase)
            assertEquals(2, authority.snapshot.players.size)
        }
    }

    @Test
    fun commandDeduplicationAndReconnectSequenceContinuity() {
        val clock = AtomicLong(0)
        RoomAuthority(
            initial = RoomState(rules = Rules(Mode.DUEL)),
            clock = AuthorityClock(clock::get),
        ).use { authority ->
            val p1 = checkNotNull(authority.join().get(5, TimeUnit.SECONDS))
            val p2 = checkNotNull(authority.join().get(5, TimeUnit.SECONDS))
            val rev = authority.snapshot.rosterRevision
            assertTrue(authority.command(p1.session, CommandRequest(1, 1, Command.Ready(rev, true))).get(5, TimeUnit.SECONDS).reply!!.accepted)
            assertTrue(authority.command(p2.session, CommandRequest(1, 1, Command.Ready(rev, true))).get(5, TimeUnit.SECONDS).reply!!.accepted)
            assertTrue(authority.command(p1.session, CommandRequest(1, 2, Command.Start)).get(5, TimeUnit.SECONDS).reply!!.accepted)
            assertTrue(authority.command(p1.session, CommandRequest(1, 3, Command.CalibrationStatus(rev, 0, true))).get(5, TimeUnit.SECONDS).reply!!.accepted)
            assertTrue(authority.command(p2.session, CommandRequest(1, 2, Command.CalibrationStatus(rev, 0, true))).get(5, TimeUnit.SECONDS).reply!!.accepted)

            clock.set(5_000)
            authority.tick().get(5, TimeUnit.SECONDS)
            assertEquals(Phase.ACTIVE, authority.snapshot.phase)

            val shot1 = authority.command(p1.session, CommandRequest(1, 4, Command.Shot(1, Target(2, 1)))).get(5, TimeUnit.SECONDS)
            assertEquals(CommandStatus.PROCESSED, shot1.status)
            assertTrue(shot1.reply!!.accepted)
            assertEquals(24, authority.snapshot.players[1]!!.ammo)
            assertEquals(80, authority.snapshot.players[2]!!.hp)

            // Retry identical sequence 4: deduplicated, no extra ammo or damage.
            val retryShot1 = authority.command(p1.session, CommandRequest(1, 4, Command.Shot(1, Target(2, 1)))).get(5, TimeUnit.SECONDS)
            assertEquals(shot1, retryShot1)
            assertEquals(24, authority.snapshot.players[1]!!.ammo)
            assertEquals(80, authority.snapshot.players[2]!!.hp)

            // Disconnect and resume with single-use rotating token.
            assertTrue(authority.disconnect(p1.session).get(5, TimeUnit.SECONDS))
            val resumed = checkNotNull(authority.resume(p1.reconnectToken).get(5, TimeUnit.SECONDS))
            assertNotEquals(p1.reconnectToken, resumed.reconnectToken)
            assertEquals(2L, resumed.session.generation)
            assertNull(authority.resume(p1.reconnectToken).get(5, TimeUnit.SECONDS))
            assertEquals(
                CommandStatus.INVALID_SESSION,
                authority.command(p1.session, CommandRequest(1, 5, Command.Shot(1, Target(2, 1)))).get(5, TimeUnit.SECONDS).status,
            )

            assertEquals(4L, authority.lastProcessedSequence(resumed.session).get(5, TimeUnit.SECONDS))
            // Deduplicated ack survives reconnect.
            assertEquals(
                shot1,
                authority.command(resumed.session, CommandRequest(1, 4, Command.Shot(1, Target(2, 1)))).get(5, TimeUnit.SECONDS),
            )
            // Gap in sequence is rejected.
            assertEquals(
                CommandStatus.INVALID_SEQUENCE,
                authority.command(resumed.session, CommandRequest(1, 6, Command.Shot(1, Target(2, 1)))).get(5, TimeUnit.SECONDS).status,
            )

            clock.set(5_200)
            val shot2 = authority.command(resumed.session, CommandRequest(1, 5, Command.Shot(1, Target(2, 1)))).get(5, TimeUnit.SECONDS)
            assertEquals(CommandStatus.PROCESSED, shot2.status)
            assertTrue(shot2.reply!!.accepted)
            assertEquals(Reason.OK, shot2.reply!!.reason)
            assertEquals(23, authority.snapshot.players[1]!!.ammo)
            assertEquals(60, authority.snapshot.players[2]!!.hp)
        }
    }
}
