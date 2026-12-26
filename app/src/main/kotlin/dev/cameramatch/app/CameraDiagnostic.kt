package dev.cameramatch.app

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.camera.view.PreviewView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.cameramatch.camera.CameraSession
import dev.cameramatch.camera.CameraStatus
import dev.cameramatch.presentation.WeaponLayer
import dev.cameramatch.vision.FrameObserver
import dev.cameramatch.vision.LocalObservation
import dev.cameramatch.vision.Point
import dev.cameramatch.vision.ReticleResult
import dev.cameramatch.vision.YolactModel
import dev.cameramatch.vision.YoloNcnnModel
import dev.cameramatch.vision.YoloSegModel
import dev.cameramatch.vision.assessReticle
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay

/** Practice-only stale-warning window; live matches still enforce [LiveFrameNanos]. */
private const val PracticeFrameNanos = DelayedFrameNanos

@Composable
internal fun CameraDiagnostic(activity: ComponentActivity, onBack: () -> Unit, onRange: () -> Unit) {
    val preview = remember(activity) { PreviewView(activity) }
    var status by remember { mutableStateOf<CameraStatus>(CameraStatus.Starting) }
    var modelStatus by remember { mutableStateOf("Preparing camera model…") }
    var observation by remember { mutableStateOf<LocalObservation?>(null) }
    var session by remember { mutableStateOf<CameraSession?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var practiceShot by remember { mutableLongStateOf(0L) }
    val settings = gameSettings(activity)
    val chooseGun = rememberChooseTrainingGun(activity, settings)
    val weaponSpec = dev.cameramatch.core.WeaponSpec.entries.firstOrNull {
        it.name == settings.gun.name
    } ?: dev.cameramatch.core.WeaponSpec.RIFLE
    var ammo by remember(settings.gun) { androidx.compose.runtime.mutableIntStateOf(weaponSpec.magazine) }
    var nextFireAtMs by remember(settings.gun) { mutableLongStateOf(0L) }
    var reloadEndMs by remember(settings.gun) { mutableLongStateOf(0L) }
    LaunchedEffect(nextFireAtMs) {
        if (nextFireAtMs > 0L) {
            val wait = nextFireAtMs - SystemClock.elapsedRealtime()
            if (wait > 0L) delay(wait)
            nextFireAtMs = 0L
        }
    }
    LaunchedEffect(reloadEndMs, weaponSpec.reloadMs) {
        if (reloadEndMs > 0L) {
            val wait = reloadEndMs - SystemClock.elapsedRealtime()
            if (wait > 0L) delay(wait)
            ammo = weaponSpec.magazine
            reloadEndMs = 0L
        }
    }
    val reloading = reloadEndMs > 0L
    val reduceEffects = thermalQuality(activity)
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtimeNanos()) }
    val observer = remember { AtomicReference<FrameObserver?>(null) }
    val disposedFlag = remember { AtomicBoolean(false) }

    DisposableEffect(preview) {
        val worker = VisionRuntime.executor
        disposedFlag.set(false)
        observer.set(VisionRuntime.current())
        lateinit var camera: CameraSession
        camera = CameraSession(preview, activity, {
            status = it
            if (it != CameraStatus.Streaming) observation = null
        }, worker) { frame ->
            val engine = observer.get()
            val frameWidth = frame.width
            val frameHeight = frame.height
            val arrivedAt = frame.arrivedAtNanos
            val output = engine?.observe(frame)
            if (output != null) {
                val modelLabel = when (engine) {
                    is YoloNcnnModel -> "YOLO320/${engine.backend}"
                    is YoloSegModel -> "YOLO320/${engine.backend}"
                    is YolactModel -> "YOLACT/${engine.backend}"
                    else -> "UNKNOWN"
                }
                val inputSize = when (engine) {
                    is YoloNcnnModel -> engine.inputSize
                    is YoloSegModel -> engine.inputSize
                    is YolactModel -> engine.inputSize
                    else -> "?"
                }
                activity.mainExecutor.execute {
                    if (!disposedFlag.get() && output.transformGeneration == camera.previewGeneration) {
                        val delivered = SystemClock.elapsedRealtimeNanos()
                        now = delivered
                        observation = output
                        if (BuildConfig.DEBUG) output.timing?.let { timing ->
                            val cameraNanos = arrivedAt - output.sceneTimeNanos
                            val transformNanos = timing.beforeAnalysisNanos - cameraNanos
                            android.util.Log.d(
                                "CameraTiming",
                                "model=$modelLabel input=$inputSize src=${frameWidth}x${frameHeight} native=${timing.nativePacking} clock=${if (timing.captureTimestampKnown) "capture" else "arrival"}" +
                                    " age_us=${(delivered - output.sceneTimeNanos) / 1_000}" +
                                    " before_analysis_us=${timing.beforeAnalysisNanos / 1_000}" +
                                    " camera_us=${cameraNanos / 1_000}" +
                                    " transform_us=${transformNanos / 1_000}" +
                                    " preprocess_us=${timing.preprocessNanos / 1_000}" +
                                    " inference_us=${output.inferenceNanos / 1_000}" +
                                    " decode_us=${timing.decodeNanos / 1_000}" +
                                    " appearance_us=${timing.appearanceNanos / 1_000}" +
                                    " delivery_us=${(delivered - output.completedAtNanos) / 1_000}" +
                                    " people=${output.masks.size}",
                            )
                        }
                    }
                }
            }
        }
        session = camera
        if (observer.get() != null) {
            modelStatus = ""
        } else {
            VisionRuntime.ensureReady(activity) { initialized ->
                if (disposedFlag.get()) return@ensureReady
                observer.set(initialized.getOrNull())
                modelStatus = if (initialized.isSuccess) "" else "Local camera model unavailable."
            }
        }
        onDispose {
            disposedFlag.set(true)
            observer.set(null)
            camera.close()
            if (BuildConfig.DEBUG) VisionRuntime.closeYoloDebug()
        }
    }
    LaunchedEffect(preview) {
        while (true) {
            now = SystemClock.elapsedRealtimeNanos()
            delay(50)
        }
    }

    fun evaluate(time: Long): ReticleResult {
        val frame = observation ?: return ReticleResult.STALE
        return assessReticle(
            frame, Point(frame.previewWidth / 2.0, frame.previewHeight / 2.0), time,
            session?.previewGeneration ?: return ReticleResult.STALE,
            maxAgeNanos = PracticeFrameNanos,
        )
    }
    val live = evaluate(now)
    AltRealityHudTheme {
        Box(Modifier.fillMaxSize().background(AltPalette.SoftBlack)) {
            AndroidView(factory = { preview }, modifier = Modifier.fillMaxSize())
            if (status == CameraStatus.Streaming && modelStatus.isEmpty()) {
                WeaponLayer(
                    modifier = Modifier.fillMaxSize(),
                    gun = settings.gun,
                    mirrored = settings.mirrored,
                    reducedMotion = settings.reducedMotion || reduceEffects,
                    volume = settings.volume,
                    haptics = settings.haptics,
                    strongHaptics = settings.strongHaptics,
                    shot = practiceShot,
                    reloadEnd = reloadEndMs,
                    reloadDurationMs = weaponSpec.reloadMs,
                )
            }
            Canvas(Modifier.fillMaxSize()) {
                if (BuildConfig.DEBUG) {
                    // Yellow outlines are too old to play with. They stay visible so that mask quality can be checked.
                    val outline = if (live == ReticleResult.STALE) Color.Yellow else AltPalette.ChampagneGold
                    observation?.takeIf { it.transformGeneration == session?.previewGeneration }?.let { frame ->
                        frame.previewToMask.inverse()?.let { toPreview ->
                            for (mask in frame.masks) mask.boundaries { x, y ->
                                val p = toPreview.map(Point(x + 0.5, y + 0.5))
                                drawCircle(outline, 1.5.dp.toPx(), Offset(p.x.toFloat(), p.y.toFloat()))
                            }
                        }
                    }
                }
            }
            val diagnostic = when (val cameraStatus = status) {
                is CameraStatus.Failed -> cameraStatus.reason
                CameraStatus.Starting -> "Starting camera..."
                CameraStatus.Streaming -> modelStatus.ifBlank {
                    if (live == ReticleResult.STALE) "Waiting for a clear frame..." else null
                }
            }
            val enabled = status == CameraStatus.Streaming && modelStatus.isEmpty()
            var confirmedHit by remember { mutableLongStateOf(0L) }
            RoundHud(
                health = 100,
                ammo = ammo,
                magazine = weaponSpec.magazine,
                fireIntervalMs = weaponSpec.fireIntervalMs,
                shotgunSpread = weaponSpec.effect == dev.cameramatch.core.WeaponEffect.SPREAD,
                eliminations = 0,
                seconds = 0,
                status = diagnostic ?: result,
                reloading = reloading,
                reticle = live,
                protected = false,
                firingAllowed = enabled && !reloading && ammo > 0,
                hitEvent = confirmedHit,
                mirrored = settings.mirrored,
                reloadDeadlineMs = reloadEndMs,
                reloadDurationMs = weaponSpec.reloadMs,
                hudLayout = settings.hudLayout,
                reloadEnabled = enabled && !reloading && ammo < weaponSpec.magazine,
                onFire = fire@{
                    val at = SystemClock.elapsedRealtime()
                    if (!enabled || reloadEndMs > 0L || at < nextFireAtMs || ammo <= 0) return@fire
                    practiceShot++
                    ammo--
                    nextFireAtMs = at + weaponSpec.fireIntervalMs
                    if (ammo == 0) reloadEndMs = at + weaponSpec.reloadMs
                    result = when (evaluate(SystemClock.elapsedRealtimeNanos())) {
                        ReticleResult.VISIBLE_PERSON -> {
                            confirmedHit++
                            "Target in reticle (-${weaponSpec.damage})"
                        }
                        ReticleResult.NO_TARGET -> "No target"
                        ReticleResult.AMBIGUOUS -> "Multiple people in view"
                        ReticleResult.STALE -> "Hold steady and retry"
                    }
                },
                onReload = {
                    if (reloadEndMs == 0L && ammo < weaponSpec.magazine) {
                        reloadEndMs = SystemClock.elapsedRealtime() + weaponSpec.reloadMs
                    }
                },
                onMenu = onBack,
                trainingHeader = {
                    TrainingHudHeader(settings, onBack, onRange, cameraMode = true, choose = chooseGun) {
                        HudPill(padding = PaddingValues(horizontal = 12.dp, vertical = 7.dp)) {
                            Text("CAMERA PRACTICE", color = AltPalette.WarmOffWhite,
                                style = MaterialTheme.typography.labelLarge)
                        }
                    }
                },
            )
        }
    }
}
