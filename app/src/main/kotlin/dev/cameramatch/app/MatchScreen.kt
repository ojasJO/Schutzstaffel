package dev.cameramatch.app

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.RectangleShape

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.cameramatch.camera.CameraSession
import dev.cameramatch.camera.CameraStatus
import dev.cameramatch.lan.LanInvitation
import dev.cameramatch.lan.LanQr
import dev.cameramatch.presentation.WeaponLayer
import dev.cameramatch.protocol.MatchMode
import dev.cameramatch.protocol.RoomPhase
import dev.cameramatch.protocol.TeamAssignment
import dev.cameramatch.vision.EnrollmentSample
import dev.cameramatch.vision.ObservationRing
import dev.cameramatch.vision.ObservationMode
import dev.cameramatch.vision.Point
import dev.cameramatch.vision.ReticleResult
import dev.cameramatch.vision.TorsoView
import dev.cameramatch.vision.YolactModel
import dev.cameramatch.vision.assessGroupReticle
import dev.cameramatch.vision.assessReticle
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun MatchScreen(
    activity: ComponentActivity,
    online: Boolean,
    permission: CameraPermission,
    requestCamera: () -> Unit,
    openSettings: () -> Unit,
    goHome: () -> Unit,
) {
    val client = remember(activity) { MatchController(activity.applicationContext) }
    val settings = gameSettings(activity)
    val reduceEffects = thermalQuality(activity)
    val focused = LocalWindowInfo.current.isWindowFocused
    var foreground by remember { mutableStateOf(true) }
    var scanning by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var modelFailure by remember { mutableStateOf<String?>(null) }
    var cameraSession by remember { mutableStateOf<CameraSession?>(null) }
    val frames = remember { ObservationRing() }
    val delayedHits = remember(activity) { visionCandidate(activity) != null }
    val maxFrameAge = if (delayedHits) DelayedFrameNanos else LiveFrameNanos
    var lastFreshMs by remember { mutableLongStateOf(Long.MIN_VALUE) }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val state = client.snapshot
    val own = client.player
    val phase = state?.phase
    val round = phase == RoomPhase.ROOM_PHASE_ACTIVE || phase == RoomPhase.ROOM_PHASE_COUNTDOWN
    val showCamera = foreground && permission == CameraPermission.Granted &&
        phase in setOf(RoomPhase.ROOM_PHASE_LOBBY, RoomPhase.ROOM_PHASE_CALIBRATION, RoomPhase.ROOM_PHASE_COUNTDOWN, RoomPhase.ROOM_PHASE_ACTIVE)

    DisposableEffect(activity, client) {
        val lifecycle = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_START) {
                foreground = event == Lifecycle.Event.ON_START
                client.foreground(foreground)
                if (!foreground) {
                    frames.invalidate(SystemClock.elapsedRealtimeNanos())
                    lastFreshMs = Long.MIN_VALUE
                }
            }
        }
        activity.lifecycle.addObserver(lifecycle)
        onDispose { activity.lifecycle.removeObserver(lifecycle); client.close() }
    }
    DisposableEffect(round) {
        if (round) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    LaunchedEffect(client) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            client.heartbeat()
            delay(40)
        }
    }

    LaunchedEffect(client, client.waitingShots > 0) {
        while (client.waitingShots > 0) {
            val at = SystemClock.elapsedRealtimeNanos()
            client.sendDelayedShots(at) { firedAt, firedGeneration -> frames.match(firedAt, firedGeneration, at) }
            delay(8)
        }
    }

    val generation = cameraSession?.previewGeneration
    // Compose cannot see new frames in the ring. The 40 ms clock makes Ready and the crosshair follow them.
    val current = remember(now, generation) {
        frames.select(SystemClock.elapsedRealtimeNanos(), generation, maxAgeNanos = maxFrameAge)
    }
    val center = current?.let { Point(it.previewWidth / 2.0, it.previewHeight / 2.0) }
    val groupMode = state != null && state.rules.mode != MatchMode.MATCH_MODE_DUEL
    val evaluated = when {
        center == null || generation == null -> ReticleResult.STALE
        groupMode -> assessGroupReticle(current, center, SystemClock.elapsedRealtimeNanos(), checkNotNull(generation)).result
        else -> assessReticle(current, center, SystemClock.elapsedRealtimeNanos(), checkNotNull(generation), maxFrameAge)
    }

    if (scanning && permission == CameraPermission.Granted && client.welcome == null) {
        Box(Modifier.fillMaxSize()) {
            InviteScanner(activity) {
                scanning = false
                client.joinLan(it)
            }
            TextButton(onClick = { scanning = false }, modifier = Modifier.safeDrawingPadding().align(Alignment.TopStart)) {
                Text("Cancel scan", color = Color.White)
            }
        }
        return
    }

    val connectingMenu = client.welcome == null && !round && !showCamera
    RoomSurface(connectingMenu) {
        Box(Modifier.fillMaxSize()) {
            if (connectingMenu) AltRealityArtwork()
            if (showCamera) {
                MatchCamera(activity, frames, groupMode, onSession = { cameraSession = it }, onStatus = { failure ->
                    modelFailure = failure
                    if (failure != null) lastFreshMs = Long.MIN_VALUE
                }) { activeGeneration ->
                    if (frames.select(SystemClock.elapsedRealtimeNanos(), activeGeneration, maxAgeNanos = maxFrameAge) != null) {
                        lastFreshMs = SystemClock.elapsedRealtime()
                    }
                }
            }
            if (round && own != null && state != null) {
                val authorityNow = client.authorityTime(now)
                val lastFresh = lastFreshMs != Long.MIN_VALUE && now - lastFreshMs <= 700
                val firingAllowed = foreground && focused && generation != null && client.connected && phase == RoomPhase.ROOM_PHASE_ACTIVE &&
                    !state.hasPausedAtMs() && own.health > 0 && lastFresh && !menu && modelFailure == null
                val opponent = if (groupMode && current != null && generation != null) {
                    client.attributeGroupTarget(current, checkNotNull(center), SystemClock.elapsedRealtimeNanos(), checkNotNull(generation))
                } else {
                    state.playersList.singleOrNull { it.slot != own.slot && !it.departed }
                }
                val friendlyTarget = state.rules.mode == MatchMode.MATCH_MODE_TEAMS &&
                    opponent != null && opponent.hasTeam() && own.hasTeam() && opponent.team == own.team
                val protected = friendlyTarget ||
                    (opponent?.hasProtectedUntilMs() == true && opponent.protectedUntilMs > authorityNow)
                val shoot = fire@{
                    val evalNow = SystemClock.elapsedRealtimeNanos()
                    val gen = cameraSession?.previewGeneration ?: return@fire
                    if (delayedHits && !groupMode) {
                        client.shootDelayed(state.playersList.singleOrNull { it.slot != own.slot && !it.departed }, evalNow, gen)
                        return@fire
                    }
                    val latest = frames.select(evalNow, gen)
                    val candidate = if (latest != null) {
                        val point = Point(latest.previewWidth / 2.0, latest.previewHeight / 2.0)
                        if (groupMode) client.attributeGroupTarget(latest, point, evalNow, gen)
                        else if (assessReticle(latest, point, evalNow, gen) == ReticleResult.VISIBLE_PERSON) {
                            state.playersList.singleOrNull { it.slot != own.slot && !it.departed }
                        } else null
                    } else null
                    client.shoot(candidate)
                }
                val hitEvent = if (client.damageEvent?.shooterSlot == own.slot) client.hitEventId else 0L
                val reloading = own.hasReloadUntilMs() && own.reloadUntilMs > authorityNow
                if (showCamera && !state.hasPausedAtMs() && client.connected) {
                    WeaponLayer(
                        modifier = Modifier.fillMaxSize(),
                        mirrored = settings.mirrored,
                        reducedMotion = settings.reducedMotion || reduceEffects,
                        volume = settings.volume,
                        haptics = settings.haptics,
                        shot = client.attemptedShot,
                        hit = hitEvent,
                        damage = if (client.damageEvent?.targetSlot == own.slot) client.hitEventId else 0L,
                        reloadEnd = if (reloading) now + (own.reloadUntilMs - authorityNow) else 0L,
                        alive = own.health > 0,
                    )
                }
                RoundHud(
                    health = own.health,
                    ammo = client.displayAmmo,
                    eliminations = own.eliminations,
                    seconds = ((state.endsAtMs - authorityNow + 999) / 1000).coerceAtLeast(0),
                    status = when {
                        client.disconnected -> client.status
                        state.hasPausedAtMs() -> "Match paused while a player reconnects"
                        phase == RoomPhase.ROOM_PHASE_COUNTDOWN -> "Starting in ${((state.startsAtMs - authorityNow + 999) / 1000).coerceAtLeast(0)}"
                        own.health == 0 -> "Respawn in ${((own.respawnAtMs - authorityNow + 999) / 1000).coerceAtLeast(0)}"
                        modelFailure != null -> modelFailure
                        !lastFresh -> "Camera results are stale. Hold still or improve the lighting."
                        evaluated == ReticleResult.AMBIGUOUS -> "Keep uninvolved people out of the play area."
                        else -> null
                    },
                    reloading = reloading,
                    reticle = evaluated,
                    protected = protected,
                    firingAllowed = firingAllowed,
                    hitEvent = hitEvent,
                    mirrored = settings.mirrored,
                    onFire = shoot,
                    onReload = client::reload,
                    onMenu = { menu = true },
                )
                if (menu) AlertDialog(
                    onDismissRequest = { menu = false },
                    title = { Text("Match menu") },
                    text = { Text("Players in the room can keep playing.") },
                    confirmButton = { TextButton(onClick = { menu = false }) { Text("Return to match") } },
                    dismissButton = { TextButton(onClick = goHome) { Text("Leave room") } },
                )
            } else {
                val calibrating = phase == RoomPhase.ROOM_PHASE_CALIBRATION && showCamera
                if (calibrating) Canvas(Modifier.fillMaxSize()) {
                    val span = 10.dp.toPx()
                    val color = if (evaluated == ReticleResult.VISIBLE_PERSON) Color(0xff8affaf) else Color.White
                    drawLine(color, this.center + Offset(-span, 0f), this.center + Offset(span, 0f), 2.dp.toPx())
                    drawLine(color, this.center + Offset(0f, -span), this.center + Offset(0f, span), 2.dp.toPx())
                }
                Column(
                    Modifier.align(if (calibrating) Alignment.CenterEnd else Alignment.Center)
                        .safeDrawingPadding().widthIn(max = if (calibrating) 235.dp else 620.dp).fillMaxWidth()
                        .then(if (connectingMenu) Modifier.padding(horizontal = 16.dp) else Modifier)
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                            if (connectingMenu) RoundedCornerShape(12.dp) else RectangleShape)
                        .verticalScroll(rememberScrollState()).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(onClick = goHome) { Text(if (client.welcome == null) "Back" else "Leave room") }
                    if (client.status.isNotEmpty()) Text(client.status)
                    if (client.welcome == null) {
                        if (scanning && permission != CameraPermission.Granted) {
                            CameraCheck(permission, requestCamera, openSettings)
                        } else ConnectForm(client, online) {
                            scanning = true
                            if (permission == CameraPermission.Request || permission == CameraPermission.Retry) requestCamera()
                        }
                    } else if (state != null) {
                        val owner = state.ownerSlot == own?.slot
                        when (phase) {
                            RoomPhase.ROOM_PHASE_LOBBY, RoomPhase.ROOM_PHASE_CALIBRATION -> {
                                Text(if (phase == RoomPhase.ROOM_PHASE_LOBBY) "Lobby" else "Calibration",
                                    style = MaterialTheme.typography.headlineSmall)
                                val expectedRoster = if (state.rules.mode == MatchMode.MATCH_MODE_DUEL) "2" else "3–8"
                                Text("You are Player ${own?.slot ?: client.welcome?.slot}. ${state.playersCount}/$expectedRoster players joined.")
                                if (phase == RoomPhase.ROOM_PHASE_LOBBY) {
                                    client.invitation?.let { InviteDisplay(it) }
                                    client.welcome?.takeIf { it.hasRoomLocator() }?.let { Text("Room code ${it.roomLocator}") }
                                    client.admission?.let { request ->
                                        Text("Join request ${request.requestId}")
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Button(onClick = { client.approve(true) }) { Text("Admit") }
                                            OutlinedButton(onClick = { client.approve(false) }) { Text("Deny") }
                                        }
                                    }
                                    if (owner && client.qualifiedGroups.isNotEmpty()) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            FilterChip(
                                                selected = state.rules.mode == MatchMode.MATCH_MODE_DUEL,
                                                onClick = {
                                                    client.configureRoom(state.rules.toBuilder().setMode(MatchMode.MATCH_MODE_DUEL).build())
                                                },
                                                label = { Text("Duel") },
                                            )
                                            for (mode in client.qualifiedGroups.map { it.mode }.distinct()) {
                                                FilterChip(
                                                    selected = state.rules.mode == mode,
                                                    onClick = {
                                                        val teams = if (mode == MatchMode.MATCH_MODE_TEAMS) {
                                                            state.playersList.sortedBy { it.slot }.mapIndexed { index, member ->
                                                                TeamAssignment.newBuilder().setSlot(member.slot).setTeam(index % 2 + 1).build()
                                                            }
                                                        } else emptyList()
                                                        client.configureRoom(state.rules.toBuilder().setMode(mode).build(), teams)
                                                    },
                                                    label = { Text(if (mode == MatchMode.MATCH_MODE_TEAMS) "Teams" else "FFA") },
                                                )
                                            }
                                        }
                                    }
                                    if (owner) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        for (minutes in listOf(3, 5, 10)) FilterChip(
                                            selected = state.rules.durationMs == minutes * 60_000,
                                            onClick = { client.configureDuration(minutes * 60_000) },
                                            label = { Text("$minutes min") },
                                        )
                                    }
                                }
                                if (permission != CameraPermission.Granted) CameraCheck(permission, requestCamera, openSettings)
                                else {
                                    Text(modelFailure ?: if (current == null) "Waiting for a usable camera frame." else "Camera and local model ready.")
                                    if (phase == RoomPhase.ROOM_PHASE_CALIBRATION) {
                                        if (!groupMode) {
                                            Text("Use a clear, private area with both players. Check that you can see the other player under the crosshair.")
                                            Button(onClick = {
                                                val gen = cameraSession?.previewGeneration ?: return@Button
                                                val capturedAt = SystemClock.elapsedRealtimeNanos()
                                                val frame = frames.select(capturedAt, gen, maxAgeNanos = maxFrameAge) ?: return@Button
                                                val point = Point(frame.previewWidth / 2.0, frame.previewHeight / 2.0)
                                                if (assessReticle(frame, point, capturedAt, gen, maxFrameAge) == ReticleResult.VISIBLE_PERSON) client.calibrate()
                                            }, enabled = evaluated == ReticleResult.VISIBLE_PERSON && own?.calibrated != true) {
                                                Text(if (own?.calibrated == true) "Calibrated" else "Confirm calibration")
                                            }
                                        } else {
                                            val subjectSlot = if (state.hasCalibrationSubject()) state.calibrationSubject else 0
                                            Text("Stage ${state.calibrationStage}: Player $subjectSlot")
                                            if (subjectSlot == own?.slot) {
                                                Text("Step into the clear area while other players scan your outfit.")
                                            } else {
                                                val gallery = client.groupCalibration
                                                val stageSamples = remember(state.rosterRevision, state.calibrationStage, subjectSlot) {
                                                    mutableStateMapOf<TorsoView, Int>()
                                                }
                                                val canSample = current != null && center != null && generation != null &&
                                                    assessReticle(current, center, SystemClock.elapsedRealtimeNanos(), checkNotNull(generation)) == ReticleResult.VISIBLE_PERSON
                                                Text("Point at Player $subjectSlot and tap Front, Side, and Back twice (train + check).")
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    for (view in TorsoView.entries) {
                                                        val count = stageSamples[view] ?: 0
                                                        OutlinedButton(
                                                            enabled = canSample,
                                                            onClick = {
                                                                val gen = cameraSession?.previewGeneration ?: return@OutlinedButton
                                                                val capturedAt = SystemClock.elapsedRealtimeNanos()
                                                                val latest = frames.select(capturedAt, gen) ?: return@OutlinedButton
                                                                val pt = Point(latest.previewWidth / 2.0, latest.previewHeight / 2.0)
                                                                val kind = if (count % 2 == 0) EnrollmentSample.TRAIN else EnrollmentSample.HELD_OUT
                                                                if (client.enrollGroupSample(latest, pt, capturedAt, gen, view, kind) != null) {
                                                                    stageSamples[view] = count + 1
                                                                }
                                                            },
                                                        ) { Text("${view.name.lowercase().replaceFirstChar { it.uppercase() }} ($count/2)") }
                                                    }
                                                }
                                                if (gallery != null && gallery.conflictingSlots.isNotEmpty()) {
                                                    Text("Similar outfits detected for slots: ${gallery.conflictingSlots.sorted().joinToString()}")
                                                }
                                                Button(
                                                    onClick = client::reportGroupCalibration,
                                                    enabled = own?.calibrated != true && gallery != null &&
                                                        (subjectSlot !in gallery.missingSlots || gallery.conflictingSlots.isNotEmpty()),
                                                ) {
                                                    Text(when {
                                                        own?.calibrated == true -> "Calibrated"
                                                        gallery?.conflictingSlots?.isNotEmpty() == true -> "Report conflict"
                                                        else -> "Confirm stage"
                                                    })
                                                }
                                            }
                                        }
                                    } else {
                                        Button(onClick = {
                                            if (own?.ready == true) client.setReady(false)
                                            else if (frames.select(SystemClock.elapsedRealtimeNanos(), cameraSession?.previewGeneration,
                                                    maxAgeNanos = maxFrameAge) != null) {
                                                client.setReady(true)
                                            }
                                        },
                                            enabled = own?.ready == true || current != null && modelFailure == null) {
                                            Text(if (own?.ready == true) "Cancel ready" else "Ready")
                                        }
                                        val canStart = state.playersList.all { it.ready } && when (state.rules.mode) {
                                            MatchMode.MATCH_MODE_DUEL -> state.playersCount == 2
                                            MatchMode.MATCH_MODE_FREE_FOR_ALL -> client.qualifiedGroups.any {
                                                it.mode == MatchMode.MATCH_MODE_FREE_FOR_ALL && it.playerCount == state.playersCount
                                            }
                                            MatchMode.MATCH_MODE_TEAMS -> client.qualifiedGroups.any {
                                                it.mode == MatchMode.MATCH_MODE_TEAMS && it.playerCount == state.playersCount
                                            } && state.playersList.count { it.team == 1 } == state.playersCount / 2
                                            else -> false
                                        }
                                        if (owner) Button(onClick = client::start, enabled = canStart) { Text("Start calibration") }
                                    }
                                }
                            }
                            RoomPhase.ROOM_PHASE_RESULTS -> {
                                Text("Results", style = MaterialTheme.typography.headlineSmall)
                                if (state.rules.mode == MatchMode.MATCH_MODE_TEAMS && state.teamScoresCount > 0) {
                                    Text(state.teamScoresList.joinToString(" · ") { "Team ${it.team}: ${it.eliminations}" })
                                }
                                val winners = client.endReport?.winningSlotsList.orEmpty()
                                if (winners.size == 1) Text("Player ${winners.first()} wins") else if (winners.size > 1) Text("Draw")
                                for (entry in state.playersList.sortedByDescending { it.eliminations }) {
                                    val accuracy = if (entry.acceptedShots == 0) 0 else entry.confirmedHits * 100 / entry.acceptedShots
                                    Text("Player ${entry.slot} · ${entry.eliminations} eliminations · ${entry.deaths} deaths · $accuracy% accuracy")
                                }
                                if (owner) Button(onClick = client::rematch) { Text("Rematch") }
                            }
                            RoomPhase.ROOM_PHASE_ABORTED, RoomPhase.ROOM_PHASE_CLOSED -> Text("The room ended.")
                            else -> Text("Waiting for the room…")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RoomSurface(connectingMenu: Boolean, content: @Composable () -> Unit) {
    val colors = if (connectingMenu) AltRealityColors else MaterialTheme.colorScheme
    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize(), content = content)
    }
}

@Composable
private fun ConnectForm(client: MatchController, online: Boolean, scan: () -> Unit) {
    var host by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("8443") }
    var code by rememberSaveable { mutableStateOf("") }
    var text by rememberSaveable { mutableStateOf("") }
    val invite = remember(text) { LanInvitation.parse(text.trim()) }
    Text(if (online) "Internet play" else "Local play", style = MaterialTheme.typography.headlineSmall)
    if (online) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(host, { host = it }, label = { Text("Server hostname") }, singleLine = true, modifier = Modifier.weight(2f))
            OutlinedTextField(port, { port = it }, label = { Text("Port") }, singleLine = true, modifier = Modifier.weight(1f))
            OutlinedTextField(code, { code = it }, label = { Text("Room code") }, singleLine = true, modifier = Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !client.connecting, onClick = { client.dedicated(host.trim(), port.toIntOrNull() ?: 0, null) }) { Text("Create") }
            OutlinedButton(enabled = !client.connecting, onClick = { client.dedicated(host.trim(), port.toIntOrNull() ?: 0, code.trim()) }) { Text("Join") }
        }
    } else {
        OutlinedTextField(text, { text = it }, label = { Text("Verified invitation") },
            modifier = Modifier.fillMaxWidth(), singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !client.connecting, onClick = client::createLan) { Text("Create") }
            OutlinedButton(enabled = invite != null && !client.connecting, onClick = { invite?.let(client::joinLan) }) { Text("Join") }
            OutlinedButton(enabled = !client.connecting, onClick = scan) { Text("Scan QR") }
            OutlinedButton(enabled = !client.connecting, onClick = client::browse) { Text("Find rooms") }
        }
        for (room in client.discoveries) {
            Text("Nearby room on port ${room.port}. Ask the host for its verified invitation.")
        }
    }
}

@Composable
private fun InviteDisplay(invite: LanInvitation) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }) { Text("Share invitation") }
    if (!open) return
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = { open = false }, title = { Text("Room invitation") },
        text = {
            Column {
                val qr = remember(invite) { LanQr.encode(invite).asImageBitmap() }
                Image(qr, contentDescription = "Room invitation QR code", modifier = Modifier.size(180.dp))
                Text("Scan the code on the other phone, or copy the verified invitation.")
            }
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch { clipboard.setClipEntry(ClipEntry(android.content.ClipData.newPlainText("Room invitation", invite.encode()))) }
                open = false
            }) { Text("Copy invitation") }
        },
        dismissButton = { TextButton(onClick = { open = false }) { Text("Done") } },
    )
}

@Composable
private fun InviteScanner(activity: ComponentActivity, onInvite: (LanInvitation) -> Unit) {
    val preview = remember { PreviewView(activity) }
    val callback by rememberUpdatedState(onInvite)
    var reported by remember { mutableStateOf(false) }
    DisposableEffect(preview) {
        val session = CameraSession(preview, activity, {}) { frame ->
            val plane = frame.planes.first()
            val invite = LanQr.decode(plane.buffer, frame.width, frame.height, plane.rowStride, plane.pixelStride)
            if (invite != null) activity.mainExecutor.execute {
                if (!reported) { reported = true; callback(invite) }
            }
        }
        onDispose { reported = true; session.close() }
    }
    AndroidView(factory = { preview }, modifier = Modifier.fillMaxSize())
}

@Composable
private fun MatchCamera(
    activity: ComponentActivity,
    frames: ObservationRing,
    groupMode: Boolean,
    onSession: (CameraSession?) -> Unit,
    onStatus: (String?) -> Unit,
    onFrame: (Long) -> Unit,
) {
    val preview = remember { PreviewView(activity) }
    val mode = if (groupMode) ObservationMode.GROUP else ObservationMode.DUEL
    val analysisMode = remember { AtomicReference(mode) }
    SideEffect {
        if (analysisMode.getAndSet(mode) != mode) frames.invalidate(SystemClock.elapsedRealtimeNanos())
    }
    val frameCallback by rememberUpdatedState(onFrame)
    val statusCallback by rememberUpdatedState(onStatus)
    DisposableEffect(preview) {
        var disposed = false
        val worker = Executors.newSingleThreadExecutor()
        val model = AtomicReference<YolactModel>()
        lateinit var session: CameraSession
        session = CameraSession(preview, activity, { status ->
            if (status is CameraStatus.Failed) statusCallback(status.reason)
        }, worker) { frame ->
            val frameMode = analysisMode.get()
            val result = model.get()?.observe(frame, frameMode)
            if (result != null && frameMode == analysisMode.get() && frames.record(result, session.previewGeneration)) {
                activity.mainExecutor.execute {
                    val currentGeneration = session.previewGeneration
                    if (!disposed && currentGeneration != null && currentGeneration == result.transformGeneration &&
                        frameMode == analysisMode.get()
                    ) {
                        statusCallback(null)
                        frameCallback(currentGeneration)
                    }
                }
            }
        }
        onSession(session)
        worker.execute {
            val result = runCatching { openVisionModel(activity) }
            model.set(result.getOrNull())
            activity.mainExecutor.execute {
                if (!disposed && result.isFailure) statusCallback("The local camera model couldn't be verified.")
            }
        }
        val sensors = activity.getSystemService(SensorManager::class.java)
        val gyro = sensors?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val motion = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (event.values.take(3).sumOf { (it * it).toDouble() } > 6.25) {
                    frames.markRapidMotion(SystemClock.elapsedRealtimeNanos())
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (gyro != null) sensors.registerListener(motion, gyro, SensorManager.SENSOR_DELAY_GAME)
        onDispose {
            disposed = true
            sensors?.unregisterListener(motion)
            frames.invalidate(SystemClock.elapsedRealtimeNanos())
            session.close()
            onSession(null)
            worker.execute { model.getAndSet(null)?.close() }
            worker.shutdown()
        }
    }
    AndroidView(factory = { preview }, modifier = Modifier.fillMaxSize())
}

@Composable
private fun RoundHud(
    health: Int,
    ammo: Int,
    eliminations: Int,
    seconds: Long,
    status: String?,
    reloading: Boolean,
    reticle: ReticleResult,
    protected: Boolean,
    firingAllowed: Boolean,
    hitEvent: Long,
    mirrored: Boolean,
    onFire: () -> Unit,
    onReload: () -> Unit,
    onMenu: () -> Unit,
) {
    var held by remember { mutableStateOf(false) }
    var confirmed by remember { mutableStateOf(false) }
    val fire by rememberUpdatedState(onFire)
    LaunchedEffect(held, firingAllowed) {
        if (!firingAllowed) held = false
        while (held && firingAllowed) {
            delay(200)
            if (held && firingAllowed) fire()
        }
    }
    LaunchedEffect(hitEvent) {
        confirmed = false
        if (hitEvent > 0) {
            confirmed = true
            delay(180)
            confirmed = false
        }
    }
    Box(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            val color = when {
                reticle == ReticleResult.VISIBLE_PERSON && protected -> Color.Yellow
                reticle == ReticleResult.VISIBLE_PERSON -> Color(0xff8affaf)
                else -> Color.White
            }
            val width = 2.dp.toPx()
            val span = 12.dp.toPx()
            drawLine(color, center.copy(x = center.x - span), center.copy(x = center.x + span), width)
            drawLine(color, center.copy(y = center.y - span), center.copy(y = center.y + span), width)
            if (confirmed) {
                drawLine(Color(0xff8affaf), center - Offset(span, span), center + Offset(span, span), width)
                drawLine(Color(0xff8affaf), center + Offset(-span, span), center + Offset(span, -span), width)
            }
        }
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
            HudText("$health health", Modifier.align(Alignment.TopStart))
            HudText("%d:%02d".format(seconds / 60, seconds % 60), Modifier.align(Alignment.TopCenter))
            Row(Modifier.align(Alignment.TopEnd), verticalAlignment = Alignment.CenterVertically) {
                HudText("$eliminations eliminations")
                TextButton(onClick = onMenu) { HudText("Menu") }
            }
            status?.let { HudText(it, Modifier.align(Alignment.Center).offset(y = 40.dp)) }
            HudText(if (reloading) "Reloading" else "$ammo rounds",
                Modifier.align(if (mirrored) Alignment.BottomEnd else Alignment.BottomStart))
            Row(Modifier.align(if (mirrored) Alignment.BottomStart else Alignment.BottomEnd), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = onReload, enabled = firingAllowed && !reloading) { HudText("Reload") }
                Box(
                    Modifier.size(76.dp).background(if (held) Color(0xffb03d32) else Color(0xcc642f2a))
                        .semantics {
                            role = Role.Button
                            if (firingAllowed) onClick { fire(); true }
                        }
                        .pointerInput(firingAllowed) {
                            if (firingAllowed) detectTapGestures(onPress = {
                                fire()
                                held = true
                                try { tryAwaitRelease() } finally { held = false }
                            })
                        },
                    contentAlignment = Alignment.Center,
                ) { Text("Fire", color = Color.White) }
            }
        }
    }
}

@Composable
private fun HudText(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Color.White, modifier = modifier.background(Color.Black.copy(alpha = 0.75f)).padding(7.dp))
}
