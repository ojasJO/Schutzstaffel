package dev.cameramatch.simulation

import dev.cameramatch.authority.AuthorityClock
import dev.cameramatch.authority.CommandRequest
import dev.cameramatch.authority.CommandResponse
import dev.cameramatch.authority.CommandStatus
import dev.cameramatch.authority.RoomAuthority
import dev.cameramatch.authority.SessionHandle
import dev.cameramatch.authority.SessionWelcome
import dev.cameramatch.core.Command
import dev.cameramatch.core.EventKind
import dev.cameramatch.core.GameEvent
import dev.cameramatch.core.Hosting
import dev.cameramatch.core.RoomState
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

internal class TestClock : AuthorityClock {
    private val milliseconds = AtomicLong()

    override fun nowMs() = milliseconds.get()

    fun set(at: Long) {
        require(at >= milliseconds.get())
        milliseconds.set(at)
    }
}

internal fun <T> CompletableFuture<T>.await(): T = get(5, TimeUnit.SECONDS)

internal fun assertInvariants(previous: RoomState, current: RoomState, events: List<GameEvent>) {
    for (player in current.players.values) {
        assertTrue(player.hp in 0..100)
        assertTrue(player.ammo in 0..25)
        assertTrue(player.confirmedHits <= player.acceptedShots)
        if (current.matchId == previous.matchId) {
            assertTrue(player.eliminations >= (previous.players[player.slot]?.eliminations ?: 0))
        }
    }
    val eliminations = events.filter { it.kind == EventKind.ELIMINATED }
    assertEquals(eliminations.size, eliminations.distinctBy { it.targetSlot to it.lifeId }.size)
    assertTrue(events.zipWithNext().all { (first, second) -> first.id < second.id })
}

internal class DuelHarness(hosting: Hosting) : AutoCloseable {
    private val clock = TestClock()
    private val eventLog = ConcurrentLinkedQueue<GameEvent>()
    val authority = RoomAuthority(RoomState(hosting = hosting), clock, { eventLog.addAll(it.events) })
    private val sessions = mutableMapOf<Int, SessionWelcome>()
    private val previous = mutableMapOf<Int, CommandRequest>()
    private val sequences = mutableMapOf<Pair<Long, Int>, Long>()
    val state: RoomState get() = authority.snapshot
    val events: List<GameEvent> get() = eventLog.toList()

    fun session(slot: Int) = sessions.getValue(slot).session
    fun token(slot: Int) = sessions.getValue(slot).reconnectToken
    fun player(slot: Int) = state.players.getValue(slot)
    fun setTime(at: Long) = clock.set(at)

    fun activeMatch(): Long {
        for (number in 1..2) {
            val welcome = checkNotNull(authority.join().await())
            assertEquals(number, welcome.session.slot)
            sessions[number] = welcome
        }
        for (number in 1..2) {
            assertTrue(command(0, number, Command.Ready(state.rosterRevision, true)).reply?.accepted == true)
        }
        assertTrue(command(0, 1, Command.Start).reply?.accepted == true)
        for (number in 1..2) {
            val calibrate = Command.CalibrationStatus(state.rosterRevision, state.calibrationStage, true)
            assertTrue(command(0, number, calibrate).reply?.accepted == true)
        }
        return checkNotNull(state.startAt).also(::tick)
    }

    fun tick(at: Long) {
        clock.set(at)
        val old = state
        val now = authority.tick().await()
        verify(old, now)
    }

    fun command(at: Long, slot: Int, command: Command): CommandResponse {
        val key = state.matchId to slot
        val sequence = (sequences[key] ?: 0) + 1
        val request = CommandRequest(state.matchId, sequence, command)
        val result = submit(at, session(slot), request)
        if (result.status == CommandStatus.PROCESSED) {
            sequences[key] = sequence
            previous[slot] = request
        }
        return result
    }

    fun retry(at: Long, slot: Int) = submit(at, session(slot), previous.getValue(slot))

    fun submit(at: Long, handle: SessionHandle, request: CommandRequest): CommandResponse {
        clock.set(at)
        val old = state
        val result = authority.command(handle, request).await()
        verify(old, state)
        return result
    }

    private fun verify(old: RoomState, now: RoomState) {
        assertInvariants(old, now, events.filter { it.id in (old.lastEventId + 1)..now.lastEventId })
    }

    override fun close() = authority.close()
}
