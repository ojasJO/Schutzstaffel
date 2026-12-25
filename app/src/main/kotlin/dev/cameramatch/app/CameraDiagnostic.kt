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
import dev.cameramatch.vision.LocalObservation
import dev.cameramatch.vision.Point
import dev.cameramatch.vision.ReticleResult
import dev.cameramatch.vision.YolactModel
import dev.cameramatch.vision.assessReticle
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
    var result by remember { mutableStateOf<String?>(null) }
    var practiceShot by remember { mutableLongStateOf(0L) }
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
            if (it != CameraStatus.Streaming) observation = null
        }, worker) { frame ->
            val engine = model.get()
            val output = engine?.observe(frame)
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

    fun evaluate(time: Long): ReticleResult {
        val frame = observation ?: return ReticleResult.STALE
        return assessReticle(
            frame, Point(frame.previewWidth / 2.0, frame.previewHeight / 2.0), time,
            session?.previewGeneration ?: return ReticleResult.STALE,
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
                    shot = practiceShot,
                )
            }
            Canvas(Modifier.fillMaxSize()) {
                val color = if (live == ReticleResult.VISIBLE_PERSON) AltPalette.ChampagneGold else AltPalette.WarmOffWhite
                val span = 12.dp.toPx()
                val gap = 4.dp.toPx()
                val stroke = 1.8.dp.toPx()
                drawLine(color, Offset(center.x - span, center.y), Offset(center.x - gap, center.y), stroke, StrokeCap.Round)
                drawLine(color, Offset(center.x + gap, center.y), Offset(center.x + span, center.y), stroke, StrokeCap.Round)
                drawLine(color, Offset(center.x, center.y - span), Offset(center.x, center.y - gap), stroke, StrokeCap.Round)
                drawLine(color, Offset(center.x, center.y + gap), Offset(center.x, center.y + span), stroke, StrokeCap.Round)
                drawCircle(color, radius = 1.8.dp.toPx(), center = center)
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
            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(14.dp)) {
                HudPill(
                    modifier = Modifier.align(Alignment.TopStart),
                    padding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    TextButton(onClick = onBack, modifier = Modifier.heightIn(min = 44.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BackChevronIcon(color = AltPalette.WarmOffWhite, size = 16.dp)
                            Text("Back", color = AltPalette.WarmOffWhite, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                val diagnostic = when (val cameraStatus = status) {
                    is CameraStatus.Failed -> cameraStatus.reason
                    CameraStatus.Starting -> "Starting camera…"
                    CameraStatus.Streaming -> modelStatus.ifBlank {
                        if (live == ReticleResult.STALE) "Waiting for a clear frame…" else null
                    }
                }
                diagnostic?.let {
                    HudPill(modifier = Modifier.align(Alignment.TopCenter)) {
                        Text(it, color = AltPalette.WarmOffWhite, style = MaterialTheme.typography.labelMedium)
                    }
                }
                Row(
                    modifier = Modifier.align(Alignment.BottomEnd),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    result?.let {
                        HudPill(accentBorder = true) {
                            Text(it, color = AltPalette.WarmOffWhite, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Button(
                        onClick = {
                            practiceShot++
                            result = when (evaluate(SystemClock.elapsedRealtimeNanos())) {
                                ReticleResult.VISIBLE_PERSON -> "Target in reticle"
                                ReticleResult.NO_TARGET -> "No target"
                                ReticleResult.AMBIGUOUS -> "Multiple people in view"
                                ReticleResult.STALE -> "Hold steady and retry"
                            }
                        },
                        enabled = status == CameraStatus.Streaming && modelStatus.isEmpty(),
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AltPalette.HudSurfaceStrong,
                            contentColor = AltPalette.WarmOffWhite,
                            disabledContainerColor = AltPalette.HudSurface.copy(alpha = 0.5f),
                            disabledContentColor = AltPalette.WarmOffWhite.copy(alpha = 0.4f),
                        ),
                        border = BorderStroke(1.dp, AltPalette.ChampagneGold.copy(alpha = 0.65f)),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Practice shot", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}
