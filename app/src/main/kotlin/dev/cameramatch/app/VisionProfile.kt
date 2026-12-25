package dev.cameramatch.app

import android.app.Activity
import android.content.Context
import androidx.core.content.edit
import dev.cameramatch.vision.FrameObserver
import dev.cameramatch.vision.YolactModel
import dev.cameramatch.vision.YoloBackend
import dev.cameramatch.vision.YoloNcnnModel
import dev.cameramatch.vision.YoloSegModel

/** Oldest camera result that a match accepts for the crosshair, readiness and calibration. */
internal const val LiveFrameNanos = 100_000_000L
internal const val DelayedFrameNanos = 500_000_000L
internal const val YoloCandidateFileName = "yolo26n-seg-320_float32.tflite"

/**
 * Input size under evaluation, or null for the pinned model. Release builds always use the pinned model.
 *
 * tools/phone_benchmark.py installs the model file. The vision_candidate extra selects a size such as 486x230 and
 * stays selected until the extra names "pinned". A selected size also turns on delayed hits, because slower phones
 * finish a frame after the round that needs it.
 */
private val VisionSizePattern = Regex("(\\d{2,3})x(\\d{2,3})")

internal fun visionCandidate(activity: Activity): String? {
    if (!BuildConfig.DEBUG) return null
    val saved = activity.getSharedPreferences("vision_candidate", Context.MODE_PRIVATE)
    activity.intent.getStringExtra("vision_candidate")
        ?.takeIf { it == "pinned" || VisionSizePattern.matches(it) }
        ?.let { saved.edit { putString("size", it) } }
    return saved.getString("size", null)?.takeIf { it != "pinned" && VisionSizePattern.matches(it) }
}

/**
 * Opens the primary on-device vision model shared by both Practice and live matches.
 * Uses checksum-verified NCNN FP16 CPU (YOLO26n-seg 320, ~16 ms p50 on CPH2491) when built in,
 * falling back cleanly to checksum-verified YOLACT-Edge LiteRT when NCNN is unavailable.
 */
internal fun openPrimaryVisionModel(
    context: Context,
    allowNativePacking: Boolean = true,
    candidateSize: String? = null,
): FrameObserver {
    if (candidateSize == null && YoloNcnnModel.isAvailable) {
        return YoloNcnnModel.open(context.assets, threads = 4, allowNativePacking = allowNativePacking)
    }
    return openVisionModel(context, allowNativePacking, candidateSize)
}

internal fun openVisionModel(activity: Activity): YolactModel {
    if (!BuildConfig.DEBUG) return YolactModel.open(activity.assets)
    val allowNativePacking = !activity.intent.getBooleanExtra("benchmark_kotlin_yuv", false)
    val size = visionCandidate(activity)
    return openVisionModel(activity.applicationContext, allowNativePacking, size)
}

internal fun openVisionModel(
    context: Context,
    allowNativePacking: Boolean = true,
    candidateSize: String? = null,
): YolactModel {
    if (!BuildConfig.DEBUG) return YolactModel.open(context.assets)
    val size = candidateSize ?: return YolactModel.open(context.assets, allowNativePacking)
    val (width, height) = requireNotNull(VisionSizePattern.matchEntire(size)) { "Use WIDTHxHEIGHT" }.destructured
    val bytes = context.filesDir.resolve("yolact-edge-$size.tflite").readBytes()
    return YolactModel.openCandidate(bytes, width.toInt(), height.toInt(), allowNativePacking)
}

internal fun hasYoloCandidate(context: Context): Boolean =
    BuildConfig.DEBUG && (YoloNcnnModel.isAvailable || context.filesDir.resolve(YoloCandidateFileName).let { it.exists() && it.isFile })

internal fun openYoloCandidate(context: Context, allowNativePacking: Boolean = true): YoloSegModel {
    check(BuildConfig.DEBUG) { "YOLO candidate is debug-only" }
    val file = context.filesDir.resolve(YoloCandidateFileName)
    return YoloSegModel.openFile(
        file = file,
        requestedBackend = YoloBackend.CPU,
        threads = 2,
        allowNativePacking = allowNativePacking,
    )
}
