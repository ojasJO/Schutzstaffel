package dev.cameramatch.app

import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.cameramatch.camera.CameraSession
import dev.cameramatch.camera.CameraStatus
import dev.cameramatch.core.WeaponEffect
import dev.cameramatch.presentation.WeaponLayer
import dev.cameramatch.vision.LocalObservation
import dev.cameramatch.vision.ObservationRing
import dev.cameramatch.vision.Point
import dev.cameramatch.vision.ReticleResult
import dev.cameramatch.vision.assessReticle
import dev.cameramatch.vision.assessShot
import kotlinx.coroutines.delay

/** Practice with the real camera. Everybody in view is a target, and rounds are judged as in a duel. */
@Composable
internal fun CameraDiagnostic(activity: ComponentActivity, onBack: () -> Unit, onRange: () -> Unit) {
    val preview = remember(activity) { PreviewView(activity) }
    var status by remember { mutableStateOf<CameraStatus>(CameraStatus.Starting) }
    var modelStatus by remember {
        mutableStateOf(if (VisionRuntime.current() != null) "" else "Preparing camera model…")
    }
    var observation by remember { mutableStateOf<LocalObservation?>(null) }
    var session by remember { mutableStateOf<CameraSession?>(null) }
    val frames = remember { ObservationRing() }
    val rounds = remember { DelayedShots<dev.cameramatch.core.WeaponSpec>() }
    var waiting by remember { mutableIntStateOf(0) }
    var shot by remember { mutableLongStateOf(0L) }
    var hitDamage by remember { mutableIntStateOf(0) }
    var hit by remember { mutableLongStateOf(0L) }
    var judged by remember { mutableIntStateOf(0) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var wantsAim by remember { mutableStateOf(false) }
    val settings = gameSettings(activity)
    var quickSettings by remember { mutableStateOf(false) }
    if (quickSettings) QuickGameplaySettings(activity, HudPreviewMode.CAMERA) { quickSettings = false }
    val chooseGun = rememberChooseTrainingGun(activity, settings)
    val gun = rememberPracticeGun(settings.gun)
    val spec = gun.spec
    val reduceEffects = thermalQuality(activity)
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtimeNanos()) }

    DisposableEffect(preview) {
        var disposed = false
        lateinit var camera: CameraSession
        camera = CameraSession(preview, activity, {
            status = it
            if (it != CameraStatus.Streaming) {
                observation = null
                frames.invalidate(SystemClock.elapsedRealtimeNanos())
            }
        }, VisionRuntime.executor) { frame ->
            val arrivedAt = frame.arrivedAtNanos
            val source = "${frame.width}x${frame.height}"
            val model = VisionRuntime.current()
            val output = model?.observe(frame)
            if (output != null) {
                frames.record(output, camera.previewGeneration)
                activity.mainExecutor.execute {
                    if (!disposed && output.transformGeneration == camera.previewGeneration) {
                        val delivered = SystemClock.elapsedRealtimeNanos()
                        now = delivered
                        observation = output
                        if (BuildConfig.DEBUG) logTiming("${model.backend} input=${model.inputSize} src=$source", output, arrivedAt, delivered)
                    }
                }
            }
        }
        session = camera
        VisionRuntime.ensureReady(activity) {
            if (!disposed) modelStatus = if (it.isSuccess) "" else "Local camera model unavailable."
        }
        onDispose {
            disposed = true
            camera.close()
        }
    }
    LaunchedEffect(preview) {
        while (true) {
            now = SystemClock.elapsedRealtimeNanos()
            delay(50)
        }
    }
    LaunchedEffect(waiting > 0) {
        while (waiting > 0) {
            val at = SystemClock.elapsedRealtimeNanos()
            rounds.next(at) { firedAt, generation -> frames.match(firedAt, generation, at) }?.let {
                val found = assessShot(it.frame, it.generation, it.shot.effect == WeaponEffect.SPREAD) == ReticleResult.VISIBLE_PERSON
                if (found) { hitDamage = it.shot.damage; hit++ }
                feedback = if (found) null else "Miss"
                judged++
            }
            waiting = rounds.size
            delay(8)
        }
    }
    LaunchedEffect(judged) {
        delay(650)
        feedback = null
    }

    val generation = session?.previewGeneration
    val live = observation?.let {
        assessReticle(it, Point(it.previewWidth / 2.0, it.previewHeight / 2.0), now, generation ?: -1, DelayedFrameNanos, shotgunSpread = spec.effect == WeaponEffect.SPREAD)
    } ?: ReticleResult.STALE
    val ready = status == CameraStatus.Streaming && modelStatus.isEmpty()
    val canAim = ready && !gun.reloading
    // Reloading lowers the gun. The player aims again when ready.
    LaunchedEffect(canAim) { if (!canAim) wantsAim = false }
    val aiming = wantsAim && canAim
    val sight = settings.loadout.sight
    val aim = aimProgress(aiming, sight, session, settings.reducedMotion)
    AltRealityTheme {
        Box(Modifier.fillMaxSize().background(AltPalette.SoftBlack)) {
            AndroidView(factory = { preview }, modifier = Modifier.fillMaxSize())
            if (ready) {
                WeaponLayer(
                    modifier = Modifier.fillMaxSize(),
                    loadout = settings.loadout,
                    mirrored = settings.mirrored,
                    reducedMotion = settings.reducedMotion || reduceEffects,
                    volume = settings.volume,
                    haptics = settings.haptics,
                    strongHaptics = settings.strongHaptics,
                    shot = shot,
                    hit = hit,
                    hitSound = settings.hitSound,
                    reloadEnd = gun.reloadEnd,
                    reloadDurationMs = spec.reloadStepMs,
                    aiming = aiming,
                )
            }
            if (BuildConfig.DEBUG) Canvas(Modifier.fillMaxSize()) {
                // Outlines show the quality of the masks. Yellow ones are too old to play with.
                val outline = if (live == ReticleResult.STALE) Color.Yellow else AltPalette.ChampagneGold
                observation?.takeIf { it.transformGeneration == generation }?.let { frame ->
                    frame.previewToMask.inverse()?.let { toPreview ->
                        for (mask in frame.masks) mask.boundaries { x, y ->
                            val p = toPreview.map(Point(x + 0.5, y + 0.5))
                            drawCircle(outline, 1.5.dp.toPx(), Offset(p.x.toFloat(), p.y.toFloat()))
                        }
                    }
                }
            }
            RoundHud(
                health = 100,
                ammo = gun.ammo,
                magazine = spec.magazine,
                fireIntervalMs = spec.fireIntervalMs,
                automatic = spec.automatic,
                shotgunSpread = spec.effect == WeaponEffect.SPREAD,
                eliminations = 0,
                seconds = 0,
                status = when (val camera = status) {
                    is CameraStatus.Failed -> camera.reason
                    CameraStatus.Starting -> "Starting camera…"
                    CameraStatus.Streaming -> modelStatus.ifBlank {
                        feedback ?: if (live == ReticleResult.STALE) "Hold steady or move into better light" else null
                    }
                },
                reloading = gun.reloading,
                reticle = live,
                protected = false,
                firingAllowed = !quickSettings && ready && gun.canFire,
                hitEvent = hit,
                hitDamage = hitDamage,
                mirrored = settings.mirrored,
                sight = sight,
                aim = aim,
                aiming = aiming,
                canAim = canAim,
                onAim = { wantsAim = !wantsAim },
                onFire = {
                    if (generation != null && gun.fire()) {
                        rounds.fire(spec, SystemClock.elapsedRealtimeNanos(), generation, spec.spacingNanos)
                        shot++
                        waiting = rounds.size
                    }
                },
                onReload = gun::reload,
                onMenu = onBack,
                hudLayout = settings.hudLayout,
                reloadDeadlineMs = gun.reloadEnd,
                reloadDurationMs = spec.reloadStepMs,
                reloadEnabled = ready && gun.canReload,
                trainingHeader = {
                    TrainingHudHeader(settings, onBack, onRange, cameraMode = true, choose = chooseGun, onSettings = { quickSettings = true }) {
                        OutlinedHudText("Camera practice", style = MaterialTheme.typography.labelMedium)
                    }
                },
            )
        }
    }
}

private fun logTiming(model: String, output: LocalObservation, arrivedAt: Long, delivered: Long) {
    val timing = output.timing ?: return
    val camera = arrivedAt - output.sceneTimeNanos
    val parts = listOf(
        "age" to delivered - output.sceneTimeNanos,
        "before_analysis" to timing.beforeAnalysisNanos,
        "camera" to camera,
        "transform" to timing.beforeAnalysisNanos - camera,
        "preprocess" to timing.preprocessNanos,
        "inference" to output.inferenceNanos,
        "decode" to timing.decodeNanos,
        "appearance" to timing.appearanceNanos,
        "delivery" to delivered - output.completedAtNanos,
    ).joinToString(" ") { (name, nanos) -> "${name}_us=${nanos / 1_000}" }
    val clock = if (timing.captureTimestampKnown) "capture" else "arrival"
    Log.d("CameraTiming", "$model native=${timing.nativePacking} clock=$clock $parts people=${output.masks.size}")
}
