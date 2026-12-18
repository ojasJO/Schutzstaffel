package dev.cameramatch.dedicated

import dev.cameramatch.authority.AuthorityClock
import dev.cameramatch.authority.CommandRequest
import dev.cameramatch.authority.CommandStatus
import dev.cameramatch.authority.RoomAuthority
import dev.cameramatch.core.Command
import dev.cameramatch.core.Hosting
import dev.cameramatch.core.Mode
import dev.cameramatch.core.Phase
import dev.cameramatch.core.RoomState
import dev.cameramatch.core.Rules
import dev.cameramatch.core.Target
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EightPlayerLoadTest {
    @Test
    fun exercisesEightClientsThroughTheDedicatedAuthorityMailbox() {
        val clock = AtomicLong()
        val initial = RoomState(rules = Rules(Mode.TEAM), hosting = Hosting.DEDICATED)
        RoomAuthority(initial, AuthorityClock(clock::get)).use { authority ->
            val players = (1..8).associateWith {
                checkNotNull(authority.join().get(5, TimeUnit.SECONDS)).session
            }
            val sequences = LongArray(9)
            fun request(slot: Int, command: Command) =
                CommandRequest(authority.snapshot.matchId, ++sequences[slot], command)

            fun command(slot: Int, input: Command) {
                assertTrue(authority.command(players.getValue(slot), request(slot, input))
                    .get(5, TimeUnit.SECONDS).reply?.accepted == true)
            }

            players.keys.forEach { command(it, Command.Ready(authority.snapshot.rosterRevision, true)) }
            command(1, Command.Start)
            while (authority.snapshot.phase == Phase.CALIBRATION) {
                val stage = authority.snapshot
                players.keys.filter { it != stage.calibrationSubject }.forEach {
                    command(it, Command.CalibrationStatus(stage.rosterRevision, stage.calibrationStage, true))
                }
            }
            val startsAt = checkNotNull(authority.snapshot.startAt)
            val latencies = ConcurrentLinkedQueue<Long>()
            val inFlight = AtomicInteger()
            val peakInFlight = AtomicInteger()
            val runtime = Runtime.getRuntime()
            val heapBefore = runtime.totalMemory() - runtime.freeMemory()

            repeat(120) { round ->
                val now = startsAt + round * 200
                clock.set(now)
                val snapshot = authority.tick().get(5, TimeUnit.SECONDS)
                val pending = snapshot.players.values.filter { it.hp > 0 && it.ammo > 0 && it.reloadUntil == null }
                    .map { player ->
                        val opponents = snapshot.players.values.filter { it.team != player.team }
                        val target = opponents[(player.slot + round) % opponents.size]
                        val shot = Command.Shot(player.lifeId, Target(target.slot, target.lifeId))
                        val submittedAt = System.nanoTime()
                        val outstanding = inFlight.incrementAndGet()
                        peakInFlight.accumulateAndGet(outstanding, ::maxOf)
                        authority.command(players.getValue(player.slot), request(player.slot, shot))
                            .whenComplete { _, _ ->
                                latencies.add(System.nanoTime() - submittedAt)
                                inFlight.decrementAndGet()
                            }
                    }
                pending.forEach { response ->
                    assertEquals(CommandStatus.PROCESSED, response.get(5, TimeUnit.SECONDS).status)
                }
                for (player in authority.snapshot.players.values) {
                    assertTrue(player.hp in 0..100)
                    assertTrue(player.ammo in 0..25)
                    assertTrue(player.confirmedHits <= player.acceptedShots)
                }
            }

            val state = authority.snapshot
            assertEquals(Phase.ACTIVE, state.phase)
            assertEquals(8, state.players.size)
            assertTrue(state.teamScores.values.sum() > 0)
            assertTrue(latencies.size > 100)
            val sorted = latencies.sorted()
            val p95 = sorted[(sorted.size * 95 + 99) / 100 - 1]
            println(
                "Eight-player in-process simulation: requests=${sorted.size} " +
                    "p95_command_us=${TimeUnit.NANOSECONDS.toMicros(p95)} " +
                    "peak_in_flight=${peakInFlight.get()} " +
                    "heap_delta_bytes=${runtime.totalMemory() - runtime.freeMemory() - heapBefore}",
            )
        }
    }
}
