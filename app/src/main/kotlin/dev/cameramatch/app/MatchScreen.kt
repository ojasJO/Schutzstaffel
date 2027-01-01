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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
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
import dev.cameramatch.core.GrenadeSpec
import dev.cameramatch.core.WeaponEffect
import dev.cameramatch.lan.LanInvitation
import dev.cameramatch.lan.LanQr
import dev.cameramatch.presentation.Sight
import dev.cameramatch.presentation.WeaponLayer
import dev.cameramatch.protocol.MatchMode
import dev.cameramatch.protocol.PlayerState
import dev.cameramatch.protocol.RoomPhase
import dev.cameramatch.protocol.TeamAssignment
import dev.cameramatch.vision.BLAST_DECISION_NANOS
import dev.cameramatch.vision.EnrollmentSample
import dev.cameramatch.vision.LocalObservation
import dev.cameramatch.vision.LookScan
import dev.cameramatch.vision.ObservationRing
import dev.cameramatch.vision.OpponentLook
import dev.cameramatch.vision.Point
import dev.cameramatch.vision.ReticleResult
import dev.cameramatch.vision.ShotMatch
import dev.cameramatch.vision.ScanHint
import dev.cameramatch.vision.TorsoView
import dev.cameramatch.vision.assessBlast
import dev.cameramatch.vision.assessGroupReticle
import dev.cameramatch.vision.assessReticle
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
    onMusic: (MusicCue?) -> Unit = {},
    onOpenMock: (() -> Unit)? = null,
) {
    val client = remember(activity) { MatchController(activity.applicationContext) }
    val settings = gameSettings(activity)
    val reduceEffects = thermalQuality(activity)
    val focused = LocalWindowInfo.current.isWindowFocused
    var foreground by remember { mutableStateOf(true) }
    var scanning by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var quickSettings by remember { mutableStateOf(false) }
    if (quickSettings) QuickGameplaySettings(activity) { quickSettings = false }
    var modelFailure by remember { mutableStateOf<String?>(null) }
    var cameraSession by remember { mutableStateOf<CameraSession?>(null) }
    var lastAnalysis by remember { mutableStateOf<MatchAnalysis?>(null) }
    val frames = remember { ObservationRing() }
    var lastFreshMs by remember { mutableLongStateOf(Long.MIN_VALUE) }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val state = client.snapshot
    val own = client.player
    val phase = state?.phase
    LaunchedEffect(phase) {
        onMusic(when (phase) {
            null, RoomPhase.ROOM_PHASE_LOBBY, RoomPhase.ROOM_PHASE_CALIBRATION -> MusicCue.LOBBY
            RoomPhase.ROOM_PHASE_COUNTDOWN -> MusicCue.LOADING
            else -> null
        })
    }
    val round = phase == RoomPhase.ROOM_PHASE_ACTIVE || phase == RoomPhase.ROOM_PHASE_COUNTDOWN
    val showCamera = foreground && permission == CameraPermission.Granted && phase in CameraPhases
    val loadout = settings.loadout
    var wantsAim by remember { mutableStateOf(false) }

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

    LaunchedEffect(state?.matchId, phase, settings.gun) {
        if (phase == RoomPhase.ROOM_PHASE_LOBBY || phase == RoomPhase.ROOM_PHASE_RESULTS) {
            client.selectWeapon(settings.gun.name)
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
    val maxFrameAge = if (groupMode) LiveFrameNanos else DelayedFrameNanos
    val evalNanos = SystemClock.elapsedRealtimeNanos()
    val generation = cameraSession?.previewGeneration
    val analysis = lastAnalysis?.takeIf { it.generation == generation }
    val cameraWarmedUp = showCamera && analysis != null && modelFailure == null
    // Compose cannot see new frames in the ring. The 40 ms clock makes Ready and the crosshair follow them.
    val current = remember(now, generation, maxFrameAge) {
        frames.select(evalNanos, generation, maxAgeNanos = maxFrameAge)
    }
    val center = current?.let { Point(it.previewWidth / 2.0, it.previewHeight / 2.0) }
    val evaluated = when {
        center == null || generation == null -> ReticleResult.STALE
        groupMode -> assessGroupReticle(current, center, evalNanos, checkNotNull(generation), maxFrameAge).result
        else -> assessReticle(
            current, center, evalNanos, checkNotNull(generation), maxFrameAge,
            shotgunSpread = round && own?.spec?.effect == WeaponEffect.SPREAD,
        )
    }

    if (scanning && permission == CameraPermission.Granted && client.welcome == null) {
        AltRealityTheme {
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

    RoomSurface {
        Box(Modifier.fillMaxSize()) {
            if (!showCamera && !round) MenuBackdrop {}
            if (showCamera) {
                MatchCamera(activity, frames, client.opponentLook.takeUnless { groupMode }, onSession = {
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
                    if (recorded && frames.select(observedAt, frame.transformGeneration, maxAgeNanos = maxFrameAge) != null) {
                        lastFreshMs = SystemClock.elapsedRealtime()
                    }
                }
            }
            if (round && own != null) {
                val authorityNow = client.authorityTime(now)
                val lastFresh = lastFreshMs != Long.MIN_VALUE && now - lastFreshMs <= 700
                val firingAllowed = !menu && !quickSettings && foreground && focused && generation != null && client.connected && phase == RoomPhase.ROOM_PHASE_ACTIVE &&
                    !state.hasPausedAtMs() && own.health > 0 && lastFresh && !menu && modelFailure == null
                val opponent = if (groupMode && current != null && generation != null) {
                    client.attributeGroupTarget(current, checkNotNull(center), evalNanos, checkNotNull(generation), maxFrameAge)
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
                    if (!groupMode) {
                        client.shootDelayed(state.playersList.singleOrNull { it.slot != own.slot && !it.departed }, evalNow, gen)
                        return@fire
                    }
                    val latest = frames.select(evalNow, gen, maxAgeNanos = maxFrameAge)
                    val candidate = if (latest != null) {
                        val point = Point(latest.previewWidth / 2.0, latest.previewHeight / 2.0)
                        client.attributeGroupTarget(latest, point, evalNow, gen, maxFrameAge)
                    } else null
                    client.shoot(candidate)
                }
                // Fuses, smoke and blindness wait while the match is paused.
                val roundNow = if (state.hasPausedAtMs()) minOf(state.pausedAtMs, authorityNow) else authorityNow
                val grenades = matchGrenades(client, frames, activity, settings, own, cameraSession, groupMode, roundNow)
                val smoke = if (state.hasSmokeUntilMs()) GrenadeSpec.smokeDensity(state.smokeUntilMs, roundNow) else 0f
                val flashed = own.hasFlashedUntilMs() && own.flashedUntilMs > roundNow
                val hitEvent = client.outgoingHit?.first ?: 0L
                val spec = own.spec
                val reloading = own.hasReloadUntilMs() && own.reloadUntilMs > authorityNow
                val canAim = showCamera && client.connected && !state.hasPausedAtMs() && own.health > 0 && !reloading && !menu && !flashed
                // Reloading or being out of the round lowers the gun. The player aims again when ready.
                LaunchedEffect(canAim) { if (!canAim) wantsAim = false }
                val aiming = wantsAim && canAim
                val aim = aimProgress(aiming, loadout.sight, cameraSession, settings.reducedMotion)
                if (showCamera && !state.hasPausedAtMs() && client.connected) {
                    WeaponLayer(
                        modifier = Modifier.fillMaxSize(),
                        loadout = loadout,
                        mirrored = settings.mirrored,
                        reducedMotion = settings.reducedMotion || reduceEffects,
                        volume = settings.volume,
                        haptics = settings.haptics,
                        strongHaptics = settings.strongHaptics,
                        shot = client.attemptedShot,
                        hit = hitEvent,
                        hitSound = settings.hitSound,
                        damage = if (client.damageEvent?.targetSlot == own.slot) client.hitEventId else 0L,
                        reloadEnd = if (reloading) now + (own.reloadUntilMs - authorityNow) else 0L,
                        reloadDurationMs = spec.reloadStepMs,
                        alive = own.health > 0,
                        aiming = aiming,
                    )
                }
                RoundHud(
                    health = own.health,
                    ammo = client.displayAmmo,
                    magazine = spec.magazine,
                    fireIntervalMs = spec.fireIntervalMs,
                    automatic = spec.automatic,
                    shotgunSpread = !groupMode && spec.effect == WeaponEffect.SPREAD,
                    eliminations = own.eliminations,
                    seconds = ((state.endsAtMs - authorityNow + 999) / 1000).coerceAtLeast(0),
                    statusAtCenter = client.disconnected || state.hasPausedAtMs() || own.health == 0 ||
                        phase == RoomPhase.ROOM_PHASE_COUNTDOWN,
                    status = when {
                        client.disconnected -> client.status
                        state.hasPausedAtMs() -> "Match paused while a player reconnects"
                        phase == RoomPhase.ROOM_PHASE_COUNTDOWN -> "Starting in ${((state.startsAtMs - authorityNow + 999) / 1000).coerceAtLeast(0)}"
                        own.health == 0 -> "Respawn in ${((own.respawnAtMs - authorityNow + 999) / 1000).coerceAtLeast(0)}"
                        modelFailure != null -> modelFailure
                        !focused -> "Tap the screen to resume firing."
                        flashed -> "Blinded"
                        grenades.incoming -> "Grenade! Get out of sight"
                        !lastFresh -> "Hold steady or move into better light"
                        smoke == 1f -> "Nobody can hit through the smoke"
                        opponent?.hasFlashedUntilMs() == true && opponent.flashedUntilMs > roundNow -> "They are blinded"
                        evaluated == ReticleResult.OTHER_PERSON -> "Someone else is in the way."
                        else -> null
                    },
                    reloading = reloading,
                    reticle = evaluated,
                    protected = protected,
                    firingAllowed = firingAllowed && !flashed && (!reloading || (spec.loadsSingleRounds && client.displayAmmo > 0)),
                    hitEvent = hitEvent,
                    hitDamage = if (hitEvent > 0) client.damageEvent?.damage ?: 0 else 0,
                    eliminated = client.outgoingHit?.second == true,
                    mirrored = settings.mirrored,
                    sight = loadout.sight,
                    aim = aim,
                    aiming = aiming,
                    canAim = canAim,
                    onAim = { wantsAim = !wantsAim },
                    hudLayout = settings.hudLayout,
                    reloadDeadlineMs = if (reloading) now + (own.reloadUntilMs - authorityNow) else 0L,
                    reloadDurationMs = spec.reloadStepMs,
                    onFire = shoot,
                    reloadEnabled = firingAllowed && !flashed && !reloading && client.displayAmmo < spec.magazine,
                    onReload = client::reload,
                    onMenu = { menu = true },
                    grenade = {
                        GrenadeButton(settings.grenade, client.grenades, firingAllowed && !flashed) {
                            client.throwGrenade(settings.grenade)
                        }
                    },
                    overlay = {
                        GrenadeLayer(
                            grenades.stage, smoke, if (flashed) flashStrength(own.flashedUntilMs, roundNow) else 0f,
                            settings.mirrored, settings.reducedMotion, centerOnly = groupMode,
                        )
                    },
                )
                if (menu) AlertDialog(
                    onDismissRequest = { menu = false },
                    containerColor = Color(0xFF1A1815),
                    titleContentColor = AltPalette.WarmOffWhite,
                    textContentColor = Color(0xFFC9C1B4),
                    shape = RoundedCornerShape(22.dp),
                    title = { Text("Match menu", style = MaterialTheme.typography.headlineSmall) },
                    text = {
                        Column {
                            Text("The match continues while this menu is open.")
                            TextButton(onClick = { menu = false; quickSettings = true }) { Text("Game settings") }
                        }
                    },
                    confirmButton = {
                        Button(
                            onClick = { menu = false },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AltPalette.ChampagneGold,
                                contentColor = AltPalette.SoftBlack,
                            ),
                            shape = RoundedCornerShape(6.dp),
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
                    phase == RoomPhase.ROOM_PHASE_LOBBY && state.playersCount < 2 -> 2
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
                            .padding(12.dp)
                            .widthIn(max = 300.dp)
                            .fillMaxWidth(),
                        shape = RoundedCornerShape(20.dp),
                        color = AltPalette.HudSurfaceStrong,
                        border = BorderStroke(1.dp, AltPalette.HudBorder),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("Calibrate", style = MaterialTheme.typography.titleLarge, color = AltPalette.WarmOffWhite)
                                TextButton(
                                    onClick = goHome,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier.heightIn(min = 34.dp),
                                ) {
                                    Text(
                                        "Leave room",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = AltPalette.WarmOffWhite.copy(alpha = 0.85f),
                                    )
                                }
                            }
                            if (client.status.isNotEmpty()) {
                                Text(client.status, style = MaterialTheme.typography.bodySmall, color = AltPalette.ChampagneGold)
                            }
                            val calibrationStatus = when {
                                modelFailure != null -> modelFailure
                                own?.calibrated == true || (groupMode && state.hasCalibrationSubject() &&
                                    own?.slot == state.calibrationSubject) -> null
                                evaluated != ReticleResult.STALE -> null
                                analysis == null -> "Checking the camera…"
                                analysis.ageNanos > maxFrameAge -> stringResource(
                                    R.string.calibration_frames_too_old,
                                    (analysis.ageNanos + 999_999L) / 1_000_000L,
                                    maxFrameAge / 1_000_000L,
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
                                maxFrameAge = maxFrameAge,
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .safeDrawingPadding()
                            .padding(horizontal = 22.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (client.welcome == null) {
                            MenuScreenHeader(
                                title = if (online) "Internet play" else stringResource(R.string.play_together),
                                centered = !online,
                                onBack = goHome,
                                trailingAction = if (BuildConfig.DEBUG && onOpenMock != null) {
                                    {
                                        OutlinedButton(
                                            onClick = onOpenMock,
                                            shape = RoundedCornerShape(6.dp),
                                            border = BorderStroke(1.dp, AltPalette.WarmBorder),
                                            colors = ButtonDefaults.outlinedButtonColors(
                                                containerColor = AltPalette.WarmCard.copy(alpha = 0.85f),
                                                contentColor = AltPalette.SoftInkMuted,
                                            ),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                            modifier = Modifier.heightIn(min = 34.dp),
                                        ) {
                                            Text("Mock flow", style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                } else null,
                            )
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                BackLinkButton(text = "Leave room", onClick = goHome)
                                if (phase != RoomPhase.ROOM_PHASE_RESULTS) {
                                    FlowStepBar(currentStep = stepIndex)
                                }
                            }
                        }

                        if (client.welcome == null) {
                            if (scanning && permission != CameraPermission.Granted) {
                                Box(Modifier.fillMaxWidth().weight(1f),
                                    contentAlignment = Alignment.Center) {
                                    CameraPermissionCard(permission, requestCamera, openSettings, compact = true)
                                }
                            } else {
                                Box(Modifier.fillMaxWidth().weight(1f),
                                    contentAlignment = Alignment.Center) {
                                    ConnectForm(client, online, statusText = client.status) {
                                        scanning = true
                                        if (permission == CameraPermission.Request || permission == CameraPermission.Retry) requestCamera()
                                    }
                                }
                            }
                        } else if (state != null) {
                            if (client.status.isNotEmpty()) {
                                StatusBanner(text = client.status)
                            }
                            val owner = state.ownerSlot == own?.slot
                            val cardColor = AltPalette.HudSurfaceStrong
                            val cardBorder = AltPalette.HudBorder
                            val ink = AltPalette.WarmOffWhite
                            val inkMuted = Color(0xFFC9C1B4)

                            Surface(
                                modifier = Modifier
                                    .align(Alignment.CenterHorizontally)
                                    .widthIn(max = 760.dp)
                                    .fillMaxWidth(),
                                shape = RoundedCornerShape(20.dp),
                                color = cardColor,
                                border = BorderStroke(1.dp, cardBorder),
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    when (phase) {
                                        RoomPhase.ROOM_PHASE_LOBBY -> {
                                            val expectedRoster = if (state.rules.mode == MatchMode.MATCH_MODE_DUEL) "2" else "3–8"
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
                                            Row(
                                                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                                verticalAlignment = Alignment.Top,
                                            ) {
                                                // Left column: room info, invite/code, admission request, mode & duration chips
                                                Column(
                                                    modifier = Modifier.weight(1.15f),
                                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                    ) {
                                                        Text(
                                                            "Lobby",
                                                            style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp),
                                                            color = ink,
                                                            modifier = Modifier.semantics { heading() },
                                                        )
                                                        Text(
                                                            "Player ${own?.slot ?: client.welcome?.slot} · ${state.playersCount}/$expectedRoster joined",
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = inkMuted,
                                                        )
                                                    }
                                                    Row(
                                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                    ) {
                                                        client.invitation?.let { InviteDisplay(it) }
                                                        client.welcome?.takeIf { it.hasRoomLocator() }?.let {
                                                            Surface(
                                                                shape = RoundedCornerShape(6.dp),
                                                                color = Color(0xFF26231E),
                                                            ) {
                                                                Text(
                                                                    "Code ${it.roomLocator}",
                                                                    style = MaterialTheme.typography.labelMedium,
                                                                    fontWeight = FontWeight.SemiBold,
                                                                    color = ink,
                                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                                                )
                                                            }
                                                        }
                                                    }
                                                    client.admission?.let { request ->
                                                        Surface(
                                                            shape = RoundedCornerShape(12.dp),
                                                            color = Color(0xFF26231E),
                                                            border = BorderStroke(1.dp, AltPalette.ChampagneGold.copy(alpha = 0.45f)),
                                                        ) {
                                                            Row(
                                                                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
                                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                                verticalAlignment = Alignment.CenterVertically,
                                                            ) {
                                                                Text("Request #${request.requestId}", color = ink, style = MaterialTheme.typography.bodySmall)
                                                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                                    Button(
                                                                        onClick = { client.approve(true) },
                                                                        colors = primaryPillColors(),
                                                                        shape = RoundedCornerShape(6.dp),
                                                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                                                                        modifier = Modifier.height(30.dp),
                                                                    ) { Text("Admit", style = MaterialTheme.typography.labelMedium) }
                                                                    OutlinedButton(
                                                                        onClick = { client.approve(false) },
                                                                        shape = RoundedCornerShape(6.dp),
                                                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
                                                                        modifier = Modifier.height(30.dp),
                                                                    ) { Text("Deny", color = ink, style = MaterialTheme.typography.labelMedium) }
                                                                }
                                                            }
                                                        }
                                                    }
                                                    if (owner) {
                                                        @OptIn(ExperimentalLayoutApi::class)
                                                        FlowRow(
                                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                            verticalArrangement = Arrangement.spacedBy(4.dp),
                                                        ) {
                                                            if (client.qualifiedGroups.isNotEmpty()) {
                                                                FilterChip(
                                                                    selected = state.rules.mode == MatchMode.MATCH_MODE_DUEL,
                                                                    onClick = {
                                                                        client.configureRoom(state.rules.toBuilder().setMode(MatchMode.MATCH_MODE_DUEL).build())
                                                                    },
                                                                    label = { Text("Duel", style = MaterialTheme.typography.labelMedium) },
                                                                    modifier = Modifier.height(30.dp),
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
                                                                        label = { Text(if (mode == MatchMode.MATCH_MODE_TEAMS) "Teams" else "FFA", style = MaterialTheme.typography.labelMedium) },
                                                                        modifier = Modifier.height(30.dp),
                                                                    )
                                                                }
                                                            }
                                                            for (minutes in listOf(3, 5, 10)) FilterChip(
                                                                selected = state.rules.durationMs == minutes * 60_000,
                                                                onClick = { client.configureDuration(minutes * 60_000) },
                                                                label = { Text("${minutes}m", style = MaterialTheme.typography.labelMedium) },
                                                                modifier = Modifier.height(30.dp),
                                                            )
                                                        }
                                                    }
                                                }

                                                // Subtle vertical divider
                                                Box(
                                                    Modifier
                                                        .width(1.dp)
                                                        .fillMaxHeight()
                                                        .background(cardBorder.copy(alpha = 0.7f))
                                                )

                                                // Right column: camera status, Ready & Start calibration controls
                                                Column(
                                                    modifier = Modifier.weight(0.85f),
                                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    if (permission != CameraPermission.Granted) {
                                                        CameraPermissionCard(permission, requestCamera, openSettings, compact = true)
                                                    } else {
                                                        Text(
                                                            modelFailure ?: if (cameraWarmedUp) "Camera and local model ready." else "Warming up camera and model…",
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = if (modelFailure != null) AltPalette.MutedRedDark else inkMuted,
                                                        )
                                                        Button(
                                                            onClick = {
                                                                if (own?.ready == true) client.setReady(false)
                                                                else if (modelFailure == null &&
                                                                    lastAnalysis?.let { it.generation == cameraSession?.previewGeneration } == true) {
                                                                    client.setReady(true)
                                                                }
                                                            },
                                                            enabled = own?.ready == true || cameraWarmedUp,
                                                            shape = RoundedCornerShape(6.dp),
                                                            colors = primaryPillColors(),
                                                            modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp),
                                                        ) {
                                                            Text(if (own?.ready == true) "Cancel ready" else "Ready")
                                                        }
                                                        if (owner) {
                                                            OutlinedButton(
                                                                onClick = client::start,
                                                                enabled = canStart,
                                                                shape = RoundedCornerShape(6.dp),
                                                                modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp),
                                                            ) { Text("Start calibration", color = if (canStart) ink else inkMuted) }
                                                            if (!canStart) {
                                                                val hint = when {
                                                                    state.rules.mode == MatchMode.MATCH_MODE_DUEL && state.playersCount < 2 ->
                                                                        "Waiting for another player to join."
                                                                    state.playersList.any { !it.ready } ->
                                                                        "Waiting for all players to mark ready."
                                                                    else -> "Check room mode and team balance."
                                                                }
                                                                Text(hint, style = MaterialTheme.typography.bodySmall, color = inkMuted)
                                                            }
                                                        } else {
                                                            Text(
                                                                "Waiting for the host to start calibration.",
                                                                style = MaterialTheme.typography.bodySmall,
                                                                color = inkMuted,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        RoomPhase.ROOM_PHASE_RESULTS -> {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Row(
                                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Text(
                                                        "Results",
                                                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp),
                                                        color = ink,
                                                        modifier = Modifier.semantics { heading() },
                                                    )
                                                    val headline = if (state.rules.mode == MatchMode.MATCH_MODE_TEAMS) {
                                                        val winningTeams = client.endReport?.winningTeamsList.orEmpty()
                                                        when {
                                                            winningTeams.size == 1 -> "Team ${winningTeams.first()} wins"
                                                            winningTeams.size > 1 -> "Draw"
                                                            else -> null
                                                        }
                                                    } else {
                                                        val winners = client.endReport?.winningSlotsList.orEmpty()
                                                        when {
                                                            winners.size == 1 -> "Player ${winners.first()} wins"
                                                            winners.size > 1 -> "Draw"
                                                            else -> null
                                                        }
                                                    }
                                                    if (headline != null) {
                                                        Text(
                                                            headline,
                                                            style = MaterialTheme.typography.titleMedium,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color = AltPalette.ChampagneGold,
                                                        )
                                                    }
                                                }
                                                if (owner) Button(
                                                    onClick = client::rematch,
                                                    enabled = client.connected,
                                                    colors = primaryPillColors(),
                                                    shape = RoundedCornerShape(6.dp),
                                                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                                                    modifier = Modifier.heightIn(min = 38.dp),
                                                ) { Text("Rematch") }
                                                else Text("Waiting for the host to start a rematch", color = inkMuted,
                                                    style = MaterialTheme.typography.bodySmall)
                                            }
                                            if (state.rules.mode == MatchMode.MATCH_MODE_TEAMS && state.teamScoresCount > 0) {
                                                Text(
                                                    state.teamScoresList.joinToString(" · ") { "Team ${it.team}: ${it.eliminations}" },
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = inkMuted,
                                                )
                                            }
                                            val sortedPlayers = state.playersList.sortedByDescending { it.eliminations }
                                            if (sortedPlayers.size > 3) {
                                                val mid = (sortedPlayers.size + 1) / 2
                                                Row(
                                                    modifier = Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                                                ) {
                                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                        for (entry in sortedPlayers.take(mid)) {
                                                            val accuracy = if (entry.acceptedShots == 0) 0 else entry.confirmedHits * 100 / entry.acceptedShots
                                                            Text(
                                                                "P${entry.slot} · ${entry.eliminations}E · ${entry.deaths}D · $accuracy%",
                                                                style = MaterialTheme.typography.bodySmall,
                                                                color = inkMuted,
                                                            )
                                                        }
                                                    }
                                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                        for (entry in sortedPlayers.drop(mid)) {
                                                            val accuracy = if (entry.acceptedShots == 0) 0 else entry.confirmedHits * 100 / entry.acceptedShots
                                                            Text(
                                                                "P${entry.slot} · ${entry.eliminations}E · ${entry.deaths}D · $accuracy%",
                                                                style = MaterialTheme.typography.bodySmall,
                                                                color = inkMuted,
                                                            )
                                                        }
                                                    }
                                                }
                                            } else {
                                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                    for (entry in sortedPlayers) {
                                                        val accuracy = if (entry.acceptedShots == 0) 0 else entry.confirmedHits * 100 / entry.acceptedShots
                                                        Text(
                                                            "Player ${entry.slot} · ${entry.eliminations} eliminations · ${entry.deaths} deaths · $accuracy% accuracy",
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            color = inkMuted,
                                                        )
                                                    }
                                                }
                                            }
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

private class MatchGrenades(val stage: GrenadeStage, val incoming: Boolean)

/** Shows every grenade of the round, and lets this phone's camera decide the ones thrown from it. */
@Composable
private fun matchGrenades(
    client: MatchController,
    frames: ObservationRing,
    activity: ComponentActivity,
    settings: GameSettings,
    own: PlayerState,
    camera: CameraSession?,
    groupMode: Boolean,
    roomNow: Long,
): MatchGrenades {
    val stage = remember { GrenadeStage() }
    val watch = remember { GrenadeWatch() }
    val sounds = rememberGrenadeSounds(activity, settings)
    val session by rememberUpdatedState(camera)
    val players = client.snapshot?.playersList.orEmpty()
    LaunchedEffect(client.thrownAt) {
        if (SystemClock.elapsedRealtime() - client.thrownAt < GrenadeSpec.FUSE_MS) stage.toss(settings.grenade, client.thrownAt)
    }
    LaunchedEffect(client.grenades > 0) { if (client.grenades > 0) stage.cancelToss() }
    LaunchedEffect(players, roomNow) {
        for (blast in watch.update(players, roomNow)) stage.explode(blast.spec, own = blast.slot == own.slot)
    }
    val explodesAt = if (own.airborne.let { it != null && it != GrenadeSpec.SMOKE }) own.grenadeExplodesAtMs else 0L
    LaunchedEffect(explodesAt) {
        if (explodesAt == 0L) return@LaunchedEffect
        // After a pause the grenade gets a new time, which starts this again.
        while (client.snapshot?.hasPausedAtMs() == true || client.authorityTime() < explodesAt) delay(8)
        val at = SystemClock.elapsedRealtimeNanos()
        val generation = session?.previewGeneration
        // The opponent's life is fixed now, so somebody who returns later is not hit by an old blast.
        val target = if (groupMode && generation != null) {
            frames.select(at, generation, maxAgeNanos = LiveFrameNanos)?.let {
                val center = Point(it.previewWidth / 2.0, it.previewHeight / 2.0)
                client.attributeGroupTarget(it, center, at, generation, LiveFrameNanos)
            }
        } else client.snapshot?.playersList?.singleOrNull { it.slot != own.slot && !it.departed }
        var frame: ShotMatch = ShotMatch.Missed
        var waited = 0L
        while (!groupMode && frame !is ShotMatch.Found && waited <= BLAST_DECISION_NANOS) {
            delay(8)
            val nanos = SystemClock.elapsedRealtimeNanos()
            waited = nanos - at
            // Aiming at this moment changes the picture, so the camera's current state counts.
            frame = session?.previewGeneration?.let { frames.matchBlast(at, it, nanos) } ?: ShotMatch.Missed
        }
        client.reportGrenade(target.takeIf { groupMode || assessBlast(frame) == ReticleResult.VISIBLE_PERSON })
    }
    val incoming = players.any {
        it.slot != own.slot && it.airborne != null && it.airborne != GrenadeSpec.SMOKE && it.grenadeExplodesAtMs > roomNow &&
            !(it.hasTeam() && own.hasTeam() && it.team == own.team)
    }
    GrenadeCues(
        stage, sounds, settings.haptics, incoming = incoming && own.health > 0,
        flashed = own.hasFlashedUntilMs() && own.flashedUntilMs > roomNow,
    )
    return MatchGrenades(stage, incoming && own.health > 0)
}

/** Shows the opponent to the phone from every side, so rounds that reach somebody else do not count. */
@Composable
private fun OpponentScan(scan: LookScan?, scanned: Boolean, done: Boolean, onStart: () -> Unit, onDone: () -> Unit) {
    val gold = ButtonDefaults.buttonColors(
        containerColor = AltPalette.ChampagneGold,
        contentColor = AltPalette.SoftBlack,
    )
    val wide = Modifier.fillMaxWidth().heightIn(min = 42.dp)
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(scanned) {
        if (started && scanned) {
            started = false
            onDone()
        }
    }
    Text(
        when {
            done -> "Scan complete. Waiting for the other player."
            scan == null && scanned -> "Same opponent, outfit, and lighting? Use the saved scan."
            else -> when (scan?.hint) {
                null, ScanHint.AIM_AT_OPPONENT ->
                    "Keep the other player in the crosshair while they turn around once. Then swap."
                ScanHint.MOVE_CLOSER -> "Move a little closer."
                ScanHint.SHOW_WHOLE_BODY -> "Step back until you see them from head to hips."
                ScanHint.ONE_PERSON_ONLY -> "Somebody else is too close to them. Wait until they stand alone."
                ScanHint.SOMEONE_ELSE -> "That looks like somebody else. Aim at the other player again."
            }
        },
        style = MaterialTheme.typography.bodySmall,
        color = Color(0xFFC9C1B4),
    )
    when {
        done -> Button({}, wide, enabled = false, shape = RoundedCornerShape(6.dp)) { Text("Ready") }
        scan != null -> LinearProgressIndicator(
            progress = { scan.progress },
            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).height(6.dp),
            color = AltPalette.ChampagneGold,
            trackColor = AltPalette.WarmOffWhite.copy(alpha = 0.18f),
            drawStopIndicator = {},
        )
        scanned -> Button(onDone, wide, colors = gold, shape = RoundedCornerShape(6.dp)) { Text("Use saved scan") }
    }
    if (!done) {
        val restart = {
            started = true
            onStart()
        }
        if (scan == null && !scanned) {
            Button(restart, wide, colors = gold, shape = RoundedCornerShape(6.dp)) { Text("Scan opponent") }
        } else {
            TextButton(restart, Modifier.fillMaxWidth().heightIn(min = 34.dp)) {
                Text("Scan again", color = AltPalette.WarmOffWhite, style = MaterialTheme.typography.labelMedium)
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
) {
    val ink = AltPalette.WarmOffWhite
    val inkMuted = Color(0xFFC9C1B4)

    if (!groupMode) {
        // Compose cannot see the scan advance. This screen reads it again on every tick of its clock.
        val look = client.opponentLook
        OpponentScan(look.scan, look.ready, own?.calibrated == true, onStart = look::startScan, onDone = client::calibrate)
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (view in TorsoView.entries) {
                    val count = stageSamples[view] ?: 0
                    OutlinedButton(
                        enabled = canSample,
                        shape = RoundedCornerShape(6.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                        modifier = Modifier.weight(1f).heightIn(min = 38.dp),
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
                            "${view.name.lowercase().replaceFirstChar { it.uppercase() }} $count/2",
                            color = ink,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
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
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp),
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
private fun FlowStepBar(currentStep: Int) {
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
                                else -> AltPalette.WarmOffWhite.copy(alpha = 0.25f)
                            }
                        )
                )
                Text(
                    "$step $label",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    color = when {
                        active -> AltPalette.WarmOffWhite
                        else -> AltPalette.WarmOffWhite.copy(alpha = 0.6f)
                    },
                )
            }
        }
    }
}

@Composable
private fun StatusBanner(text: String) {
    Surface(
        modifier = Modifier.fillMaxWidth().widthIn(max = 760.dp),
        shape = RoundedCornerShape(14.dp),
        color = AltPalette.HudSurfaceStrong,
        border = BorderStroke(1.dp, AltPalette.HudBorder),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = AltPalette.WarmOffWhite,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun RoomSurface(content: @Composable () -> Unit) {
    AltRealityTheme {
        Surface(Modifier.fillMaxSize(), color = AltPalette.SoftBlack, content = content)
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
        verticalArrangement = Arrangement.spacedBy(8.dp),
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
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.heightIn(min = 44.dp),
                        ) { Text("Create") }
                        OutlinedButton(
                            enabled = !client.connecting,
                            onClick = { client.dedicated(host.trim(), port.toIntOrNull() ?: 0, code.trim()) },
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.heightIn(min = 44.dp),
                        ) { Text("Join", color = AltPalette.WarmOffWhite) }
                    }
                }
            }
        } else {
            BoxWithConstraints(Modifier.widthIn(max = 740.dp).fillMaxWidth()) {
                val sideBySide = maxWidth >= 520.dp
                val hostCard: @Composable (Modifier) -> Unit = { m ->
                    Surface(
                        modifier = m,
                        shape = TacticalActionShape,
                        color = AltPalette.WarmCard,
                        border = BorderStroke(1.dp, AltPalette.WarmBorder),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp).fillMaxHeight(),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    HostSignalIcon(color = AltPalette.ChampagneGold, size = 22.dp)
                                    Text(
                                        "Host a room",
                                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp, lineHeight = 22.sp),
                                        color = AltPalette.WarmOffWhite,
                                    )
                                }
                                Text(
                                    "Start a local session on shared Wi-Fi or hotspot.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AltPalette.SoftInkMuted,
                                    maxLines = 2,
                                )
                            }
                            Column(
                                modifier = Modifier.padding(top = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Button(
                                    enabled = !client.connecting,
                                    onClick = client::createLan,
                                    colors = primaryPillColors(),
                                    shape = TacticalActionShape,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp),
                                ) {
                                    Text(if (client.connecting) "Starting…" else "Host")
                                }
                                TextButton(
                                    enabled = !client.connecting,
                                    onClick = client::browse,
                                    modifier = Modifier.heightIn(min = 34.dp),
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
                        shape = TacticalActionShape,
                        color = AltPalette.WarmCard,
                        border = BorderStroke(1.dp, AltPalette.WarmBorder),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp).fillMaxHeight(),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    QrFrameIcon(color = AltPalette.ChampagneGold, size = 22.dp)
                                    Text(
                                        "Join a room",
                                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp, lineHeight = 22.sp),
                                        color = AltPalette.WarmOffWhite,
                                    )
                                }
                                Text(
                                    "Scan the host’s QR code or paste an invitation.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = AltPalette.SoftInkMuted,
                                    maxLines = 2,
                                )
                            }
                            Column(
                                modifier = Modifier.padding(top = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                OutlinedButton(
                                    enabled = !client.connecting,
                                    onClick = scan,
                                    shape = TacticalActionShape,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp),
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
                                            .height(38.dp)
                                            .clip(TacticalActionShape)
                                            .background(AltPalette.WarmElevated)
                                            .border(1.dp, AltPalette.WarmBorder, TacticalActionShape)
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
                                            textStyle = MaterialTheme.typography.bodySmall.copy(color = AltPalette.WarmOffWhite),
                                            cursorBrush = SolidColor(AltPalette.WarmOffWhite),
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                    OutlinedButton(
                                        enabled = invite != null && !client.connecting,
                                        onClick = { invite?.let(client::joinLan) },
                                        shape = TacticalActionShape,
                                        border = BorderStroke(
                                            1.dp,
                                            if (invite != null) AltPalette.WarmOffWhite else AltPalette.WarmBorder,
                                        ),
                                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 0.dp),
                                        modifier = Modifier.height(38.dp),
                                    ) {
                                        Text(
                                            "Join",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (invite != null) AltPalette.WarmOffWhite else AltPalette.SoftInkMuted,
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

        // Show active error/status inline when present.
        if (statusText.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = AltPalette.WarmCard,
                border = BorderStroke(1.dp, AltPalette.MutedRedDark.copy(alpha = 0.45f)),
            ) {
                Text(
                    statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = AltPalette.MutedRedDark,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp),
                )
            }
        }
    }
}

@Composable
private fun InviteDisplay(invite: LanInvitation) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(
        onClick = { open = true },
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, AltPalette.ChampagneGold),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
        modifier = Modifier.heightIn(min = 38.dp),
    ) {
        Text(
            "Share invitation",
            style = MaterialTheme.typography.labelMedium,
            color = AltPalette.WarmOffWhite,
        )
    }
    if (!open) return
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { open = false },
        containerColor = AltPalette.WarmCard,
        titleContentColor = AltPalette.WarmOffWhite,
        textContentColor = AltPalette.SoftInkMuted,
        shape = RoundedCornerShape(22.dp),
        title = { Text("Room invitation", style = MaterialTheme.typography.titleLarge) },
        text = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val qr = remember(invite) { LanQr.encode(invite).asImageBitmap() }
                Image(
                    qr,
                    contentDescription = "Room invitation QR code",
                    modifier = Modifier.size(136.dp).clip(RoundedCornerShape(10.dp)),
                )
                Text(
                    "Scan this code on the other phone, or copy the invitation string.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AltPalette.SoftInkMuted,
                    modifier = Modifier.weight(1f),
                )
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
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier.heightIn(min = 40.dp),
            ) { Text("Copy invitation") }
        },
        dismissButton = {
            TextButton(onClick = { open = false }, modifier = Modifier.heightIn(min = 40.dp)) {
                Text("Done", color = AltPalette.SoftInkMuted)
            }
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
    look: OpponentLook?,
    onSession: (CameraSession?) -> Unit,
    onStatus: (String?) -> Unit,
    onFrame: (LocalObservation, Boolean) -> Unit,
) {
    val preview = remember { PreviewView(activity) }
    val opponentLook by rememberUpdatedState(look)
    val frameCallback by rememberUpdatedState(onFrame)
    val statusCallback by rememberUpdatedState(onStatus)
    DisposableEffect(preview) {
        var disposed = false
        val worker = VisionRuntime.executor
        lateinit var session: CameraSession
        session = CameraSession(preview, activity, { status ->
            if (status is CameraStatus.Failed && !disposed) activity.mainExecutor.execute {
                if (!disposed) statusCallback(status.reason)
            }
        }, worker) { frame ->
            val seen = VisionRuntime.current()?.observe(frame)
            if (seen != null) {
                val result = opponentLook?.judge(seen) ?: seen
                val recorded = frames.record(result, session.previewGeneration)
                activity.mainExecutor.execute {
                    val currentGeneration = session.previewGeneration
                    if (!disposed && currentGeneration != null && currentGeneration == result.transformGeneration) {
                        statusCallback(null)
                        frameCallback(result, recorded)
                    }
                }
            }
        }
        onSession(session)
        VisionRuntime.ensureReady(activity) { result ->
            if (!disposed && result.isFailure) statusCallback("The local camera model couldn't be verified.")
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
        }
    }
    AndroidView(factory = { preview }, modifier = Modifier.fillMaxSize())
}

/** The controls of a round. Practice shows its own [trainingHeader] instead of health, time and menu. */
@Composable
internal fun RoundHud(
    health: Int,
    ammo: Int,
    magazine: Int,
    fireIntervalMs: Long,
    automatic: Boolean,
    shotgunSpread: Boolean,
    eliminations: Int,
    seconds: Long,
    status: String?,
    statusAtCenter: Boolean = false,
    reloading: Boolean,
    reticle: ReticleResult,
    protected: Boolean,
    firingAllowed: Boolean,
    hitEvent: Long,
    hitDamage: Int = 0,
    eliminated: Boolean = false,
    mirrored: Boolean,
    sight: Sight,
    aim: State<Float>,
    aiming: Boolean,
    canAim: Boolean,
    onAim: () -> Unit,
    onFire: () -> Unit,
    onReload: () -> Unit,
    onMenu: () -> Unit,
    hudLayout: HudLayout = HudLayout(),
    reloadDeadlineMs: Long = 0L,
    reloadDurationMs: Long = 2_000L,
    reloadEnabled: Boolean = firingAllowed && !reloading,
    trainingHeader: (@Composable BoxScope.() -> Unit)? = null,
    grenade: (@Composable () -> Unit)? = null,
    overlay: @Composable () -> Unit = {},
    onViewportSizeChanged: ((IntSize) -> Unit)? = null,
) {
    var held by remember { mutableStateOf(false) }
    var marker by remember { mutableStateOf<HitMarker?>(null) }
    var shownHit by remember { mutableLongStateOf(hitEvent) }
    var reloadProgress by remember { mutableFloatStateOf(0f) }
    val deadline by rememberUpdatedState(reloadDeadlineMs)
    LaunchedEffect(reloading, reloadDurationMs) {
        reloadProgress = 0f
        while (reloading) {
            reloadProgress = (1f - (deadline - SystemClock.elapsedRealtime()) / reloadDurationMs.toFloat())
                .coerceIn(0f, 1f)
            delay(40)
        }
    }
    val fire by rememberUpdatedState(onFire)
    LaunchedEffect(held, firingAllowed, fireIntervalMs, automatic) {
        if (!firingAllowed) held = false
        while (held && firingAllowed && automatic) {
            delay(fireIntervalMs)
            if (held && firingAllowed) fire()
        }
    }
    LaunchedEffect(hitEvent) {
        if (hitEvent > shownHit) {
            shownHit = hitEvent
            marker = if (eliminated) HitMarker.ELIMINATION else HitMarker.HIT
            delay(if (eliminated) 390L else 140L)
        }
        marker = null
    }
    Box(Modifier.fillMaxSize()) {
        AimPicture(sight, aim, shotgunSpread, reticle == ReticleResult.VISIBLE_PERSON, protected, marker)
        overlay()

        val viewport = Modifier.fillMaxSize().safeDrawingPadding().padding(14.dp)
        Box(if (onViewportSizeChanged == null) viewport else viewport.onSizeChanged(onViewportSizeChanged)) {
            if (trainingHeader != null) {
                trainingHeader()
            } else {
                HudPiece(hudLayout, HudPart.HEALTH, mirrored) {
                    HudPill(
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
                                style = MaterialTheme.typography.titleMedium.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum", fontFamily = TacticalHeadingFont),
                                color = if (health <= 30) AltPalette.MutedRedDark else AltPalette.WarmOffWhite,
                            )
                        }
                }
                }

                HudPiece(hudLayout, HudPart.TIMER, mirrored) {
                    HudPill(
                        padding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                    ) {
                        Text(
                            "%d:%02d".format(seconds / 60, seconds % 60),
                            style = MaterialTheme.typography.titleMedium.copy(fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum", fontFamily = TacticalHeadingFont),
                            color = AltPalette.WarmOffWhite,
                        )
                }
                }

                HudPiece(hudLayout, HudPart.MENU, mirrored) {
                    Row(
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
                                .size(hudTouchSize(48.dp))
                                .clickable(onClick = onMenu, role = Role.Button)
                                .semantics { contentDescription = "Match menu" }
                                .padding(6.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(AltPalette.HudSurface.copy(alpha = 0.55f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            MenuLinesIcon(color = AltPalette.WarmOffWhite.copy(alpha = 0.85f), size = 15.dp)
                        }
                }

                }
            }

            // Transient status pill
            if (marker == HitMarker.ELIMINATION) {
                OutlinedHudText(
                    "ELIMINATED", style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.align(Alignment.Center).offset(y = (-42).dp),
                )
            }
            if (marker != null && hitDamage > 0) {
                OutlinedHudText(
                    "$hitDamage", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.align(Alignment.Center).offset(x = 32.dp, y = (-26).dp),
                )
            }
            status?.let { message ->
                if (statusAtCenter) {
                    HudPill(
                        modifier = Modifier.align(Alignment.Center).offset(y = 52.dp),
                        strong = true,
                        accentBorder = true,
                    ) {
                        Text(message, style = MaterialTheme.typography.labelMedium, color = AltPalette.WarmOffWhite)
                    }
                } else {
                    OutlinedHudText(
                        message,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 54.dp),
                    )
                }
            }

            HudPiece(hudLayout, HudPart.AMMO, mirrored) {
                Column(
                    Modifier.clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.26f))
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "$ammo / $magazine",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold,
                            fontFeatureSettings = "tnum", fontFamily = TacticalHeadingFont),
                        color = if (ammo == 0) Color(0xFFFF716A) else AltPalette.WarmOffWhite,
                    )
                    if (reloading) {
                        Box(Modifier.width(48.dp).height(2.dp).background(Color.White.copy(alpha = 0.22f))) {
                            Box(Modifier.fillMaxHeight().fillMaxWidth(reloadProgress).background(Color.White))
                        }
                    }
                }
            }

            HudPiece(hudLayout, HudPart.AIM, mirrored) { AimButton(sight, aiming, canAim, onClick = onAim) }
            if (grenade != null) HudPiece(hudLayout, HudPart.GRENADE, mirrored, content = grenade)

            HudPiece(hudLayout, HudPart.RELOAD, mirrored) {
                Box(
                    modifier = Modifier
                        .size(hudTouchSize(54.dp))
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
                    Box(
                        Modifier.size(54.dp).background(
                            Color.Black.copy(alpha = if (reloadEnabled) 0.30f else 0.17f), CircleShape,
                        ),
                        contentAlignment = Alignment.Center,
                    ) {
                        HudMagazineIcon(
                            color = AltPalette.WarmOffWhite.copy(alpha = if (reloadEnabled) 1f else 0.4f),
                            size = 28.dp,
                        )
                    }
                }
            }
            HudPiece(hudLayout, HudPart.FIRE, mirrored) {
                Box(
                    modifier = Modifier
                        .size(82.dp)
                        .clip(androidx.compose.foundation.shape.CircleShape)
                        .background(
                            when {
                                !firingAllowed -> Color.Black.copy(alpha = 0.17f)
                                held -> AltPalette.ChampagneGold.copy(alpha = 0.32f)
                                else -> Color.Black.copy(alpha = 0.32f)
                            }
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
                    HudCartridgeIcon(
                        color = AltPalette.WarmOffWhite.copy(alpha = if (firingAllowed) 1f else 0.35f),
                        size = 46.dp,
                    )
                }
            }
        }
    }
}
