package dev.cameramatch.app

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import dev.cameramatch.vision.LocalObservation
import dev.cameramatch.vision.ObservationMode
import dev.cameramatch.vision.ObservationRing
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

private data class MatchAnalysis(val generation: Long, val ageNanos: Long)

private val CameraPhases = setOf(
    RoomPhase.ROOM_PHASE_LOBBY,
    RoomPhase.ROOM_PHASE_CALIBRATION,
    RoomPhase.ROOM_PHASE_COUNTDOWN,
    RoomPhase.ROOM_PHASE_ACTIVE,
)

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
    var lastAnalysis by remember { mutableStateOf<MatchAnalysis?>(null) }
    val frames = remember { ObservationRing() }
    val delayedHits = remember(activity) { visionCandidate(activity) != null }
    val maxFrameAge = if (delayedHits) DelayedFrameNanos else LiveFrameNanos
    var lastFreshMs by remember { mutableLongStateOf(Long.MIN_VALUE) }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val state = client.snapshot
    val own = client.player
    val phase = state?.phase
    val round = phase == RoomPhase.ROOM_PHASE_ACTIVE || phase == RoomPhase.ROOM_PHASE_COUNTDOWN
    val showCamera = foreground && permission == CameraPermission.Granted && phase in CameraPhases

    DisposableEffect(activity, client) {
        val lifecycle = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_START) {
                foreground = event == Lifecycle.Event.ON_START
                client.foreground(foreground)
                if (!foreground) {
                    frames.invalidate(SystemClock.elapsedRealtimeNanos())
                    lastAnalysis = null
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

    val groupMode = state != null && state.rules.mode != MatchMode.MATCH_MODE_DUEL
    val effectiveMaxFrameAge = if (groupMode) LiveFrameNanos else maxFrameAge
    val evalNanos = SystemClock.elapsedRealtimeNanos()
    val generation = cameraSession?.previewGeneration
    val analysis = lastAnalysis?.takeIf { it.generation == generation }
    val cameraWarmedUp = showCamera && analysis != null && modelFailure == null
    // Compose cannot see new frames in the ring. The 40 ms clock makes Ready and the crosshair follow them.
    val current = remember(now, generation, effectiveMaxFrameAge) {
        frames.select(evalNanos, generation, maxAgeNanos = effectiveMaxFrameAge)
    }
    val center = current?.let { Point(it.previewWidth / 2.0, it.previewHeight / 2.0) }
    val evaluated = when {
        center == null || generation == null -> ReticleResult.STALE
        groupMode -> assessGroupReticle(current, center, evalNanos, checkNotNull(generation), effectiveMaxFrameAge).result
        else -> assessReticle(current, center, evalNanos, checkNotNull(generation), effectiveMaxFrameAge)
    }

    if (scanning && permission == CameraPermission.Granted && client.welcome == null) {
        AltRealityHudTheme {
            Box(Modifier.fillMaxSize().background(AltPalette.SoftBlack)) {
                InviteScanner(activity) {
                    scanning = false
                    client.joinLan(it)
                }
                HudPill(
                    modifier = Modifier.safeDrawingPadding().padding(14.dp).align(Alignment.TopStart),
                    padding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    TextButton(onClick = { scanning = false }, modifier = Modifier.heightIn(min = 44.dp)) {
                        Text("Cancel scan", color = AltPalette.WarmOffWhite, style = MaterialTheme.typography.labelLarge)
                    }
                }
                HudPill(
                    modifier = Modifier.safeDrawingPadding().padding(14.dp).align(Alignment.BottomCenter),
                    accentBorder = true,
                ) {
                    Text(
                        "Point the camera at the host’s invitation QR code.",
                        color = AltPalette.WarmOffWhite,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
        return
    }

    val connectingMenu = client.welcome == null && !round && !showCamera
    val lightMenu = connectingMenu || (!showCamera && !round)

    RoomSurface(lightMenu = lightMenu) {
        Box(Modifier.fillMaxSize()) {
            if (lightMenu) MenuBackdrop(showArchitecturalArt = false) {}
            if (showCamera) {
                MatchCamera(activity, frames, groupMode, onSession = {
                    cameraSession = it
                    lastAnalysis = null
                }, onStatus = { failure ->
                    modelFailure = failure
                    if (failure != null) {
                        lastAnalysis = null
                        lastFreshMs = Long.MIN_VALUE
                    }
                }) { frame, recorded ->
                    val observedAt = SystemClock.elapsedRealtimeNanos()
                    if (!round && foreground && observedAt >= frame.completedAtNanos && frame.completedAtNanos >= frame.sceneTimeNanos) {
                        lastAnalysis = MatchAnalysis(frame.transformGeneration, observedAt - frame.sceneTimeNanos)
                    }
                    if (recorded && frames.select(observedAt, frame.transformGeneration, maxAgeNanos = effectiveMaxFrameAge) != null) {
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
                    client.attributeGroupTarget(current, checkNotNull(center), evalNanos, checkNotNull(generation), effectiveMaxFrameAge)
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
                    val latest = frames.select(evalNow, gen, maxAgeNanos = effectiveMaxFrameAge)
                    val candidate = if (latest != null) {
                        val point = Point(latest.previewWidth / 2.0, latest.previewHeight / 2.0)
                        if (groupMode) client.attributeGroupTarget(latest, point, evalNow, gen, effectiveMaxFrameAge)
                        else if (assessReticle(latest, point, evalNow, gen, effectiveMaxFrameAge) == ReticleResult.VISIBLE_PERSON) {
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
                        !focused -> "Tap the screen to resume firing."
                        !lastFresh -> "Camera results are stale. Hold steady or improve lighting."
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
                    containerColor = Color(0xFF1A1815),
                    titleContentColor = AltPalette.WarmOffWhite,
                    textContentColor = Color(0xFFC9C1B4),
                    shape = RoundedCornerShape(22.dp),
                    title = { Text("Match menu", style = MaterialTheme.typography.headlineSmall) },
                    text = { Text("Other players in the room can keep playing while you return home.") },
                    confirmButton = {
                        Button(
                            onClick = { menu = false },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AltPalette.ChampagneGold,
                                contentColor = AltPalette.SoftBlack,
                            ),
                            shape = RoundedCornerShape(999.dp),
                        ) { Text("Return to match") }
                    },
                    dismissButton = {
                        TextButton(onClick = goHome) { Text("Leave room", color = AltPalette.MutedRedDark) }
                    },
                )
            } else {
                val calibrating = phase == RoomPhase.ROOM_PHASE_CALIBRATION && showCamera
                if (calibrating) Canvas(Modifier.fillMaxSize()) {
                    val span = 12.dp.toPx()
                    val gap = 4.dp.toPx()
                    val color = if (evaluated == ReticleResult.VISIBLE_PERSON) AltPalette.ChampagneGold else AltPalette.WarmOffWhite
                    val stroke = 1.8.dp.toPx()
                    val c = this.center
                    drawLine(color, Offset(c.x - span, c.y), Offset(c.x - gap, c.y), stroke, StrokeCap.Round)
                    drawLine(color, Offset(c.x + gap, c.y), Offset(c.x + span, c.y), stroke, StrokeCap.Round)
                    drawLine(color, Offset(c.x, c.y - span), Offset(c.x, c.y - gap), stroke, StrokeCap.Round)
                    drawLine(color, Offset(c.x, c.y + gap), Offset(c.x, c.y + span), stroke, StrokeCap.Round)
                }

                val stepIndex = when {
                    client.welcome == null -> 1
                    phase == RoomPhase.ROOM_PHASE_LOBBY && state != null && state.playersCount < 2 -> 2
                    phase == RoomPhase.ROOM_PHASE_LOBBY -> 3
                    phase == RoomPhase.ROOM_PHASE_CALIBRATION -> 4
                    else -> 4
                }

                if (calibrating) {
                    // Compact dark frosted floating panel during live calibration camera feed.
                    Surface(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .safeDrawingPadding()
                            .padding(14.dp)
                            .widthIn(max = 280.dp)
                            .fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                        color = AltPalette.HudSurfaceStrong,
                        border = BorderStroke(1.dp, AltPalette.HudBorder),
                    ) {
                        Column(
                            modifier = Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            TextButton(
                                onClick = goHome,
                                contentPadding = PaddingValues(horizontal = 4.dp),
                                modifier = Modifier.heightIn(min = 40.dp),
                            ) {
                                Text("Leave room", color = AltPalette.WarmOffWhite.copy(alpha = 0.85f))
                            }
                            if (client.status.isNotEmpty()) {
                                Text(client.status, style = MaterialTheme.typography.bodySmall, color = AltPalette.ChampagneGold)
                            }
                            if (state != null) {
                                Text("Calibrate", style = MaterialTheme.typography.headlineSmall, color = AltPalette.WarmOffWhite)
                                val calibrationAgeLimit = effectiveMaxFrameAge
                                val calibrationStatus = when {
                                    modelFailure != null -> modelFailure
                                    own?.calibrated == true || (groupMode && state.hasCalibrationSubject() &&
                                        own?.slot == state.calibrationSubject) -> null
                                    evaluated != ReticleResult.STALE -> null
                                    analysis == null -> "Checking the camera…"
                                    analysis.ageNanos > calibrationAgeLimit -> stringResource(
                                        R.string.calibration_frames_too_old,
                                        (analysis.ageNanos + 999_999L) / 1_000_000L,
                                        calibrationAgeLimit / 1_000_000L,
                                    )
                                    else -> "Hold your phone steady while the camera catches up."
                                }
                                if (calibrationStatus != null) {
                                    Text(calibrationStatus, style = MaterialTheme.typography.bodySmall,
                                        color = AltPalette.ChampagneGold)
                                }
                                CalibrationContent(
                                    client = client,
                                    state = state,
                                    own = own,
                                    groupMode = groupMode,
                                    current = current,
                                    center = center,
                                    generation = generation,
                                    cameraSession = cameraSession,
                                    frames = frames,
                                    evalNanos = evalNanos,
                                    maxFrameAge = effectiveMaxFrameAge,
                                    evaluated = evaluated,
                                    darkSurface = true,
                                )
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .safeDrawingPadding()
                            .padding(horizontal = 24.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (client.welcome == null) {
                            MenuScreenHeader(
                                title = if (online) "Internet play" else stringResource(R.string.play_together),
                                onBack = goHome,
                            )
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                if (lightMenu) {
                                    BackLinkButton(text = "Leave room", onClick = goHome)
                                } else {
                                    HudPill(padding = PaddingValues(horizontal = 6.dp, vertical = 2.dp)) {
                                        TextButton(onClick = goHome, modifier = Modifier.heightIn(min = 40.dp)) {
                                            Text("Leave room", color = AltPalette.WarmOffWhite)
                                        }
                                    }
                                }
                                if (phase != RoomPhase.ROOM_PHASE_RESULTS) {
                                    FlowStepBar(currentStep = stepIndex, darkSurface = !lightMenu)
                                }
                            }
                        }

                        if (client.welcome == null) {
                            if (scanning && permission != CameraPermission.Granted) {
                                Box(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                                    contentAlignment = Alignment.TopCenter) {
                                    CameraPermissionCard(permission, requestCamera, openSettings)
                                }
                            } else {
                                Box(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                                    contentAlignment = Alignment.TopCenter) {
                                    ConnectForm(client, online, statusText = client.status) {
                                        scanning = true
                                        if (permission == CameraPermission.Request || permission == CameraPermission.Retry) requestCamera()
                                    }
                                }
                            }
                        } else if (state != null) {
                            if (client.status.isNotEmpty()) {
                                StatusBanner(text = client.status, darkSurface = !lightMenu)
                            }
                            val owner = state.ownerSlot == own?.slot
                            val cardColor = if (lightMenu) AltPalette.WarmCard else AltPalette.HudSurfaceStrong
                            val cardBorder = if (lightMenu) AltPalette.WarmBorder else AltPalette.HudBorder
                            val ink = if (lightMenu) AltPalette.SoftBlack else AltPalette.WarmOffWhite
                            val inkMuted = if (lightMenu) AltPalette.SoftInkMuted else Color(0xFFC9C1B4)

                            Surface(
                                modifier = Modifier
                                    .align(Alignment.CenterHorizontally)
                                    .widthIn(max = 640.dp)
                                    .fillMaxWidth(),
                                shape = RoundedCornerShape(22.dp),
                                color = cardColor,
                                border = BorderStroke(1.dp, cardBorder),
                            ) {
                                Column(
                                    modifier = Modifier.padding(20.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    when (phase) {
                                        RoomPhase.ROOM_PHASE_LOBBY -> {
                                            val expectedRoster = if (state.rules.mode == MatchMode.MATCH_MODE_DUEL) "2" else "3–8"
                                            Text(
                                                "Lobby",
                                                style = MaterialTheme.typography.headlineMedium,
                                                color = ink,
                                                modifier = Modifier.semantics { heading() },
                                            )
                                            Text(
                                                "You are Player ${own?.slot ?: client.welcome?.slot} · ${state.playersCount}/$expectedRoster players joined.",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = inkMuted,
                                            )
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                client.invitation?.let { InviteDisplay(it, darkSurface = !lightMenu) }
                                                client.welcome?.takeIf { it.hasRoomLocator() }?.let {
                                                    Surface(
                                                        shape = RoundedCornerShape(999.dp),
                                                        color = if (lightMenu) AltPalette.WarmElevated else Color(0xFF26231E),
                                                    ) {
                                                        Text(
                                                            "Code ${it.roomLocator}",
                                                            style = MaterialTheme.typography.labelLarge,
                                                            color = ink,
                                                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                                        )
                                                    }
                                                }
                                            }
                                            client.admission?.let { request ->
                                                Surface(
                                                    shape = RoundedCornerShape(14.dp),
                                                    color = if (lightMenu) AltPalette.WarmElevated else Color(0xFF26231E),
                                                    border = BorderStroke(1.dp, AltPalette.ChampagneGold.copy(alpha = 0.45f)),
                                                ) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        Text("Join request #${request.requestId}", color = ink, style = MaterialTheme.typography.bodyMedium)
                                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                            Button(
                                                                onClick = { client.approve(true) },
                                                                colors = if (lightMenu) primaryPillColors() else ButtonDefaults.buttonColors(
                                                                    containerColor = AltPalette.ChampagneGold,
                                                                    contentColor = AltPalette.SoftBlack,
                                                                ),
                                                                shape = RoundedCornerShape(999.dp),
                                                            ) { Text("Admit") }
                                                            OutlinedButton(
                                                                onClick = { client.approve(false) },
                                                                shape = RoundedCornerShape(999.dp),
                                                            ) { Text("Deny", color = ink) }
                                                        }
                                                    }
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
                                            if (permission != CameraPermission.Granted) {
                                                CameraPermissionCard(permission, requestCamera, openSettings)
                                            } else {
                                                Text(
                                                    modelFailure ?: if (cameraWarmedUp) "Camera and local model ready." else "Starting the camera and warming up the model…",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = if (modelFailure != null) (if (lightMenu) AltPalette.MutedRedLight else AltPalette.MutedRedDark) else inkMuted,
                                                )
                                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                                    Button(
                                                        onClick = {
                                                            if (own?.ready == true) client.setReady(false)
                                                            else if (modelFailure == null &&
                                                                lastAnalysis?.let { it.generation == cameraSession?.previewGeneration } == true) {
                                                                client.setReady(true)
                                                            }
                                                        },
                                                        enabled = own?.ready == true || cameraWarmedUp,
                                                        shape = RoundedCornerShape(999.dp),
                                                        colors = if (lightMenu) primaryPillColors() else ButtonDefaults.buttonColors(
                                                            containerColor = AltPalette.ChampagneGold,
                                                            contentColor = AltPalette.SoftBlack,
                                                        ),
                                                        modifier = Modifier.heightIn(min = 48.dp),
                                                    ) {
                                                        Text(if (own?.ready == true) "Cancel ready" else "Ready")
                                                    }
                                                    val canStart = state.playersList.all { it.ready } && when (state.rules.mode) {
                                                        MatchMode.MATCH_MODE_DUEL -> state.playersCount == 2
                                                        MatchMode.MATCH_MODE_FREE_FOR_ALL -> client.qualifiedGroups.any {
                                                            it.mode == MatchMode.MATCH_MODE_FREE_FOR_ALL && it.playerCount == state.playersCount
                                                        }
                                                        MatchMode.MATCH_MODE_TEAMS -> {
                                                            val active = state.playersList.filter { !it.departed }
                                                            client.qualifiedGroups.any {
                                                                it.mode == MatchMode.MATCH_MODE_TEAMS && it.playerCount == active.size
                                                            } && active.count { it.team == 1 } == active.size / 2 &&
                                                                active.count { it.team == 2 } == active.size / 2
                                                        }
                                                        else -> false
                                                    }
                                                    if (owner) OutlinedButton(
                                                        onClick = client::start,
                                                        enabled = canStart,
                                                        shape = RoundedCornerShape(999.dp),
                                                        modifier = Modifier.heightIn(min = 48.dp),
                                                    ) { Text("Start calibration", color = ink) }
                                                }
                                            }
                                        }
                                        RoomPhase.ROOM_PHASE_RESULTS -> {
                                            Text(
                                                "Results",
                                                style = MaterialTheme.typography.headlineMedium,
                                                color = ink,
                                                modifier = Modifier.semantics { heading() },
                                            )
                                            if (state.rules.mode == MatchMode.MATCH_MODE_TEAMS && state.teamScoresCount > 0) {
                                                Text(
                                                    state.teamScoresList.joinToString(" · ") { "Team ${it.team}: ${it.eliminations}" },
                                                    color = inkMuted,
                                                )
                                            }
                                            if (state.rules.mode == MatchMode.MATCH_MODE_TEAMS) {
                                                val winningTeams = client.endReport?.winningTeamsList.orEmpty()
                                                if (winningTeams.size == 1) {
                                                    Text("Team ${winningTeams.first()} wins", style = MaterialTheme.typography.titleLarge, color = ink)
                                                } else if (winningTeams.size > 1) {
                                                    Text("Draw", style = MaterialTheme.typography.titleLarge, color = ink)
                                                }
                                            } else {
                                                val winners = client.endReport?.winningSlotsList.orEmpty()
                                                if (winners.size == 1) {
                                                    Text("Player ${winners.first()} wins", style = MaterialTheme.typography.titleLarge, color = ink)
                                                } else if (winners.size > 1) {
                                                    Text("Draw", style = MaterialTheme.typography.titleLarge, color = ink)
                                                }
                                            }
                                            for (entry in state.playersList.sortedByDescending { it.eliminations }) {
                                                val accuracy = if (entry.acceptedShots == 0) 0 else entry.confirmedHits * 100 / entry.acceptedShots
                                                Text(
                                                    "Player ${entry.slot} · ${entry.eliminations} eliminations · ${entry.deaths} deaths · $accuracy% accuracy",
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = inkMuted,
                                                )
                                            }
                                            if (owner) Button(
                                                onClick = client::rematch,
                                                colors = primaryPillColors(),
                                                shape = RoundedCornerShape(999.dp),
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            ) { Text("Rematch") }
                                        }
                                        RoomPhase.ROOM_PHASE_ABORTED, RoomPhase.ROOM_PHASE_CLOSED -> {
                                            Text("The room ended.", style = MaterialTheme.typography.titleLarge, color = ink)
                                            Text("Return home to start or join a new match.", style = MaterialTheme.typography.bodyMedium, color = inkMuted)
                                        }
                                        else -> Text("Waiting for the room…", color = inkMuted)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalibrationContent(
    client: MatchController,
    state: dev.cameramatch.protocol.Snapshot,
    own: dev.cameramatch.protocol.PlayerState?,
    groupMode: Boolean,
    current: LocalObservation?,
    center: Point?,
    generation: Long?,
    cameraSession: CameraSession?,
    frames: ObservationRing,
    evalNanos: Long,
    maxFrameAge: Long,
    evaluated: ReticleResult,
    darkSurface: Boolean,
) {
    val ink = if (darkSurface) AltPalette.WarmOffWhite else AltPalette.SoftBlack
    val inkMuted = if (darkSurface) Color(0xFFC9C1B4) else AltPalette.SoftInkMuted

    if (!groupMode) {
        Text(
            "Point at the other player inside the crosshair to confirm calibration.",
            style = MaterialTheme.typography.bodySmall,
            color = inkMuted,
        )
        Button(
            onClick = {
                val gen = cameraSession?.previewGeneration ?: return@Button
                val capturedAt = SystemClock.elapsedRealtimeNanos()
                val frame = frames.select(capturedAt, gen, maxAgeNanos = maxFrameAge) ?: return@Button
                val point = Point(frame.previewWidth / 2.0, frame.previewHeight / 2.0)
                if (assessReticle(frame, point, capturedAt, gen, maxFrameAge) == ReticleResult.VISIBLE_PERSON) client.calibrate()
            },
            enabled = evaluated == ReticleResult.VISIBLE_PERSON && own?.calibrated != true,
            colors = ButtonDefaults.buttonColors(
                containerColor = AltPalette.ChampagneGold,
                contentColor = AltPalette.SoftBlack,
            ),
            shape = RoundedCornerShape(999.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        ) {
            Text(if (own?.calibrated == true) "Calibrated" else "Confirm calibration")
        }
    } else {
        val subjectSlot = if (state.hasCalibrationSubject()) state.calibrationSubject else 0
        Text("Stage ${state.calibrationStage}: Player $subjectSlot", style = MaterialTheme.typography.titleMedium, color = ink)
        if (subjectSlot == own?.slot) {
            Text("Step into the clear area while other players scan your outfit.", style = MaterialTheme.typography.bodySmall, color = inkMuted)
        } else {
            val gallery = client.groupCalibration
            val stageSamples = remember(state.rosterRevision, state.calibrationStage, subjectSlot) {
                mutableStateMapOf<TorsoView, Int>()
            }
            val canSample = current != null && center != null && generation != null &&
                assessReticle(current, center, evalNanos, checkNotNull(generation), maxFrameAge) == ReticleResult.VISIBLE_PERSON
            Text(
                "Tap Front, Side, and Back twice each (train + check).",
                style = MaterialTheme.typography.bodySmall,
                color = inkMuted,
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (view in TorsoView.entries) {
                    val count = stageSamples[view] ?: 0
                    OutlinedButton(
                        enabled = canSample,
                        shape = RoundedCornerShape(999.dp),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                        onClick = {
                            val gen = cameraSession?.previewGeneration ?: return@OutlinedButton
                            val capturedAt = SystemClock.elapsedRealtimeNanos()
                            val latest = frames.select(capturedAt, gen, maxAgeNanos = maxFrameAge) ?: return@OutlinedButton
                            val pt = Point(latest.previewWidth / 2.0, latest.previewHeight / 2.0)
                            val kind = if (count % 2 == 0) EnrollmentSample.TRAIN else EnrollmentSample.HELD_OUT
                            if (client.enrollGroupSample(latest, pt, capturedAt, gen, view, kind, maxFrameAge) != null) {
                                stageSamples[view] = count + 1
                            }
                        },
                    ) {
                        Text(
                            "${view.name.lowercase().replaceFirstChar { it.uppercase() }} ($count/2)",
                            color = ink,
                        )
                    }
                }
            }
            if (gallery != null && gallery.conflictingSlots.isNotEmpty()) {
                Text(
                    "Similar outfits detected for slots: ${gallery.conflictingSlots.sorted().joinToString()}",
                    color = AltPalette.MutedRedDark,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Button(
                onClick = client::reportGroupCalibration,
                enabled = own?.calibrated != true && gallery != null &&
                    (subjectSlot !in gallery.missingSlots || gallery.conflictingSlots.isNotEmpty()),
                colors = ButtonDefaults.buttonColors(
                    containerColor = AltPalette.ChampagneGold,
                    contentColor = AltPalette.SoftBlack,
                ),
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            ) {
                Text(
                    when {
                        own?.calibrated == true -> "Calibrated"
                        gallery?.conflictingSlots?.isNotEmpty() == true -> "Report conflict"
                        else -> "Confirm stage"
                    }
                )
            }
        }
    }
}

@Composable
private fun FlowStepBar(currentStep: Int, darkSurface: Boolean) {
    val steps = listOf("Connect", "Invite", "Ready", "Calibrate")
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        steps.forEachIndexed { index, label ->
            val step = index + 1
            val active = step == currentStep
            val completed = step < currentStep
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                active || completed -> AltPalette.ChampagneGold
                                darkSurface -> AltPalette.WarmOffWhite.copy(alpha = 0.25f)
                                else -> AltPalette.WarmBorder
                            }
                        )
                )
                Text(
                    "$step $label",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = when {
                        active && darkSurface -> AltPalette.WarmOffWhite
                        active -> AltPalette.SoftBlack
                        darkSurface -> AltPalette.WarmOffWhite.copy(alpha = 0.5f)
                        else -> AltPalette.SoftInkMuted.copy(alpha = 0.65f)
                    },
                )
            }
        }
    }
}

@Composable
private fun StatusBanner(text: String, darkSurface: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp),
        shape = RoundedCornerShape(14.dp),
        color = if (darkSurface) AltPalette.HudSurfaceStrong else AltPalette.WarmCard,
        border = BorderStroke(1.dp, if (darkSurface) AltPalette.HudBorder else AltPalette.ChampagneGold.copy(alpha = 0.55f)),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = if (darkSurface) AltPalette.WarmOffWhite else AltPalette.SoftBlack,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun RoomSurface(lightMenu: Boolean, content: @Composable () -> Unit) {
    if (lightMenu) {
        AltRealityMenuTheme {
            Surface(Modifier.fillMaxSize(), color = AltPalette.WarmOffWhite, content = content)
        }
    } else {
        AltRealityHudTheme {
            Surface(Modifier.fillMaxSize(), color = AltPalette.SoftBlack, content = content)
        }
    }
}

@Composable
private fun ConnectForm(client: MatchController, online: Boolean, statusText: String = "", scan: () -> Unit) {
    var host by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("8443") }
    var code by rememberSaveable { mutableStateOf("") }
    var text by rememberSaveable { mutableStateOf("") }
    val invite = remember(text) { LanInvitation.parse(text.trim()) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (online) {
            Surface(
                modifier = Modifier.widthIn(max = 580.dp).fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = AltPalette.WarmCard,
                border = BorderStroke(1.dp, AltPalette.WarmBorder),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(host, { host = it }, label = { Text("Server hostname") }, singleLine = true, modifier = Modifier.weight(2f))
                        OutlinedTextField(port, { port = it }, label = { Text("Port") }, singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(code, { code = it }, label = { Text("Room code") }, singleLine = true, modifier = Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            enabled = !client.connecting,
                            onClick = { client.dedicated(host.trim(), port.toIntOrNull() ?: 0, null) },
                            colors = primaryPillColors(),
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.heightIn(min = 44.dp),
                        ) { Text("Create") }
                        OutlinedButton(
                            enabled = !client.connecting,
                            onClick = { client.dedicated(host.trim(), port.toIntOrNull() ?: 0, code.trim()) },
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.heightIn(min = 44.dp),
                        ) { Text("Join", color = AltPalette.SoftBlack) }
                    }
                }
            }
        } else {
            BoxWithConstraints(Modifier.widthIn(max = 740.dp).fillMaxWidth()) {
                val sideBySide = maxWidth >= 520.dp
                val hostCard: @Composable (Modifier) -> Unit = { m ->
                    Surface(
                        modifier = m,
                        shape = RoundedCornerShape(20.dp),
                        color = AltPalette.WarmCard,
                        border = BorderStroke(1.dp, AltPalette.WarmBorder),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    HostSignalIcon(color = AltPalette.ChampagneGold, size = 24.dp)
                                    Text(
                                        "Host a room",
                                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 21.sp),
                                        color = AltPalette.SoftBlack,
                                    )
                                }
                                Text(
                                    "Start a local session on shared Wi-Fi or hotspot.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AltPalette.SoftInkMuted,
                                )
                            }
                            Column(
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Button(
                                    enabled = !client.connecting,
                                    onClick = client::createLan,
                                    colors = primaryPillColors(),
                                    shape = RoundedCornerShape(999.dp),
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                                ) {
                                    Text(if (client.connecting) "Starting…" else "Host")
                                }
                                TextButton(
                                    enabled = !client.connecting,
                                    onClick = client::browse,
                                    modifier = Modifier.heightIn(min = 36.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        "Find nearby rooms",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = AltPalette.SoftInkMuted,
                                    )
                                }
                            }
                        }
                    }
                }

                val joinCard: @Composable (Modifier) -> Unit = { m ->
                    Surface(
                        modifier = m,
                        shape = RoundedCornerShape(20.dp),
                        color = AltPalette.WarmCard,
                        border = BorderStroke(1.dp, AltPalette.ChampagneGold.copy(alpha = 0.72f)),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    QrFrameIcon(color = AltPalette.ChampagneGold, size = 24.dp)
                                    Text(
                                        "Join a room",
                                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 21.sp),
                                        color = AltPalette.SoftBlack,
                                    )
                                }
                                Text(
                                    "Scan the host’s QR code or paste an invitation.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AltPalette.SoftInkMuted,
                                )
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    enabled = !client.connecting,
                                    onClick = scan,
                                    colors = primaryPillColors(),
                                    shape = RoundedCornerShape(999.dp),
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                                ) {
                                    Text("Scan QR code")
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(40.dp)
                                            .clip(RoundedCornerShape(999.dp))
                                            .background(AltPalette.WarmOffWhite)
                                            .border(1.dp, AltPalette.WarmBorder, RoundedCornerShape(999.dp))
                                            .padding(horizontal = 14.dp),
                                        contentAlignment = Alignment.CenterStart,
                                    ) {
                                        if (text.isEmpty()) {
                                            Text(
                                                "Paste invitation code",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = AltPalette.SoftInkMuted.copy(alpha = 0.7f),
                                                maxLines = 1,
                                            )
                                        }
                                        BasicTextField(
                                            value = text,
                                            onValueChange = { text = it },
                                            singleLine = true,
                                            textStyle = MaterialTheme.typography.bodySmall.copy(color = AltPalette.SoftBlack),
                                            cursorBrush = SolidColor(AltPalette.SoftBlack),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                    OutlinedButton(
                                        enabled = invite != null && !client.connecting,
                                        onClick = { invite?.let(client::joinLan) },
                                        shape = RoundedCornerShape(999.dp),
                                        border = BorderStroke(
                                            1.dp,
                                            if (invite != null) AltPalette.SoftBlack else AltPalette.WarmBorder,
                                        ),
                                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                                        modifier = Modifier.height(40.dp),
                                    ) {
                                        Text(
                                            "Join",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (invite != null) AltPalette.SoftBlack else AltPalette.SoftInkMuted,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                if (sideBySide) {
                    Row(
                        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        hostCard(Modifier.weight(1f).fillMaxHeight())
                        joinCard(Modifier.weight(1f).fillMaxHeight())
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        hostCard(Modifier.fillMaxWidth())
                        joinCard(Modifier.fillMaxWidth())
                    }
                }
            }

            if (client.discoveries.isNotEmpty()) {
                Text(
                    "Found ${client.discoveries.size} nearby room(s). Ask the host to share its QR code or invitation.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AltPalette.SoftInkMuted,
                )
            }
        }

        // Single-line footer: shows active error/status inline OR the safety reminder.
        if (statusText.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = AltPalette.WarmCard,
                border = BorderStroke(1.dp, AltPalette.MutedRedLight.copy(alpha = 0.45f)),
            ) {
                Text(
                    statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = AltPalette.MutedRedLight,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
                )
            }
        } else {
            Text(
                stringResource(R.string.safety_reminder),
                style = MaterialTheme.typography.bodySmall,
                color = AltPalette.SoftInkMuted,
            )
        }
    }
}

@Composable
private fun InviteDisplay(invite: LanInvitation, darkSurface: Boolean) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(
        onClick = { open = true },
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, AltPalette.ChampagneGold),
        modifier = Modifier.heightIn(min = 48.dp),
    ) {
        Text("Share invitation", color = if (darkSurface) AltPalette.WarmOffWhite else AltPalette.SoftBlack)
    }
    if (!open) return
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { open = false },
        containerColor = AltPalette.WarmCard,
        titleContentColor = AltPalette.SoftBlack,
        textContentColor = AltPalette.SoftInkMuted,
        shape = RoundedCornerShape(22.dp),
        title = { Text("Room invitation", style = MaterialTheme.typography.headlineSmall) },
        text = {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val qr = remember(invite) { LanQr.encode(invite).asImageBitmap() }
                Image(
                    qr,
                    contentDescription = "Room invitation QR code",
                    modifier = Modifier.size(180.dp).clip(RoundedCornerShape(12.dp)),
                )
                Text("Scan this code on the other phone, or copy the invitation string.")
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    scope.launch {
                        clipboard.setClipEntry(ClipEntry(android.content.ClipData.newPlainText("Room invitation", invite.encode())))
                    }
                    open = false
                },
                colors = primaryPillColors(),
                shape = RoundedCornerShape(999.dp),
            ) { Text("Copy invitation") }
        },
        dismissButton = {
            TextButton(onClick = { open = false }) { Text("Done", color = AltPalette.SoftInkMuted) }
        },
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
    onFrame: (LocalObservation, Boolean) -> Unit,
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
            if (status is CameraStatus.Failed && !disposed) activity.mainExecutor.execute {
                if (!disposed) statusCallback(status.reason)
            }
        }, worker) { frame ->
            val frameMode = analysisMode.get()
            val result = model.get()?.observe(frame, frameMode)
            if (result != null && frameMode == analysisMode.get()) {
                val recorded = frames.record(result, session.previewGeneration)
                activity.mainExecutor.execute {
                    val currentGeneration = session.previewGeneration
                    if (!disposed && currentGeneration != null && currentGeneration == result.transformGeneration &&
                        frameMode == analysisMode.get()
                    ) {
                        statusCallback(null)
                        frameCallback(result, recorded)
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
                val values = event.values
                if (values.size >= 3) {
                    val x = values[0]
                    val y = values[1]
                    val z = values[2]
                    if (x * x + y * y + z * z > 6.25f) {
                        frames.markRapidMotion(SystemClock.elapsedRealtimeNanos())
                    }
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
        // Minimal editorial crosshair with subtle champagne-gold corner brackets.
        Canvas(Modifier.fillMaxSize()) {
            val active = reticle == ReticleResult.VISIBLE_PERSON
            val lineColor = when {
                active && protected -> AltPalette.WarmOffWhite.copy(alpha = 0.65f)
                active -> AltPalette.ChampagneGold
                else -> AltPalette.WarmOffWhite
            }
            val bracketColor = if (active && !protected) AltPalette.ChampagneGold else AltPalette.ChampagneGold.copy(alpha = 0.48f)
            val width = 1.8.dp.toPx()
            val span = 12.dp.toPx()
            val gap = 4.5.dp.toPx()
            drawLine(lineColor, Offset(center.x - span, center.y), Offset(center.x - gap, center.y), width, StrokeCap.Round)
            drawLine(lineColor, Offset(center.x + gap, center.y), Offset(center.x + span, center.y), width, StrokeCap.Round)
            drawLine(lineColor, Offset(center.x, center.y - span), Offset(center.x, center.y - gap), width, StrokeCap.Round)
            drawLine(lineColor, Offset(center.x, center.y + gap), Offset(center.x, center.y + span), width, StrokeCap.Round)
            drawCircle(lineColor, radius = 1.6.dp.toPx(), center = center)

            // Four subtle inward corner brackets
            val boxR = 22.dp.toPx()
            val seg = 7.dp.toPx()
            val bs = 1.3.dp.toPx()
            drawLine(bracketColor, Offset(center.x - boxR, center.y - boxR), Offset(center.x - boxR + seg, center.y - boxR), bs, StrokeCap.Round)
            drawLine(bracketColor, Offset(center.x - boxR, center.y - boxR), Offset(center.x - boxR, center.y - boxR + seg), bs, StrokeCap.Round)
            drawLine(bracketColor, Offset(center.x + boxR, center.y - boxR), Offset(center.x + boxR - seg, center.y - boxR), bs, StrokeCap.Round)
            drawLine(bracketColor, Offset(center.x + boxR, center.y - boxR), Offset(center.x + boxR, center.y - boxR + seg), bs, StrokeCap.Round)
            drawLine(bracketColor, Offset(center.x - boxR, center.y + boxR), Offset(center.x - boxR + seg, center.y + boxR), bs, StrokeCap.Round)
            drawLine(bracketColor, Offset(center.x - boxR, center.y + boxR), Offset(center.x - boxR, center.y + boxR - seg), bs, StrokeCap.Round)
            drawLine(bracketColor, Offset(center.x + boxR, center.y + boxR), Offset(center.x + boxR - seg, center.y + boxR), bs, StrokeCap.Round)
            drawLine(bracketColor, Offset(center.x + boxR, center.y + boxR), Offset(center.x + boxR, center.y + boxR - seg), bs, StrokeCap.Round)

            if (confirmed) {
                val hs = 10.dp.toPx()
                val hg = 4.dp.toPx()
                drawLine(AltPalette.ChampagneGold, Offset(center.x - hs, center.y - hs), Offset(center.x - hg, center.y - hg), 2.2.dp.toPx(), StrokeCap.Round)
                drawLine(AltPalette.ChampagneGold, Offset(center.x + hg, center.y + hg), Offset(center.x + hs, center.y + hs), 2.2.dp.toPx(), StrokeCap.Round)
                drawLine(AltPalette.ChampagneGold, Offset(center.x + hs, center.y - hs), Offset(center.x + hg, center.y - hg), 2.2.dp.toPx(), StrokeCap.Round)
                drawLine(AltPalette.ChampagneGold, Offset(center.x - hg, center.y + hg), Offset(center.x - hs, center.y + hs), 2.2.dp.toPx(), StrokeCap.Round)
            }
        }

        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(14.dp)) {
            // Top-left: Health pill
            HudPill(
                modifier = Modifier.align(Alignment.TopStart),
                accentBorder = true,
                padding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HeartLineIcon(
                        color = if (health <= 30) AltPalette.MutedRedDark else AltPalette.ChampagneGold,
                        size = 18.dp,
                    )
                    Text(
                        "$health",
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
                        color = if (health <= 30) AltPalette.MutedRedDark else AltPalette.WarmOffWhite,
                    )
                }
            }

            // Top-center: Match timer pill
            HudPill(
                modifier = Modifier.align(Alignment.TopCenter),
                padding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
            ) {
                Text(
                    "%d:%02d".format(seconds / 60, seconds % 60),
                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
                    color = AltPalette.WarmOffWhite,
                )
            }

            // Top-right: Score pill + compact menu button
            Row(
                modifier = Modifier.align(Alignment.TopEnd),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (eliminations > 0) {
                    HudPill(padding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)) {
                        Text(
                            "$eliminations",
                            style = MaterialTheme.typography.labelLarge,
                            color = AltPalette.ChampagneGold,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(AltPalette.HudSurface)
                        .border(1.dp, AltPalette.HudBorderSubtle, RoundedCornerShape(14.dp))
                        .semantics {
                            role = Role.Button
                            contentDescription = "Match menu"
                            onClick { onMenu(); true }
                        }
                        .pointerInput(Unit) { detectTapGestures { onMenu() } },
                    contentAlignment = Alignment.Center,
                ) {
                    MenuLinesIcon(color = AltPalette.WarmOffWhite, size = 20.dp)
                }
            }

            // Transient status pill
            status?.let {
                HudPill(
                    modifier = Modifier.align(Alignment.Center).offset(y = 52.dp),
                    strong = true,
                    accentBorder = true,
                ) {
                    Text(it, style = MaterialTheme.typography.labelMedium, color = AltPalette.WarmOffWhite)
                }
            }

            // Bottom-left (or right if mirrored): Ammo pill with subtle progress bar
            HudPill(
                modifier = Modifier.align(if (mirrored) Alignment.BottomEnd else Alignment.BottomStart),
                padding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        if (reloading) "Reloading" else "$ammo",
                        style = MaterialTheme.typography.titleMedium.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
                        color = AltPalette.WarmOffWhite,
                    )
                    Box(
                        Modifier
                            .width(66.dp)
                            .height(3.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(AltPalette.WarmOffWhite.copy(alpha = 0.22f))
                    ) {
                        val fraction = (ammo / 25f).coerceIn(0f, 1f)
                        if (!reloading) {
                            Box(
                                Modifier
                                    .fillMaxHeight()
                                    .fillMaxWidth(fraction)
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(if (ammo == 0) AltPalette.MutedRedDark else AltPalette.WarmOffWhite)
                            )
                        }
                    }
                }
            }

            // Bottom-right (or left if mirrored): Large circular Fire button + Reload pill button
            Row(
                modifier = Modifier.align(if (mirrored) Alignment.BottomStart else Alignment.BottomEnd),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val reloadEnabled = firingAllowed && !reloading
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(AltPalette.HudSurface.copy(alpha = if (reloadEnabled) 0.78f else 0.42f))
                        .border(1.dp, if (reloadEnabled) AltPalette.HudBorderSubtle else Color.Transparent, CircleShape)
                        .semantics {
                            role = Role.Button
                            contentDescription = "Reload"
                            if (reloadEnabled) onClick { onReload(); true }
                        }
                        .pointerInput(reloadEnabled) {
                            if (reloadEnabled) detectTapGestures { onReload() }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    ReloadLineIcon(
                        color = AltPalette.WarmOffWhite.copy(alpha = if (reloadEnabled) 1f else 0.4f),
                        size = 22.dp,
                    )
                }

                Box(
                    modifier = Modifier
                        .size(82.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                !firingAllowed -> AltPalette.HudSurface.copy(alpha = 0.42f)
                                held -> AltPalette.MutedRedDark.copy(alpha = 0.68f)
                                else -> AltPalette.HudSurfaceStrong
                            }
                        )
                        .border(
                            width = 1.6.dp,
                            color = when {
                                !firingAllowed -> AltPalette.WarmOffWhite.copy(alpha = 0.16f)
                                held -> AltPalette.MutedRedDark
                                else -> AltPalette.ChampagneGold
                            },
                            shape = CircleShape,
                        )
                        .semantics {
                            role = Role.Button
                            contentDescription = "Fire"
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
                ) {
                    FireReticleIcon(
                        color = AltPalette.WarmOffWhite.copy(alpha = if (firingAllowed) 1f else 0.35f),
                        size = 36.dp,
                    )
                }
            }
        }
    }
}
