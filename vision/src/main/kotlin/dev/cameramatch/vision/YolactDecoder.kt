package dev.cameramatch.vision

import java.nio.ByteBuffer
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.floor

internal data class DecodedPeople(
    val masks: List<PersonMask>,
    val crowded: Boolean,
)

/**
 * Pure-Kotlin YOLACT-Edge decoder and input quantizer matching the pinned
 * desktop reference in tools/import_yolact.py.
 */
internal object YolactDecoder {
    const val InputSide = 550
    const val MaskSide = 138
    const val Anchors = 19_248
    const val Classes = 80
    const val Coefficients = 32
    const val MaximumMasks = 8
    const val ScoreThreshold = 0.2f
    const val NmsIouThreshold = 0.5f

    fun quantizedLookup(scale: Float, zeroPoint: Int): ByteArray {
        require(scale.isFinite() && scale > 0f && zeroPoint in -128..127)
        return ByteArray(256) { (it / scale + zeroPoint).toInt().coerceIn(-128, 127).toByte() }
    }

    /** Packs 8-bit RGB pixels into INT8 BGR order matching tools/import_yolact.py. */
    fun packRgbToQuantizedBgr(rgb: ByteArray, pixelCount: Int, quantized: ByteArray, dst: ByteBuffer) {
        require(rgb.size == pixelCount * 3)
        require(quantized.size == 256)
        require(dst.remaining() >= pixelCount * 3)
        for (i in 0 until pixelCount) {
            val base = i * 3
            dst.put(quantized[rgb[base + 2].toInt() and 0xff])
            dst.put(quantized[rgb[base + 1].toInt() and 0xff])
            dst.put(quantized[rgb[base].toInt() and 0xff])
        }
    }

    private data class Detection(
        val anchor: Int,
        val score: Float,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val area get() = (right - left) * (bottom - top)

        fun overlap(other: Detection): Float {
            val w = (minOf(right, other.right) - maxOf(left, other.left)).coerceAtLeast(0f)
            val h = (minOf(bottom, other.bottom) - maxOf(top, other.top)).coerceAtLeast(0f)
            return w * h / (area + other.area - w * h)
        }
    }

    fun decode(
        boxValues: FloatBuffer,
        scoreValues: FloatBuffer,
        prototypeValues: FloatBuffer,
        coefficientValues: FloatBuffer,
        duelOnly: Boolean = false,
    ): DecodedPeople {
        val candidates = ArrayList<Detection>()
        for (i in 0 until Anchors) {
            val score = scoreValues[i] // COCO class 0 is person.
            if (!score.isFinite() || score < ScoreThreshold) continue
            if ((1 until Classes).any { scoreValues[it * Anchors + i] > score }) continue
            val coordinates = (0..3).map { boxValues[i * 4 + it] }
            if (coordinates.any { !it.isFinite() }) continue
            val (left, top, right, bottom) = coordinates.map { it.coerceIn(0f, 1f) }
            if (right <= left || bottom <= top) continue
            candidates.add(Detection(i, score, left, top, right, bottom))
        }
        candidates.sortByDescending(Detection::score)
        val selected = ArrayList<Detection>()
        for (candidate in candidates) {
            if (selected.none { it.overlap(candidate) > NmsIouThreshold }) selected.add(candidate)
            if (duelOnly && selected.size == 2) return DecodedPeople(emptyList(), crowded = true)
            if (selected.size > MaximumMasks) break
        }
        val crowded = selected.size > MaximumMasks
        val masks = selected.take(MaximumMasks).map { decodeMask(it, prototypeValues, coefficientValues) }
        return DecodedPeople(masks, crowded)
    }

    private fun decodeMask(
        detection: Detection,
        prototypeValues: FloatBuffer,
        coefficientValues: FloatBuffer,
    ): PersonMask {
        val mask = BooleanArray(MaskSide * MaskSide)
        val coefficientOffset = detection.anchor * Coefficients
        val left = floor(detection.left * MaskSide).toInt()
        val right = ceil(detection.right * MaskSide).toInt()
        val top = floor(detection.top * MaskSide).toInt()
        val bottom = ceil(detection.bottom * MaskSide).toInt()
        for (y in top until bottom) for (x in left until right) {
            val pixel = y * MaskSide + x
            var logit = 0f
            for (channel in 0 until Coefficients) {
                logit += prototypeValues[pixel * Coefficients + channel] * coefficientValues[coefficientOffset + channel]
            }
            mask[pixel] = logit > 0f
        }
        return PersonMask(MaskSide, MaskSide, mask, detection.score)
    }
}
