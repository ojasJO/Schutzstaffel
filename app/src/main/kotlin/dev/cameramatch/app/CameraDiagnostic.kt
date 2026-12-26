package dev.cameramatch.app

import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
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
import dev.cameramatch.presentation.WeaponLayer
import dev.cameramatch.vision.LocalObservation
import dev.cameramatch.vision.ObservationRing
import dev.cameramatch.vision.Point
import dev.cameramatch.vision.ReticleResult
import dev.cameramatch.vision.YolactModel
import dev.cameramatch.vision.assessReticle
import dev.cameramatch.vision.assessShot
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.delay

@Composable
internal fun CameraDiagnostic(activity: ComponentActivity, onBack: () -> Unit) {
    val preview = remember(activity) { PreviewView(activity) }
    var status by remember { mutableStateOf<CameraStatus>(CameraStatus.Starting) }
    var modelStatus by remember { mutableStateOf("Preparing camera model…") }
    var observation by remember { mutableStateOf<LocalObservation?>(null) }
    var session by remember { mutableStateOf<CameraSession?>(null) }
    val frames = remember { ObservationRing(8) }
    val rounds = remember { DelayedShots<Unit>() }
    var waiting by remember { mutableIntStateOf(0) }
    var ammo by remember { mutableIntStateOf(Magazine) }
    var shot by remember { mutableLongStateOf(0L) }
    var hit by remember { mutableLongStateOf(0L) }
    var reloadEnd by remember { mutableLongStateOf(0L) }
    var wantsAim by remember { mutableStateOf(false) }
    val settings = gameSettings(activity)
    val reduceEffects = thermalQuality(activity)
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtimeNanos()) }

    DisposableEffect(preview) {
        val worker = Executors.newSingleThreadExecutor()
        val model = AtomicReference<YolactModel>()
        var disposed = false
        lateinit var camera: CameraSession
        camera = CameraSession(preview, activity, {
            status = it
            if (it != CameraStatus.Streaming) {
                observation = null
                frames.invalidate(SystemClock.elapsedRealtimeNanos())
            }
        }, worker) { frame ->
            val engine = model.get()
            val output = engine?.observe(frame)
            if (output != null) frames.record(output, camera.previewGeneration)
            if (output != null) activity.mainExecutor.execute {
                if (!disposed && output.transformGeneration == camera.previewGeneration) {
                    observation = output
                    if (BuildConfig.DEBUG) output.timing?.let { timing ->
                        val delivered = SystemClock.elapsedRealtimeNanos()
                        android.util.Log.d(
                            "CameraTiming",
                            "${engine.backend} input=${engine.inputSize} native=${timing.nativePacking} clock=${if (timing.captureTimestampKnown) "capture" else "arrival"}" +
                                " age_us=${(delivered - output.sceneTimeNanos) / 1_000}" +
                                " before_analysis_us=${timing.beforeAnalysisNanos / 1_000}" +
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
        session = camera
        worker.execute {
            val initialized = runCatching { openVisionModel(activity) }
            model.set(initialized.getOrNull())
            activity.mainExecutor.execute {
                if (!disposed) modelStatus = if (initialized.isSuccess) "" else "Local camera model unavailable."
            }
        }
        onDispose {
            disposed = true
            camera.close()
            worker.execute { model.getAndSet(null)?.close() }
            worker.shutdown()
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
                if (assessShot(it.frame, it.generation) == ReticleResult.VISIBLE_PERSON) hit++
            }
            waiting = rounds.size
            delay(8)
        }
    }
    LaunchedEffect(reloadEnd) {
        if (reloadEnd > 0) {
            delay(reloadEnd - SystemClock.elapsedRealtime())
            ammo = Magazine
            reloadEnd = 0
        }
    }

    val generation = session?.previewGeneration
    val live = observation?.let {
        assessReticle(it, Point(it.previewWidth / 2.0, it.previewHeight / 2.0), now, generation ?: -1, DelayedFrameNanos)
    } ?: ReticleResult.STALE
    val ready = status == CameraStatus.Streaming && modelStatus.isEmpty()
    val reloading = reloadEnd > 0
    val aiming = wantsAim && ready && !reloading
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
                    shot = shot,
                    hit = hit,
                    reloadEnd = reloadEnd,
                    aiming = aiming,
                )
            }
            if (BuildConfig.DEBUG) Canvas(Modifier.fillMaxSize()) {
                // Outlines show the quality of the masks.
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
                health = null,
                ammo = ammo,
                eliminations = 0,
                seconds = null,
                status = when (val camera = status) {
                    is CameraStatus.Failed -> camera.reason
                    CameraStatus.Starting -> "Starting camera…"
                    CameraStatus.Streaming -> modelStatus.ifBlank {
                        if (ammo == 0 && !reloading) "Reload to keep shooting" else null
                    }
                },
                reloading = reloading,
                reticle = live,
                protected = false,
                firingAllowed = ready && !reloading,
                hitEvent = hit,
                mirrored = settings.mirrored,
                sight = sight,
                aim = aim,
                aiming = aiming,
                canAim = ready && !reloading,
                onAim = { wantsAim = !wantsAim },
                onFire = {
                    if (ammo > 0 && generation != null && rounds.fire(Unit, SystemClock.elapsedRealtimeNanos(), generation)) {
                        ammo--
                        shot++
                        waiting = rounds.size
                    }
                },
                onReload = {
                    if (ammo < Magazine) {
                        wantsAim = false
                        reloadEnd = SystemClock.elapsedRealtime() + 2_000
                    }
                },
                onMenu = null,
            )
            HudPill(
                modifier = Modifier.safeDrawingPadding().padding(14.dp),
                padding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
            ) { BackLinkButton(onClick = onBack) }
        }
    }
}

private const val Magazine = 25
