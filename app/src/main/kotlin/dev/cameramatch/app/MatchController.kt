package dev.cameramatch.app

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.protobuf.ByteString
import dev.cameramatch.core.Hosting
import dev.cameramatch.lan.LanDiscoveredRoom
import dev.cameramatch.lan.LanDiscovery
import dev.cameramatch.lan.LanIdentity
import dev.cameramatch.lan.LanInvitation
import dev.cameramatch.lan.LanNetworks
import dev.cameramatch.protocol.*
import dev.cameramatch.transport.LocalRoomLink
import dev.cameramatch.transport.RoomHub
import dev.cameramatch.transport.RoomLink
import dev.cameramatch.transport.RoomTls
import dev.cameramatch.transport.TlsRoomLink
import dev.cameramatch.transport.TlsRoomListener
import dev.cameramatch.vision.EnrollmentSample
import dev.cameramatch.vision.GroupCalibration
import dev.cameramatch.vision.LocalObservation
import dev.cameramatch.vision.OpponentLook
import dev.cameramatch.vision.Point
import dev.cameramatch.vision.ReticleResult
import dev.cameramatch.vision.ShotMatch
import dev.cameramatch.vision.TorsoView
import dev.cameramatch.vision.assessShot
import dev.cameramatch.core.GrenadeSpec
import dev.cameramatch.core.WeaponEffect
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal class MatchController(private val context: Context) : AutoCloseable {
    private val executor = Executors.newSingleThreadExecutor()
    private val closed = AtomicBoolean()
    private val networks = LanNetworks(context)
    private var link: RoomLink? = null
    private var hosting: Embedded? = null
    private var remote: Remote? = null
    private var discovery: AutoCloseable? = null
    private var active = true
    private var generation = 0L
    private var nextSequence = 0L
    private var probe = 0L
    private var offsetMs = 0L
    private var bestRttMs = Long.MAX_VALUE
    private var reconnectDeadline = 0L
    private var reconnectAt = 0L
    private var lastProbeAt = Long.MIN_VALUE
    private var pending: Map<Long, Long> = emptyMap()
    private var acknowledged: Map<Long, Long> = emptyMap()
    private var resetSequenceOnSnapshot = false
    private val groupGallery = GroupSessionBridge()

    /** Filled by the scan before a duel. The camera worker asks it who is in each frame. */
    val opponentLook = OpponentLook()
    private val delayedShots = DelayedShots<Shot>()
    private var reloadAfterShots = false
    private var pendingThrow by mutableStateOf(0L)

    var welcome: Welcome? by mutableStateOf(null)
        private set
    var groupCalibration: GroupCalibration? by mutableStateOf(null)
        private set
    var snapshot: Snapshot? by mutableStateOf(null)
        private set
    var status by mutableStateOf("")
        private set
    var connecting by mutableStateOf(false)
        private set
    var disconnected by mutableStateOf(false)
        private set
    var invitation: LanInvitation? by mutableStateOf(null)
        private set
    var discoveries: List<LanDiscoveredRoom> by mutableStateOf(emptyList())
        private set
    var admission: AdmissionRequested? by mutableStateOf(null)
        private set
    var attemptedShot by mutableStateOf(0L)
        private set
    /** Rounds already fired on this phone that still wait for their camera frame. */
    var waitingShots by mutableStateOf(0)
        private set
    /** Local time of the last throw, for its picture and sound. */
    var thrownAt by mutableStateOf(0L)
        private set
    var damageEvent: Damage? by mutableStateOf(null)
        private set
    var outgoingHit by mutableStateOf<Pair<Long, Boolean>?>(null)
        private set
    var hitEventId by mutableStateOf(0L)
        private set
    var aborted by mutableStateOf<Aborted?>(null)
        private set
    var endReport by mutableStateOf<MatchEnd?>(null)
        private set

    val player: PlayerState? get() = snapshot?.playersList?.firstOrNull { it.slot == welcome?.slot }
    val qualifiedGroups: List<GroupCapability> get() = welcome?.qualifiedGroupsList.orEmpty()
    val displayAmmo: Int get() = ((player?.ammo ?: 0) - pending.size - waitingShots).coerceAtLeast(0)
    val grenades: Int get() = if (pendingThrow > 0) 0 else player?.grenades ?: 0
    val connected: Boolean get() = link != null && !disconnected && active

    private class Embedded(
        val hub: RoomHub,
        val local: LocalRoomLink,
        val listener: TlsRoomListener,
        val address: InetAddress,
        val network: android.net.Network,
        val fingerprint: String,
    ) : AutoCloseable {
        var registration: AutoCloseable? = null
        var lossWatcher: AutoCloseable? = null
        override fun close() {
            lossWatcher?.close()
            registration?.close()
            local.close()
            listener.close()
            hub.close()
        }
    }

    private data class Remote(val host: String, val port: Int, val invite: LanInvitation? = null)

    fun browse() {
        if (discovery != null || welcome != null) return
        val wifi = networks.select()
        if (wifi == null) {
            status = "Connect to shared Wi-Fi or a hotspot to look for rooms."
            return
        }
        discovery = LanDiscovery(context).discover(wifi, { discoveries = it }, { status = it })
    }

    fun createLan() {
        if (connecting || link != null) return
        connecting = true
        status = "Opening a local room…"
        val handle = ++generation
        executor.execute {
            val result = runCatching {
                val network = networks.select() ?: error("Connect to Wi-Fi or a hotspot first.")
                val address = networks.listenerAddress(network) ?: error("This network has no usable local address.")
                val identity = LanIdentity.create()
                val hub = RoomHub(Hosting.LAN)
                try {
                    val listener = TlsRoomListener(hub, identity.context, InetSocketAddress(address, 0), 8)
                    val local = LocalRoomLink(hub) { receiveOnMain(handle, it) }
                    Embedded(hub, local, listener, address, network, identity.fingerprint)
                } catch (failure: Exception) {
                    hub.close()
                    throw failure
                }
            }
            main(handle, discard = { result.getOrNull()?.close() }) {
                result.onSuccess {
                    hosting = it
                    stopDiscovery()
                    it.lossWatcher = networks.observeLoss(it.network) { disconnectHost("The host lost its Wi-Fi connection.") }
                    openLink(it.local, envelope().setCreateRoom(CreateRoom.getDefaultInstance()).build())
                }.onFailure {
                    status = it.message ?: "Couldn't open the local room."
                    connecting = false
                }
            }
        }
    }

    fun joinLan(invite: LanInvitation) {
        connect(
            Remote(invite.host, invite.port, invite),
            envelope().setJoin(Join.newBuilder().setRoomId(invite.roomId).setInvitation(ByteString.copyFromUtf8(invite.token))).build(),
        )
    }

    fun dedicated(host: String, port: Int, code: String?) {
        if (host.isBlank() || port !in 1..65535 || (code != null && !code.matches(Regex("[0-9]{6}")))) {
            status = "Enter a server hostname, a valid port, and a six-digit code when joining."
            return
        }
        val request = if (code == null) envelope().setCreateRoom(CreateRoom.getDefaultInstance())
        else envelope().setJoin(Join.newBuilder().setRoomLocator(code))
        connect(Remote(host, port), request.build())
    }

    private fun connect(endpoint: Remote, first: ClientEnvelope, reconnect: Boolean = false) {
        if (connecting || link != null || closed.get()) return
        if (!reconnect) {
            status = "Connecting…"
            remote = endpoint
        }
        connecting = true
        val handle = ++generation
        executor.execute {
            val result = runCatching {
                val invite = endpoint.invite
                val raw = if (invite == null) {
                    Socket().apply { connect(InetSocketAddress(endpoint.host, endpoint.port), 4_000) }
                } else {
                    val address = InetAddress.getByName(invite.host)
                    val wifi = networks.select(address) ?: error("No Wi-Fi route to the host.")
                    networks.connect(wifi, invite.host, invite.port)
                }
                if (invite == null) {
                    TlsRoomLink.connect(raw, endpoint.host,
                        onMessage = { receiveOnMain(handle, it) }, onLost = { lost(handle) })
                } else {
                    TlsRoomLink.connect(raw, endpoint.host, RoomTls.forPinnedLanHost(invite.certificatePin),
                        verifyHostname = false, onMessage = { receiveOnMain(handle, it) }, onLost = { lost(handle) })
                }
            }
            main(handle, discard = { result.getOrNull()?.close() }) {
                result.onSuccess {
                    stopDiscovery()
                    openLink(it, first)
                }.onFailure {
                    status = if (endpoint.invite != null) {
                        if (it is javax.net.ssl.SSLException) "Host verification failed. Check the invitation with the host."
                        else "Can't reach the host on Wi-Fi. Check the address or try a shared hotspot."
                    } else "Couldn't connect to the server. Check the address and certificate."
                    connecting = false
                    if (reconnect) reconnectAt = SystemClock.elapsedRealtime() + 500
                }
            }
        }
    }

    private fun openLink(connection: RoomLink, first: ClientEnvelope) {
        link = connection
        connection.send(envelope().setHello(Hello.newBuilder().setBuild(1)).build())
        connection.send(first)
        lastProbeAt = Long.MIN_VALUE
        heartbeat()
    }

    private fun receiveOnMain(handle: Long, message: ServerEnvelope) = main(handle) {
        if (!ProtocolVersion.accepts(message.major)) {
            refuse(versionMessage(message.major))
            return@main
        }
        when (message.bodyCase) {
            ServerEnvelope.BodyCase.WELCOME -> {
                resetSequenceOnSnapshot = true
                bestRttMs = Long.MAX_VALUE
                snapshot = null
                endReport = null
                aborted = null
                damageEvent = null
                hitEventId = 0L
                outgoingHit = null
                admission = null
                groupGallery.clear()
                groupCalibration = null
                // Rejoining the same room keeps the scan, so the match can go on.
                if (welcome?.roomId != message.welcome.roomId) opponentLook.clear()
                dropDelayedShots()
                welcome = message.welcome
                disconnected = false
                connecting = false
                reconnectDeadline = 0
                status = ""
                pending = emptyMap()
                acknowledged = emptyMap()
                hosting?.let { host ->
                    host.local.invitation(host.hub)?.let { details ->
                        invitation = LanInvitation(
                            checkNotNull(host.address.hostAddress).substringBefore('%'), host.listener.localPort, details.id,
                            details.invitation, host.fingerprint, details.expiresAtEpochSeconds,
                        )
                        host.registration = LanDiscovery(context).advertise(host.network, details.id,
                            host.listener.localPort, ProtocolVersion.MAJOR) {
                            status = "Room discovery is unavailable. Share the invitation directly."
                        }
                    }
                }
            }
            ServerEnvelope.BodyCase.SNAPSHOT -> {
                val fresh = message.snapshot
                val previous = snapshot
                if (previous != null && fresh.revision < previous.revision) return@main
                if (previous == null) hitEventId = fresh.lastEvent
                if (previous?.matchId != fresh.matchId || resetSequenceOnSnapshot) {
                    resetSequenceOnSnapshot = false
                    nextSequence = fresh.lastProcessedSequence
                    pending = emptyMap()
                    acknowledged = emptyMap()
                    dropDelayedShots()
                    if (previous?.matchId != fresh.matchId) {
                        endReport = null
                        aborted = null
                        outgoingHit = null
                    }
                } else {
                    nextSequence = maxOf(nextSequence, fresh.lastProcessedSequence)
                    pending = pending.filterKeys { it > fresh.lastProcessedSequence && (acknowledged[it] ?: Long.MAX_VALUE) > fresh.revision }
                    acknowledged = acknowledged.filterKeys { it in pending }
                }
                if (fresh.lastProcessedSequence >= pendingThrow || previous?.matchId != fresh.matchId) pendingThrow = 0
                if (fresh.playersList.none { it.slot != welcome?.slot && !it.departed }) opponentLook.clear()
                snapshot = fresh
                groupCalibration = groupGallery.sync(fresh, welcome?.slot ?: 0)
            }
            ServerEnvelope.BodyCase.COMMAND_RESULT -> {
                val ack = message.commandResult
                if (!ack.accepted && ack.sequence == pendingThrow) pendingThrow = 0
                if (!ack.accepted || (snapshot?.revision ?: 0) >= ack.revision) pending = pending - ack.sequence
                else if (ack.sequence in pending) acknowledged = acknowledged + (ack.sequence to ack.revision)
                if (ack.reason == RejectionReason.REJECTION_REASON_OUT_OF_ORDER) {
                    resetSequenceOnSnapshot = true
                    link?.send(envelope().setRequestSnapshot(RequestSnapshot.getDefaultInstance()).build())
                } else if (!ack.accepted && ack.reason != RejectionReason.REJECTION_REASON_UNSPECIFIED) {
                    status = rejectionMessage(ack.reason)
                }
            }
            ServerEnvelope.BodyCase.EVENT -> {
                val event = message.event
                if (event.hasDamage() && event.matchId == snapshot?.matchId && event.eventId > hitEventId) {
                    damageEvent = event.damage
                    hitEventId = event.eventId
                    if (event.damage.shooterSlot == welcome?.slot) {
                        outgoingHit = event.eventId to (event.damage.health == 0)
                    }
                }
            }
            ServerEnvelope.BodyCase.PONG -> {
                val pong = message.pong
                val arrival = SystemClock.elapsedRealtime()
                val rtt = (arrival - pong.localSentAtMs - (pong.serverSentAtMs - pong.serverReceivedAtMs)).coerceAtLeast(0)
                if (bestRttMs == Long.MAX_VALUE || rtt <= maxOf(bestRttMs * 1.5, 5.0)) {
                    val estimate = ((pong.serverReceivedAtMs - pong.localSentAtMs) + (pong.serverSentAtMs - arrival)) / 2
                    offsetMs = if (bestRttMs == Long.MAX_VALUE) estimate else (offsetMs * 3 + estimate) / 4
                    bestRttMs = minOf(bestRttMs, rtt)
                }
            }
            ServerEnvelope.BodyCase.ADMISSION_PENDING -> status = "Waiting for the room owner."
            ServerEnvelope.BodyCase.ADMISSION_REQUESTED -> admission = message.admissionRequested
            ServerEnvelope.BodyCase.MATCH_END -> endReport = message.matchEnd
            ServerEnvelope.BodyCase.ABORTED -> aborted = message.aborted
            ServerEnvelope.BodyCase.ERROR -> {
                val reason = message.error.reason
                status = rejectionMessage(reason)
                if (welcome == null || disconnected) {
                    link?.close()
                    link = null
                    connecting = false
                    reconnectDeadline = 0
                }
            }
            else -> Unit
        }
    }

    fun setReady(ready: Boolean) = control { state ->
        setReady(Ready.newBuilder().setRosterRevision(state.rosterRevision).setCameraReady(ready).setModelReady(ready))
    }

    fun selectWeapon(gunName: String) {
        val weapon = runCatching { dev.cameramatch.protocol.WeaponType.valueOf("WEAPON_TYPE_$gunName") }
            .getOrDefault(dev.cameramatch.protocol.WeaponType.WEAPON_TYPE_RIFLE)
        control {
            setSelectWeapon(dev.cameramatch.protocol.SelectWeapon.newBuilder().setWeapon(weapon))
        }
    }

    fun configureDuration(milliseconds: Int) = control { state ->
        setConfigureRoom(ConfigureRoom.newBuilder().setRosterRevision(state.rosterRevision)
            .setRules(state.rules.toBuilder().setDurationMs(milliseconds)))
    }

    fun configureRoom(rules: Rules, teams: List<TeamAssignment> = emptyList()) = control { state ->
        setConfigureRoom(ConfigureRoom.newBuilder().setRosterRevision(state.rosterRevision)
            .setRules(rules).addAllTeams(teams))
    }

    fun start() = control { state ->
        setStartCalibration(StartCalibration.newBuilder().setRosterRevision(state.rosterRevision))
    }

    fun calibrate() = control { state ->
        setCalibrationStatus(CalibrationStatus.newBuilder().setRosterRevision(state.rosterRevision)
            .setStage(state.calibrationStage).setResult(CalibrationResult.CALIBRATION_RESULT_READY))
    }

    fun reportGroupCalibration() = control { state ->
        val status = groupCalibration
        val builder = CalibrationStatus.newBuilder()
            .setRosterRevision(state.rosterRevision)
            .setStage(state.calibrationStage)
        val subjectReady = status != null && state.hasCalibrationSubject() && state.calibrationSubject !in status.missingSlots
        if (status != null && status.conflictingSlots.isNotEmpty()) {
            builder.setResult(CalibrationResult.CALIBRATION_RESULT_CONFLICT)
                .addAllConflictingSlots(status.conflictingSlots.sorted())
        } else {
            builder.setResult(if (subjectReady) CalibrationResult.CALIBRATION_RESULT_READY else CalibrationResult.CALIBRATION_RESULT_RETRY)
        }
        setCalibrationStatus(builder)
    }

    fun enrollGroupSample(
        observation: LocalObservation,
        center: Point,
        nowNanos: Long,
        generation: Long,
        view: TorsoView,
        sample: EnrollmentSample,
        maxAgeNanos: Long = 100_000_000L,
    ): GroupCalibration? {
        val state = snapshot ?: return null
        val updated = groupGallery.enrollSample(state, observation, center, nowNanos, generation, view, sample, maxAgeNanos)
        if (updated != null) groupCalibration = updated
        return updated
    }

    fun attributeGroupTarget(
        observation: LocalObservation,
        center: Point,
        nowNanos: Long,
        generation: Long,
        maxAgeNanos: Long = 100_000_000L,
    ): PlayerState? {
        val state = snapshot ?: return null
        return groupGallery.attributeTarget(state, observation, center, nowNanos, generation, maxAgeNanos)
    }

    fun rematch() = control { state -> setRematch(Rematch.newBuilder().setPreviousMatchId(state.matchId)) }

    fun approve(approved: Boolean) {
        val request = admission ?: return
        if (!connected) return
        if (link?.send(envelope().setApproveJoin(ApproveJoin.newBuilder().setRequestId(request.requestId).setApproved(approved)).build()) == true) {
            admission = null
        }
    }

    fun shoot(target: PlayerState?) {
        val own = player ?: return
        val state = snapshot ?: return
        val sentRecently = pending.values.maxOrNull()?.let { SystemClock.elapsedRealtime() - it < own.spec.fireIntervalMs - 10 } == true
        if (sentRecently || !canFire(state, own)) return
        val seq = nextSequence + 1
        val shot = Shot.newBuilder().setMatchId(state.matchId).setSequence(seq).setShooterLifeId(own.lifeId)
            .setLocalShotTimeMs(SystemClock.elapsedRealtime())
        if (target != null) shot.setTargetSlot(target.slot).setTargetLifeId(target.lifeId)
        if (link?.send(envelope().setShot(shot).build()) == true) {
            nextSequence = seq
            pending = pending + (seq to SystemClock.elapsedRealtime())
            attemptedShot++
        }
    }

    /** Fires now and lets [sendDelayedShots] decide the hit. The target's current life is fixed at this moment. */
    fun shootDelayed(target: PlayerState?, firedAtNanos: Long, generation: Long) {
        val own = player ?: return
        val state = snapshot ?: return
        if (reloadAfterShots || !canFire(state, own)) return
        val shot = Shot.newBuilder().setMatchId(state.matchId).setShooterLifeId(own.lifeId)
            .setLocalShotTimeMs(firedAtNanos / 1_000_000)
        if (target != null) shot.setTargetSlot(target.slot).setTargetLifeId(target.lifeId)
        if (!delayedShots.fire(shot.build(), firedAtNanos, generation, own.spec.spacingNanos)) return
        waitingShots = delayedShots.size
        attemptedShot++
    }

    fun sendDelayedShots(nowNanos: Long, match: (firedAtNanos: Long, generation: Long) -> ShotMatch) {
        val judged = delayedShots.next(nowNanos, match) ?: return
        waitingShots = delayedShots.size
        val state = snapshot
        val own = player
        // A round from an earlier match or life has nothing left to decide.
        if (state != null && own != null && connected && judged.shot.matchId == state.matchId &&
            judged.shot.shooterLifeId == own.lifeId
        ) {
            val seq = nextSequence + 1
            val shot = judged.shot.toBuilder().setSequence(seq)
            if (assessShot(judged.frame, judged.generation, own.spec.effect == WeaponEffect.SPREAD) != ReticleResult.VISIBLE_PERSON) {
                shot.clearTargetSlot().clearTargetLifeId()
            }
            if (link?.send(envelope().setShot(shot).build()) == true) {
                nextSequence = seq
                pending = pending + (seq to SystemClock.elapsedRealtime())
            }
        }
        if (waitingShots == 0 && reloadAfterShots) {
            reloadAfterShots = false
            reload()
        }
    }

    fun throwGrenade(grenade: GrenadeSpec) {
        val own = player ?: return
        val state = snapshot ?: return
        if (grenades == 0 || !canAct(state, own)) return
        val seq = nextSequence + 1
        val command = ThrowGrenade.newBuilder().setMatchId(state.matchId).setSequence(seq).setThrowerLifeId(own.lifeId)
            .setGrenade(GrenadeType.valueOf("GRENADE_TYPE_${grenade.name}"))
        if (link?.send(envelope().setThrowGrenade(command).build()) == true) {
            nextSequence = seq
            pendingThrow = seq
            thrownAt = SystemClock.elapsedRealtime()
        }
    }

    /** Tells the room whom this phone's camera saw when its own grenade went off, or null for nobody. */
    fun reportGrenade(target: PlayerState?) {
        val own = player ?: return
        val state = snapshot ?: return
        if (!connected) return
        val seq = nextSequence + 1
        val report = GrenadeReport.newBuilder().setMatchId(state.matchId).setSequence(seq).setThrowerLifeId(own.lifeId)
        if (target != null) report.setTargetSlot(target.slot).setTargetLifeId(target.lifeId)
        if (link?.send(envelope().setGrenadeReport(report).build()) == true) nextSequence = seq
    }

    private fun dropDelayedShots() {
        delayedShots.clear()
        waitingShots = 0
        reloadAfterShots = false
    }

    fun reload() {
        if (waitingShots > 0) {
            // The authority refuses rounds that arrive during a reload.
            reloadAfterShots = true
            return
        }
        val own = player ?: return
        val state = snapshot ?: return
        if (canAct(state, own)) {
            val seq = nextSequence + 1
            if (link?.send(envelope().setReload(Reload.newBuilder().setMatchId(state.matchId)
                .setSequence(seq).setShooterLifeId(own.lifeId)).build()) == true
            ) {
                nextSequence = seq
            }
        }
    }

    private fun control(build: ClientEnvelope.Builder.(Snapshot) -> ClientEnvelope.Builder) {
        val state = snapshot ?: return
        if (!connected) return
        val seq = nextSequence + 1
        if (link?.send(envelope().setControlSequence(seq).setControlMatchId(state.matchId).build(state).build()) == true) {
            nextSequence = seq
        }
    }

    fun authorityTime(now: Long = SystemClock.elapsedRealtime()): Long =
        if (snapshot?.hasPausedAtMs() == true) snapshot?.pausedAtMs ?: now + offsetMs else now + offsetMs

    private fun canAct(state: Snapshot, own: PlayerState) = connected &&
        state.phase == RoomPhase.ROOM_PHASE_ACTIVE && !state.hasPausedAtMs() && own.health > 0 &&
        !(own.hasFlashedUntilMs() && own.flashedUntilMs > authorityTime())

    private fun canFire(state: Snapshot, own: PlayerState) = canAct(state, own) && displayAmmo > 0 &&
        (own.spec.loadsSingleRounds || !own.hasReloadUntilMs() || own.reloadUntilMs <= authorityTime())

    fun heartbeat() {
        val now = SystemClock.elapsedRealtime()
        if (link != null && (lastProbeAt == Long.MIN_VALUE || now - lastProbeAt >= 2_000)) {
            link?.send(envelope().setPing(Ping.newBuilder().setNonce(++probe).setLocalSentAtMs(now)).build())
            lastProbeAt = now
            if (pending.values.any { now - it >= 2_000 }) {
                link?.send(envelope().setRequestSnapshot(RequestSnapshot.getDefaultInstance()).build())
            }
        }
        if (reconnectDeadline > now && now >= reconnectAt && link == null && active) {
            val endpoint = remote ?: return
            val credentials = welcome ?: return
            connect(endpoint, envelope().setResume(Resume.newBuilder().setRoomId(credentials.roomId)
                .setReconnectToken(credentials.reconnectToken).setLastEventSeen(snapshot?.lastEvent ?: 0)).build(), true)
        } else if (reconnectDeadline != 0L && now >= reconnectDeadline && disconnected && !connecting) {
            status = "Couldn't rejoin the room."
            reconnectDeadline = 0
        }
    }

    fun foreground(on: Boolean) {
        active = on
        val host = hosting
        if (host != null) {
            if (on) host.hub.resumeLanHost() else host.hub.suspendLanHost()
        } else if (!on && welcome != null && link != null) {
            lost(generation, locally = true)
        }
    }

    private fun lost(handle: Long, locally: Boolean = false) = main(handle) {
        if (locally) link?.close()
        link = null
        connecting = false
        disconnected = true
        pending = emptyMap()
        reloadAfterShots = false
        pendingThrow = 0
        invitation = null
        admission = null
        status = "Connection lost. Trying to rejoin…"
        if (welcome != null && remote != null && reconnectDeadline == 0L) {
            reconnectDeadline = SystemClock.elapsedRealtime() + 10_000
            reconnectAt = SystemClock.elapsedRealtime()
        }
    }

    private fun disconnectHost(message: String) {
        status = message
        disconnected = true
        reloadAfterShots = false
        invitation = null
        admission = null
        val host = hosting
        hosting = null
        val old = link
        link = null
        executor.execute { old?.close(); host?.close() }
    }

    /** Leaves a host that this phone cannot play with. Its late messages must not replace the reason on the screen. */
    private fun refuse(reason: String) {
        disconnectHost(reason)
        generation++
        welcome = null
        connecting = false
        disconnected = false
        reconnectDeadline = 0
    }

    private fun rejectionMessage(reason: RejectionReason): String = when (reason) {
        RejectionReason.REJECTION_REASON_ADMISSION_DENIED -> "The invitation was denied or has expired."
        RejectionReason.REJECTION_REASON_ROOM_NOT_FOUND -> "Room not found."
        RejectionReason.REJECTION_REASON_ROOM_FULL -> "The room is full or the match has started."
        RejectionReason.REJECTION_REASON_UNAUTHENTICATED -> "Room recovery is no longer available."
        RejectionReason.REJECTION_REASON_GROUP_UNQUALIFIED -> "Group play is not enabled for this room yet."
        RejectionReason.REJECTION_REASON_NOT_OWNER -> "Only the room owner can do that."
        RejectionReason.REJECTION_REASON_STALE_ROSTER -> "The roster changed. Please try again."
        RejectionReason.REJECTION_REASON_NOT_READY -> "Not all players are ready yet."
        RejectionReason.REJECTION_REASON_WRONG_PHASE -> "That action isn't available right now."
        RejectionReason.REJECTION_REASON_ROOM_EXPIRED -> "The room has expired."
        RejectionReason.REJECTION_REASON_RATE_LIMITED -> "Too many requests. Slow down briefly."
        RejectionReason.REJECTION_REASON_SERVER_BUSY -> "The host is busy. Please try again."
        RejectionReason.REJECTION_REASON_COOLDOWN -> "Weapon cooling down."
        RejectionReason.REJECTION_REASON_RELOADING -> "Still reloading."
        RejectionReason.REJECTION_REASON_EMPTY -> "Out of ammo. Reload first."
        RejectionReason.REJECTION_REASON_FULL_MAGAZINE -> "Magazine is already full."
        RejectionReason.REJECTION_REASON_ELIMINATED -> "Wait to respawn."
        RejectionReason.REJECTION_REASON_WRONG_LIFE -> "That action expired after respawning."
        RejectionReason.REJECTION_REASON_NO_GRENADE -> "No grenade left. The next life brings another."
        RejectionReason.REJECTION_REASON_FLASHED -> "You can't see yet."
        RejectionReason.REJECTION_REASON_WRONG_MATCH -> "That action belonged to an earlier match."
        else -> "The host rejected the request."
    }

    private fun envelope() = ClientEnvelope.newBuilder().setMajor(ProtocolVersion.MAJOR).setMinor(ProtocolVersion.MINOR)
    private fun stopDiscovery() { discovery?.close(); discovery = null }

    private fun main(handle: Long, discard: () -> Unit = {}, action: () -> Unit) {
        context.mainExecutor.execute {
            if (closed.get() || handle != generation) discard() else action()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        groupGallery.clear()
        opponentLook.clear()
        stopDiscovery()
        val current = link
        val host = hosting
        current?.send(envelope().setLeave(Leave.getDefaultInstance()).build())
        executor.execute { current?.close(); host?.close() }
        executor.shutdown()
    }
}

/** Both phones must follow the same rules, so an older app has to be updated first. */
internal fun versionMessage(hostMajor: Int): String =
    if (hostMajor < ProtocolVersion.MAJOR) "The host has an older version of ALT REALITY. Update the app on that phone, then join again."
    else "This phone has an older version of ALT REALITY. Update the app, then join again."
