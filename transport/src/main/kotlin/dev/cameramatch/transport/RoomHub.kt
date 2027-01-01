package dev.cameramatch.transport

import com.google.protobuf.ByteString
import dev.cameramatch.authority.AuthorityClock
import dev.cameramatch.authority.CommandGuardRejection
import dev.cameramatch.authority.CommandRequest
import dev.cameramatch.authority.CommandStatus
import dev.cameramatch.authority.ResumeFailure
import dev.cameramatch.authority.ResumeResult
import dev.cameramatch.authority.RoomAuthority
import dev.cameramatch.authority.RoomUpdate
import dev.cameramatch.authority.SessionHandle
import dev.cameramatch.authority.SessionWelcome
import dev.cameramatch.core.Command
import dev.cameramatch.core.Hosting
import dev.cameramatch.core.Mode
import dev.cameramatch.core.Phase
import dev.cameramatch.core.RoomState
import dev.cameramatch.core.Rules
import dev.cameramatch.core.Target
import dev.cameramatch.protocol.*
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class QualifiedGroup(val mode: Mode, val playerCount: Int) {
    init {
        when (mode) {
            Mode.DUEL -> require(playerCount == 2) { "Duel requires 2 players" }
            Mode.FREE_FOR_ALL -> require(playerCount in 3..8) { "Free-for-all requires 3 to 8 players" }
            Mode.TEAM -> require(playerCount in 4..8 && playerCount % 2 == 0) { "Team mode requires 4, 6, or 8 players" }
        }
    }
}

/** Common protocol boundary for the phone's in-process client and both TLS listeners. */
class RoomHub(
    private val hosting: Hosting,
    private val maximumRooms: Int = if (hosting == Hosting.LAN) 1 else 32,
    private val idleRoomMs: Long = 180_000,
    private val resultsRoomMs: Long = 60_000,
    private val clock: AuthorityClock = AuthorityClock.monotonic(),
    private val qualifiedGroups: Set<QualifiedGroup> = emptySet(),
) : AutoCloseable {
    data class LanRoom(val id: String, val invitation: String, val expiresAtEpochSeconds: Long)

    private val random = SecureRandom()
    private val rooms = ConcurrentHashMap<String, ManagedRoom>()
    private val pending = ConcurrentHashMap<Long, Pending>()
    private val requestIds = AtomicLong()
    private val closed = AtomicBoolean()
    private val housekeeping = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "camera-room-housekeeping").apply { isDaemon = true }
    }
    val activeRooms: Int get() = rooms.size

    init {
        require(maximumRooms in 1..512 && idleRoomMs > 0 && resultsRoomMs > 0)
        housekeeping.scheduleWithFixedDelay(::housekeeping, 2, 2, TimeUnit.SECONDS)
    }

    private inner class ManagedRoom(val id: String, val locator: String?, val invite: String?, rules: Rules) {
        val peers = ConcurrentHashMap<Int, Peer>()
        val expiresAtEpochSeconds = System.currentTimeMillis() / 1000 + 300
        @Volatile var lastActivity = clock.nowMs()
        @Volatile var phaseSince = lastActivity
        @Volatile var publishedPhase = Phase.LOBBY
        val authority = RoomAuthority(
            initial = RoomState(rules = rules, hosting = hosting),
            clock = clock,
            onUpdate = ::publish,
            canJoin = { state -> state.phase == Phase.LOBBY && state.players.size < maxPlayersFor(state.rules.mode) },
            guardCommand = { state, slot, command -> guardCommand(state, slot, command) },
        )

        private fun publish(update: RoomUpdate) {
            if (publishedPhase != update.state.phase) {
                publishedPhase = update.state.phase
                phaseSince = clock.nowMs()
            }
            val wireEvents = update.events.mapNotNull { it.wire(update.state) }
            for (peer in peers.values) {
                if (peer.welcomed) {
                    wireEvents.forEach(peer::emit)
                    peer.snapshot(update.state)
                }
            }
        }
    }

    private data class Pending(val roomId: String, val peer: Peer, val expiresAt: Long)

    fun open(send: (ServerEnvelope) -> Unit, end: () -> Unit = {}): Peer = Peer(send, end)

    fun invitation(peer: Peer): LanRoom? {
        val room = peer.roomId?.let(rooms::get) ?: return null
        if (peer.slot != room.authority.snapshot.ownerSlot) return null
        return LanRoom(room.id, room.invite ?: return null, room.expiresAtEpochSeconds)
    }

    inner class Peer internal constructor(
        private val send: (ServerEnvelope) -> Unit,
        private val end: () -> Unit,
    ) : AutoCloseable {
        private val done = AtomicBoolean()
        private val lifecycleLock = Any()
        @Volatile internal var roomId: String? = null
            private set
        @Volatile private var session: SessionHandle? = null
        @Volatile internal var welcomed = false
            private set
        @Volatile private var lastProcessed = 0L
        @Volatile private var processedMatch = 0L
        @Volatile private var lastSnapshotRevision = -1L
        @Volatile private var lastSnapshotMatchId = -1L
        @Volatile private var hello = false
        private var admissionWindow = 0L
        private var admissionAttempts = 0
        internal val slot get() = session?.slot
        internal val isClosed get() = done.get()

        /** Called serially by the owning connection or its local input queue. */
        fun receive(message: ClientEnvelope) {
            if (done.get() || closed.get()) return
            val at = clock.nowMs()
            if (!ProtocolVersion.accepts(message.major)) {
                error(RejectionReason.REJECTION_REASON_PROTOCOL)
                return
            }
            if (message.hasHello()) {
                hello = message.hello.build > 0
                if (!hello) error(RejectionReason.REJECTION_REASON_PROTOCOL)
                return
            }
            if (!hello) {
                error(RejectionReason.REJECTION_REASON_PROTOCOL)
                return
            }
            val room = roomId?.let(rooms::get)
            if (message.hasPing()) {
                emit(envelope().setPong(Pong.newBuilder().setNonce(message.ping.nonce)
                    .setLocalSentAtMs(message.ping.localSentAtMs).setServerReceivedAtMs(at)
                    .setServerSentAtMs(clock.nowMs())).build())
                return
            }
            if (room == null) {
                if (at - admissionWindow >= 60_000) { admissionWindow = at; admissionAttempts = 0 }
                if (++admissionAttempts > 8) {
                    error(RejectionReason.REJECTION_REASON_RATE_LIMITED)
                    return
                }
                when (message.bodyCase) {
                    ClientEnvelope.BodyCase.CREATE_ROOM -> create(this, message.createRoom)
                    ClientEnvelope.BodyCase.JOIN -> join(this, message.join)
                    ClientEnvelope.BodyCase.RESUME -> resume(this, message.resume)
                    else -> error(RejectionReason.REJECTION_REASON_UNAUTHENTICATED)
                }
                return
            }
            val handle = session ?: return
            room.lastActivity = at
            when (message.bodyCase) {
                ClientEnvelope.BodyCase.APPROVE_JOIN -> approve(this, room, message.approveJoin)
                ClientEnvelope.BodyCase.REQUEST_SNAPSHOT -> snapshot(room.authority.snapshot)
                ClientEnvelope.BodyCase.LEAVE -> {
                    if (awaitAuthority(this, room.authority.leave(handle)) is AuthorityCall.Failed) return
                    close()
                }
                else -> applyCommand(room, handle, message)
            }
        }

        private fun applyCommand(room: ManagedRoom, handle: SessionHandle, message: ClientEnvelope) {
            var match = message.controlMatchId
            var sequence = message.controlSequence
            var expectedRosterRevision: Long? = null
            val command = when (message.bodyCase) {
                ClientEnvelope.BodyCase.READY -> message.ready.let {
                    Command.Ready(it.rosterRevision, it.cameraReady && it.modelReady)
                }
                ClientEnvelope.BodyCase.CALIBRATION_STATUS -> message.calibrationStatus.let {
                    Command.CalibrationStatus(it.rosterRevision, it.stage, it.result == CalibrationResult.CALIBRATION_RESULT_READY)
                }
                ClientEnvelope.BodyCase.START_CALIBRATION -> {
                    expectedRosterRevision = message.startCalibration.rosterRevision
                    Command.Start
                }
                ClientEnvelope.BodyCase.CONFIGURE_ROOM -> {
                    val wanted = message.configureRoom
                    val rules = wanted.rules.core() ?: return error(RejectionReason.REJECTION_REASON_BAD_REQUEST)
                    expectedRosterRevision = wanted.rosterRevision
                    Command.Configure(rules, wanted.teamsList.associate { it.slot to it.team })
                }
                ClientEnvelope.BodyCase.SHOT -> message.shot.let {
                    match = it.matchId
                    sequence = it.sequence
                    if (it.hasTargetSlot() != it.hasTargetLifeId()) return error(RejectionReason.REJECTION_REASON_BAD_REQUEST)
                    val target = if (it.hasTargetSlot()) Target(it.targetSlot, it.targetLifeId) else null
                    Command.Shot(it.shooterLifeId, target)
                }
                ClientEnvelope.BodyCase.RELOAD -> message.reload.let {
                    match = it.matchId
                    sequence = it.sequence
                    Command.Reload(it.shooterLifeId)
                }
                ClientEnvelope.BodyCase.THROW_GRENADE -> message.throwGrenade.let {
                    match = it.matchId
                    sequence = it.sequence
                    val grenade = it.grenade.core() ?: return error(RejectionReason.REJECTION_REASON_BAD_REQUEST)
                    Command.ThrowGrenade(it.throwerLifeId, grenade)
                }
                ClientEnvelope.BodyCase.GRENADE_REPORT -> message.grenadeReport.let {
                    match = it.matchId
                    sequence = it.sequence
                    if (it.hasTargetSlot() != it.hasTargetLifeId()) return error(RejectionReason.REJECTION_REASON_BAD_REQUEST)
                    val target = if (it.hasTargetSlot()) Target(it.targetSlot, it.targetLifeId) else null
                    Command.GrenadeReport(it.throwerLifeId, target)
                }
                ClientEnvelope.BodyCase.SELECT_WEAPON -> {
                    val weapon = message.selectWeapon.weapon.core()
                        ?: return error(RejectionReason.REJECTION_REASON_BAD_REQUEST)
                    Command.SelectWeapon(weapon)
                }
                ClientEnvelope.BodyCase.REMATCH -> Command.Rematch
                else -> return error(RejectionReason.REJECTION_REASON_BAD_REQUEST)
            }
            val id = match.toLongOrNull() ?: return error(RejectionReason.REJECTION_REASON_BAD_REQUEST)
            val request = CommandRequest(id, sequence, command, expectedRosterRevision)
            val reply = when (val call = awaitAuthority(this, room.authority.command(handle, request))) {
                is AuthorityCall.Ok -> call.value
                AuthorityCall.Failed -> return
            }
            if (reply.status == CommandStatus.PROCESSED) {
                if (processedMatch != id) { processedMatch = id; lastProcessed = 0 }
                lastProcessed = maxOf(lastProcessed, sequence)
            }
            emit(reply.wire(room.authority.snapshot, handle.slot))
        }

        internal fun attachIfOpen(
            roomId: String,
            locator: String?,
            peers: ConcurrentHashMap<Int, Peer>,
            welcome: SessionWelcome,
            last: Long,
        ): Pair<Boolean, Peer?> =
            synchronized(lifecycleLock) {
                if (done.get()) return false to null
                val previous = peers.put(welcome.session.slot, this)
                attach(roomId, locator, welcome, last)
                true to previous
            }

        internal fun attach(roomId: String, locator: String?, welcome: SessionWelcome, last: Long) {
            session = welcome.session
            this.roomId = roomId
            processedMatch = welcome.snapshot.matchId
            lastProcessed = last
            emit(envelope().setWelcome(Welcome.newBuilder().setRoomId(roomId).setSlot(welcome.session.slot)
                .setSessionGeneration(welcome.session.generation).setRules(welcome.snapshot.rules.wire())
                .setReconnectToken(ByteString.copyFromUtf8(welcome.reconnectToken))
                .addAllQualifiedGroups(
                    qualifiedGroups.sortedWith(compareBy({ it.mode.ordinal }, { it.playerCount })).map { it.wire() },
                )
                .also { if (locator != null) it.roomLocator = locator }).build())
            snapshot(welcome.snapshot)
            welcomed = true
        }

        internal fun snapshot(state: RoomState) {
            lastSnapshotRevision = state.revision
            lastSnapshotMatchId = state.matchId
            emit(state.wireSnapshot(if (processedMatch == state.matchId) lastProcessed else 0))
        }

        internal fun snapshotIfChanged(state: RoomState) {
            if (lastSnapshotRevision == state.revision && lastSnapshotMatchId == state.matchId) return
            snapshot(state)
        }

        internal fun emit(message: ServerEnvelope) {
            if (!done.get()) send(message)
        }

        internal fun error(reason: RejectionReason) {
            emit(envelope().setError(ProtocolError.newBuilder().setReason(reason)).build())
        }

        override fun close() {
            val handle: SessionHandle?
            val room: ManagedRoom?
            synchronized(lifecycleLock) {
                if (!done.compareAndSet(false, true)) return
                handle = session
                room = roomId?.let(rooms::get)
            }
            pending.entries.removeIf { it.value.peer === this }
            if (room != null && handle != null && room.peers.remove(handle.slot, this)) room.authority.disconnect(handle)
            end()
        }
    }

    @Synchronized
    private fun create(peer: Peer, request: CreateRoom) {
        if (rooms.size >= maximumRooms) return peer.error(RejectionReason.REJECTION_REASON_SERVER_BUSY)
        val rules = if (request.hasRules()) request.rules.core() else Rules()
        if (rules == null) return peer.error(RejectionReason.REJECTION_REASON_BAD_REQUEST)
        if (!isModeQualified(rules.mode)) return peer.error(RejectionReason.REJECTION_REASON_GROUP_UNQUALIFIED)
        val id = UUID.randomUUID().toString()
        val locator = if (hosting == Hosting.DEDICATED) generateSequence {
            (random.nextInt(900_000) + 100_000).toString()
        }.first { candidate -> rooms.values.none { it.locator == candidate } } else null
        val token = if (hosting == Hosting.LAN) {
            Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        } else null
        val room = ManagedRoom(id, locator, token, rules)
        rooms[id] = room
        addPeer(room, peer)
    }

    private fun join(peer: Peer, request: Join) {
        val room = when (request.destinationCase) {
            Join.DestinationCase.ROOM_ID -> rooms[request.roomId]
            Join.DestinationCase.ROOM_LOCATOR -> rooms.values.firstOrNull { it.locator == request.roomLocator }
            else -> null
        } ?: return peer.error(RejectionReason.REJECTION_REASON_ROOM_NOT_FOUND)
        val snapshot = room.authority.snapshot
        if (!isModeQualified(snapshot.rules.mode)) {
            return peer.error(RejectionReason.REJECTION_REASON_GROUP_UNQUALIFIED)
        }
        if (snapshot.players.size >= maxPlayersFor(snapshot.rules.mode)) {
            return peer.error(RejectionReason.REJECTION_REASON_ROOM_FULL)
        }
        if (snapshot.phase != Phase.LOBBY) {
            return peer.error(RejectionReason.REJECTION_REASON_WRONG_PHASE)
        }
        if (hosting == Hosting.LAN) {
            if (System.currentTimeMillis() / 1000 >= room.expiresAtEpochSeconds ||
                !MessageDigest.isEqual(room.invite?.toByteArray(), request.invitation.toByteArray())
            ) return peer.error(RejectionReason.REJECTION_REASON_ADMISSION_DENIED)
            addPeer(room, peer)
            return
        }
        val owner = room.authority.snapshot.ownerSlot?.let(room.peers::get)
            ?: return peer.error(RejectionReason.REJECTION_REASON_ADMISSION_DENIED)
        if (pending.values.count { it.roomId == room.id } >= 4 || pending.values.any { it.peer === peer }) {
            return peer.error(RejectionReason.REJECTION_REASON_RATE_LIMITED)
        }
        val id = requestIds.incrementAndGet()
        val expires = clock.nowMs() + 30_000
        pending[id] = Pending(room.id, peer, expires)
        peer.emit(envelope().setAdmissionPending(AdmissionPending.newBuilder().setRequestId(id).setExpiresAtMs(expires)).build())
        owner.emit(envelope().setAdmissionRequested(AdmissionRequested.newBuilder().setRequestId(id).setExpiresAtMs(expires)).build())
    }

    private fun approve(peer: Peer, room: ManagedRoom, message: ApproveJoin) {
        if (room.authority.snapshot.ownerSlot != peer.slot) return peer.error(RejectionReason.REJECTION_REASON_NOT_OWNER)
        val request = pending[message.requestId]?.takeIf { it.roomId == room.id }
            ?: return peer.error(RejectionReason.REJECTION_REASON_ADMISSION_DENIED)
        if (!pending.remove(message.requestId, request)) return
        if (message.approved && request.expiresAt > clock.nowMs() && !request.peer.isClosed) addPeer(room, request.peer)
        else request.peer.error(RejectionReason.REJECTION_REASON_ADMISSION_DENIED)
    }

    private sealed interface AuthorityCall<out T> {
        data class Ok<T>(val value: T) : AuthorityCall<T>
        data object Failed : AuthorityCall<Nothing>
    }

    private fun <T> awaitAuthority(peer: Peer, future: CompletableFuture<T>): AuthorityCall<T> = try {
        AuthorityCall.Ok(future.get(5, TimeUnit.SECONDS))
    } catch (error: ExecutionException) {
        val reason = if (error.cause is RejectedExecutionException) {
            RejectionReason.REJECTION_REASON_SERVER_BUSY
        } else {
            RejectionReason.REJECTION_REASON_PROTOCOL
        }
        peer.error(reason)
        AuthorityCall.Failed
    } catch (_: TimeoutException) {
        peer.error(RejectionReason.REJECTION_REASON_SERVER_BUSY)
        AuthorityCall.Failed
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        peer.error(RejectionReason.REJECTION_REASON_SERVER_BUSY)
        AuthorityCall.Failed
    }

    private fun addPeer(room: ManagedRoom, peer: Peer) {
        val welcome = when (val call = awaitAuthority(peer, room.authority.join())) {
            is AuthorityCall.Ok -> call.value
            AuthorityCall.Failed -> return
        } ?: return peer.error(
            room.authority.snapshot.let { snapshot ->
                when {
                    !isModeQualified(snapshot.rules.mode) -> RejectionReason.REJECTION_REASON_GROUP_UNQUALIFIED
                    snapshot.players.size >= maxPlayersFor(snapshot.rules.mode) -> RejectionReason.REJECTION_REASON_ROOM_FULL
                    snapshot.phase != Phase.LOBBY -> RejectionReason.REJECTION_REASON_WRONG_PHASE
                    else -> RejectionReason.REJECTION_REASON_ROOM_FULL
                }
            },
        )
        val (attached, _) = peer.attachIfOpen(room.id, room.locator, room.peers, welcome, 0)
        if (!attached) {
            room.authority.disconnect(welcome.session)
            return
        }
    }

    private fun resume(peer: Peer, request: Resume) {
        val room = rooms[request.roomId] ?: return peer.error(RejectionReason.REJECTION_REASON_ROOM_NOT_FOUND)
        val result = when (val call = awaitAuthority(peer, room.authority.resumeWithResult(request.reconnectToken.toStringUtf8()))) {
            is AuthorityCall.Ok -> call.value
            AuthorityCall.Failed -> return
        }
        val accepted = when (result) {
            is ResumeResult.Accepted -> result
            is ResumeResult.Rejected -> {
                val reason = when (result.reason) {
                    ResumeFailure.INVALID_TOKEN -> RejectionReason.REJECTION_REASON_UNAUTHENTICATED
                    ResumeFailure.WRONG_PHASE -> RejectionReason.REJECTION_REASON_WRONG_PHASE
                    ResumeFailure.EXPIRED -> RejectionReason.REJECTION_REASON_ROOM_EXPIRED
                }
                return peer.error(reason)
            }
        }
        val welcome = accepted.welcome
        val (attached, previous) = peer.attachIfOpen(room.id, room.locator, room.peers, welcome, accepted.lastProcessedSequence)
        if (!attached) {
            room.authority.disconnect(welcome.session)
            return
        }
        previous?.close()
    }

    private fun maxPlayersFor(mode: Mode): Int =
        if (mode == Mode.DUEL) 2 else qualifiedGroups.filter { it.mode == mode }.maxOfOrNull { it.playerCount } ?: 0

    private fun isModeQualified(mode: Mode): Boolean =
        mode == Mode.DUEL || qualifiedGroups.any { it.mode == mode }

    private fun isRosterQualified(mode: Mode, playerCount: Int): Boolean =
        mode == Mode.DUEL || qualifiedGroups.any { it.mode == mode && it.playerCount == playerCount }

    private fun guardCommand(state: RoomState, slot: Int, command: Command): CommandGuardRejection? {
        if (state.phase != Phase.LOBBY || state.ownerSlot != slot) return null
        return when (command) {
            is Command.Configure -> if (isModeQualified(command.rules.mode)) null else CommandGuardRejection.GROUP_UNQUALIFIED
            Command.Start -> if (isRosterQualified(state.rules.mode, state.players.size)) null else CommandGuardRejection.GROUP_UNQUALIFIED
            else -> null
        }
    }

    fun suspendLanHost() { if (hosting == Hosting.LAN) rooms.values.forEach { it.authority.suspendHost() } }
    fun resumeLanHost() { if (hosting == Hosting.LAN) rooms.values.forEach { it.authority.resumeHost() } }

    private fun housekeeping() {
        if (closed.get()) return
        val now = clock.nowMs()
        pending.forEach { (id, request) ->
            if (now >= request.expiresAt && pending.remove(id, request)) {
                runCatching { request.peer.error(RejectionReason.REJECTION_REASON_ADMISSION_DENIED) }
            }
        }
        rooms.forEach { (id, room) ->
            val phase = room.authority.snapshot.phase
            val expired = phase == Phase.CLOSED || phase == Phase.ABORTED && now - room.phaseSince >= 2_000 ||
                phase == Phase.LOBBY && now - room.lastActivity >= idleRoomMs ||
                phase == Phase.RESULTS && now - room.phaseSince >= resultsRoomMs
            if (expired && rooms.remove(id, room)) closeRoom(room)
            else room.peers.values.forEach { peer -> runCatching { if (peer.welcomed) peer.snapshotIfChanged(room.authority.snapshot) } }
        }
    }

    private fun closeRoom(room: ManagedRoom) {
        room.authority.close()
        room.peers.values.forEach(Peer::close)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        housekeeping.shutdownNow()
        pending.values.forEach { it.peer.close() }
        pending.clear()
        rooms.values.forEach(::closeRoom)
        rooms.clear()
    }
}
