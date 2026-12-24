package dev.cameramatch.app

import android.app.Activity
import android.content.Context
import androidx.core.content.edit
import dev.cameramatch.vision.YolactModel

/** Oldest camera result that a match accepts for the crosshair, readiness and calibration. */
internal const val LiveFrameNanos = 100_000_000L
internal const val DelayedFrameNanos = 500_000_000L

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

internal fun openVisionModel(activity: Activity): YolactModel {
    if (!BuildConfig.DEBUG) return YolactModel.open(activity.assets)
    val allowNativePacking = !activity.intent.getBooleanExtra("benchmark_kotlin_yuv", false)
    val size = visionCandidate(activity) ?: return YolactModel.open(activity.assets, allowNativePacking)
    val (width, height) = requireNotNull(VisionSizePattern.matchEntire(size)) { "Use WIDTHxHEIGHT" }.destructured
    val bytes = activity.filesDir.resolve("yolact-edge-$size.tflite").readBytes()
    return YolactModel.openCandidate(bytes, width.toInt(), height.toInt(), allowNativePacking)
}
