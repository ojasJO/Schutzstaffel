package dev.cameramatch.authority

import dev.cameramatch.core.Command
import dev.cameramatch.core.GameEvent
import dev.cameramatch.core.GameReducer
import dev.cameramatch.core.Phase
import dev.cameramatch.core.Reason
import dev.cameramatch.core.Reply
import dev.cameramatch.core.RoomInput
import dev.cameramatch.core.RoomState
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

fun interface AuthorityClock {
    fun nowMs(): Long

    companion object {
        fun monotonic(): AuthorityClock {
            val origin = System.nanoTime()
            return AuthorityClock { TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - origin) }
        }
    }
}

/** The private connection credential has a different lifetime from the single-use resume token. */
class SessionHandle internal constructor(val slot: Int, val generation: Long)

data class SessionWelcome(val session: SessionHandle, val reconnectToken: String, val snapshot: RoomState)
enum class ResumeFailure { INVALID_TOKEN, WRONG_PHASE, EXPIRED }
sealed interface ResumeResult {
    data class Accepted(val welcome: SessionWelcome, val lastProcessedSequence: Long) : ResumeResult
    data class Rejected(val reason: ResumeFailure) : ResumeResult
}
data class RoomUpdate(val state: RoomState, val events: List<GameEvent>)

data class CommandRequest(
    val matchId: Long,
    val sequence: Long,
    val command: Command,
    val expectedRosterRevision: Long? = null,
)
enum class CommandStatus { PROCESSED, INVALID_SESSION, STALE_MATCH, INVALID_SEQUENCE, FORGOTTEN_SEQUENCE }
enum class CommandGuardRejection { GROUP_UNQUALIFIED }
data class CommandResponse(
    val sequence: Long,
    val status: CommandStatus,
    val reply: Reply?,
    val revision: Long,
    val guardRejection: CommandGuardRejection? = null,
)

/** One writer for both hosting modes. Worker callbacks must immediately enqueue their output. */
class RoomAuthority(
    initial: RoomState,
    private val clock: AuthorityClock = AuthorityClock.monotonic(),
    private val onUpdate: (RoomUpdate) -> Unit = {},
    private val capacity: Int = 128,
    private val canJoin: (RoomState) -> Boolean = { true },
    private val guardCommand: (RoomState, Int, Command) -> CommandGuardRejection? = { _, _, _ -> null },
) : AutoCloseable {
    private val monitor = Object()
    private val mailbox = ArrayDeque<Work>()
    private var accepting = true
    private val sessions = mutableMapOf<Int, Session>()
    private val random = SecureRandom()
    private var state = initial
    @Volatile private var published = initial
    val snapshot: RoomState get() = published

    private val worker = Thread(::run, "camera-room-authority").apply { isDaemon = true; start() }

    private class Session(val slot: Int, var token: String) {
        var handle: SessionHandle? = SessionHandle(slot, 1)
        var generation = 1L
        var matchId = 0L
        var highWater = 0L
        val acknowledgements = LinkedHashMap<Long, CommandResponse>()
    }

    private data class Work(val time: Long, val run: (Long) -> Unit)

    fun join(): CompletableFuture<SessionWelcome?> = submit { at ->
        reduce(RoomInput.Tick, at)
        if (!canJoin(state)) return@submit null
        val slot = (1..8).firstOrNull { it !in state.players } ?: return@submit null
        reduce(RoomInput.Join(slot), at)
        if (slot !in state.players) return@submit null
        val session = Session(slot, token())
        sessions[slot] = session
        SessionWelcome(checkNotNull(session.handle), session.token, state)
    }

    fun command(handle: SessionHandle, request: CommandRequest): CompletableFuture<CommandResponse> = submit { at ->
        reduce(RoomInput.Tick, at)
        val session = sessions[handle.slot]
        fun denied(code: CommandStatus) = CommandResponse(request.sequence, code, null, state.revision)
        if (session?.handle !== handle || state.players[handle.slot]?.connected != true) {
            return@submit denied(CommandStatus.INVALID_SESSION)
        }
        if (request.matchId != state.matchId) return@submit denied(CommandStatus.STALE_MATCH)
        if (session.matchId != request.matchId) {
            session.matchId = request.matchId
            session.highWater = 0
            session.acknowledgements.clear()
        }
        if (request.sequence <= 0) return@submit denied(CommandStatus.INVALID_SEQUENCE)
        session.acknowledgements[request.sequence]?.let { return@submit it }
        if (request.sequence <= session.highWater) return@submit denied(CommandStatus.FORGOTTEN_SEQUENCE)
        if (request.sequence - session.highWater != 1L) return@submit denied(CommandStatus.INVALID_SEQUENCE)

        val staleRoster = request.expectedRosterRevision?.let { it != state.rosterRevision } == true
        val guardRejection = if (staleRoster) null else guardCommand(state, handle.slot, request.command)
        val reply = when {
            staleRoster -> Reply(false, Reason.STALE_ROSTER)
            guardRejection != null -> null
            else -> reduce(RoomInput.Action(handle.slot, request.command), at)
        }
        val acknowledgement = CommandResponse(
            request.sequence, CommandStatus.PROCESSED, reply, state.revision, guardRejection,
        )
        session.highWater = request.sequence
        session.acknowledgements[request.sequence] = acknowledgement
        if (session.acknowledgements.size > 64) session.acknowledgements.entries.iterator().apply { next(); remove() }
        acknowledgement
    }

    fun disconnect(handle: SessionHandle): CompletableFuture<Boolean> = submit(reserved = true) { at ->
        val session = sessions[handle.slot]
        if (session?.handle !== handle) return@submit false
        session.handle = null
        reduce(RoomInput.Disconnect(handle.slot), at)
        true
    }

    fun leave(handle: SessionHandle): CompletableFuture<Boolean> = submit(reserved = true) { at ->
        if (sessions[handle.slot]?.handle !== handle) return@submit false
        sessions.remove(handle.slot)
        reduce(RoomInput.Leave(handle.slot), at)
        true
    }

    fun resume(reconnectToken: String): CompletableFuture<SessionWelcome?> =
        resumeWithResult(reconnectToken).thenApply { result -> (result as? ResumeResult.Accepted)?.welcome }

    fun resumeWithResult(reconnectToken: String): CompletableFuture<ResumeResult> = submit { at ->
        if (reconnectToken.length != 43) return@submit ResumeResult.Rejected(ResumeFailure.INVALID_TOKEN)
        val session = sessions.values.singleOrNull { secureEquals(it.token, reconnectToken) }
            ?: return@submit ResumeResult.Rejected(ResumeFailure.INVALID_TOKEN)
        reduce(RoomInput.Tick, at)
        if (state.phase == Phase.CLOSED || state.phase == Phase.ABORTED) {
            return@submit ResumeResult.Rejected(ResumeFailure.WRONG_PHASE)
        }
        val player = state.players[session.slot] ?: return@submit ResumeResult.Rejected(ResumeFailure.EXPIRED)
        if (player.departed) return@submit ResumeResult.Rejected(ResumeFailure.EXPIRED)
        if (!player.connected) {
            val reply = reduce(RoomInput.Resume(session.slot), at)
            if (reply?.accepted != true) {
                val failure = when (reply?.reason) {
                    Reason.WRONG_PHASE -> ResumeFailure.WRONG_PHASE
                    Reason.RESERVATION_EXPIRED -> ResumeFailure.EXPIRED
                    else -> ResumeFailure.INVALID_TOKEN
                }
                return@submit ResumeResult.Rejected(failure)
            }
        }
        if (state.players[session.slot]?.connected != true) {
            return@submit ResumeResult.Rejected(ResumeFailure.EXPIRED)
        }
        val handle = SessionHandle(session.slot, ++session.generation)
        session.handle = handle
        session.token = token()
        val last = if (session.matchId == state.matchId) session.highWater else 0L
        ResumeResult.Accepted(SessionWelcome(handle, session.token, state), last)
    }

    fun lastProcessedSequence(handle: SessionHandle): CompletableFuture<Long> = submit {
        sessions[handle.slot]?.takeIf { it.handle === handle && it.matchId == state.matchId }?.highWater ?: 0
    }

    fun suspendHost(): CompletableFuture<Unit> = submit { reduce(RoomInput.HostSuspended, it); Unit }
    fun resumeHost(): CompletableFuture<Unit> = submit { reduce(RoomInput.HostResumed, it); Unit }
    fun tick(): CompletableFuture<RoomState> = submit { reduce(RoomInput.Tick, it); state }

    private fun <T> submit(reserved: Boolean = false, action: (Long) -> T): CompletableFuture<T> {
        val future = CompletableFuture<T>()
        synchronized(monitor) {
            val limit = if (reserved) capacity + 16 else capacity
            if (!accepting || mailbox.size >= limit) {
                future.completeExceptionally(RejectedExecutionException("Room is closed or busy"))
                return future
            }
            mailbox.addLast(Work(clock.nowMs()) { at ->
                try {
                    future.complete(action(at))
                } catch (failure: Exception) {
                    future.completeExceptionally(failure)
                }
            })
            monitor.notify()
        }
        return future
    }

    private fun run() {
        while (true) {
            val work = synchronized(monitor) {
                while (accepting && mailbox.isEmpty()) {
                    val due = GameReducer.nextDeadline(state)
                    if (due == null) {
                        monitor.wait()
                    } else {
                        val remaining = due - clock.nowMs()
                        if (remaining <= 0) break
                        monitor.wait(remaining)
                    }
                }
                if (mailbox.isEmpty() && !accepting) return@synchronized null
                mailbox.pollFirst() ?: Work(clock.nowMs()) { reduce(RoomInput.Tick, it) }
            } ?: break
            work.run(work.time)
        }
        reduce(RoomInput.Shutdown, clock.nowMs())
    }

    private fun reduce(input: RoomInput, at: Long): Reply? {
        val previousRevision = state.revision
        val transition = GameReducer.reduce(state, input, at)
        state = transition.state
        published = state
        sessions.keys.retainAll(state.players.filterValues { !it.departed }.keys)
        if (state.revision != previousRevision || transition.events.isNotEmpty()) {
            try {
                onUpdate(RoomUpdate(state, transition.events))
            } catch (_: RuntimeException) {
                // Publishing cannot roll back a committed command.
            }
        }
        return transition.reply
    }

    private fun token() = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
    private fun secureEquals(a: String, b: String) = java.security.MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    override fun close() {
        synchronized(monitor) {
            accepting = false
            monitor.notifyAll()
        }
        if (Thread.currentThread() !== worker) worker.join(5_000)
    }
}
