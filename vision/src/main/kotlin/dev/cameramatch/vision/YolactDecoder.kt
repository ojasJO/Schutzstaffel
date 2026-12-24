package dev.cameramatch.vision

import java.nio.ByteBuffer
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.floor

/** Tensor sizes of the pinned model, or of an input size derived by tools/resize_yolact.py. */
internal data class YolactGeometry(val width: Int, val height: Int) {
    init { require(width in 64..550 && height in 64..550) }

    private val columns = pyramid(width)
    private val rows = pyramid(height)
    val maskWidth = 2 * columns.first()
    val maskHeight = 2 * rows.first()
    val anchors = 3 * columns.indices.sumOf { columns[it] * rows[it] }

    /** Every model reports boxes as pixels divided by 550, so the pinned model's factors are one. */
    val boxScaleX = Pinned.toFloat() / width
    val boxScaleY = Pinned.toFloat() / height

    private companion object {
        const val Pinned = 550

        /** Lengths at strides 8 to 128. Every stride-2 step rounds up. */
        fun pyramid(length: Int): List<Int> = generateSequence(length) { (it + 1) / 2 }.drop(3).take(5).toList()
    }
}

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
    val PinnedGeometry = YolactGeometry(InputSide, InputSide)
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
        geometry: YolactGeometry = PinnedGeometry,
        duelOnly: Boolean = false,
        scoreBuffer: FloatArray? = null,
    ): DecodedPeople {
        val anchors = geometry.anchors
        val scoreCount = Classes * anchors
        val scores = if (scoreBuffer != null && scoreBuffer.size >= scoreCount) {
            scoreBuffer
        } else {
            FloatArray(scoreCount)
        }
        // Bulk-copy once so candidate scanning avoids per-element direct buffer reads.
        val scoreReader = scoreValues.duplicate()
        scoreReader.position(0)
        scoreReader.get(scores, 0, scoreCount)
        val candidates = ArrayList<Detection>()
        val scaleX = geometry.boxScaleX
        val scaleY = geometry.boxScaleY
        for (i in 0 until anchors) {
            val score = scores[i] // COCO class 0 is person.
            if (!score.isFinite() || score < ScoreThreshold) continue
            var dominated = false
            for (c in 1 until Classes) {
                if (scores[c * anchors + i] > score) {
                    dominated = true
                    break
                }
            }
            if (dominated) continue
            val boxBase = i * 4
            val rawLeft = boxValues[boxBase] * scaleX
            val rawTop = boxValues[boxBase + 1] * scaleY
            val rawRight = boxValues[boxBase + 2] * scaleX
            val rawBottom = boxValues[boxBase + 3] * scaleY
            if (!rawLeft.isFinite() || !rawTop.isFinite() || !rawRight.isFinite() || !rawBottom.isFinite()) continue
            val left = rawLeft.coerceIn(0f, 1f)
            val top = rawTop.coerceIn(0f, 1f)
            val right = rawRight.coerceIn(0f, 1f)
            val bottom = rawBottom.coerceIn(0f, 1f)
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
        val masks = selected.take(MaximumMasks).map {
            decodeMask(it, prototypeValues, coefficientValues, geometry)
        }
        return DecodedPeople(masks, crowded)
    }

    private fun decodeMask(
        detection: Detection,
        prototypeValues: FloatBuffer,
        coefficientValues: FloatBuffer,
        geometry: YolactGeometry,
    ): PersonMask {
        val maskWidth = geometry.maskWidth
        val maskHeight = geometry.maskHeight
        val mask = BooleanArray(maskWidth * maskHeight)
        val left = floor(detection.left * maskWidth).toInt()
        val right = ceil(detection.right * maskWidth).toInt()
        val top = floor(detection.top * maskHeight).toInt()
        val bottom = ceil(detection.bottom * maskHeight).toInt()
        // Copy whole rows because single reads from a direct buffer dominate decoding on a phone.
        val coefficients = FloatArray(Coefficients) { coefficientValues[detection.anchor * Coefficients + it] }
        val row = FloatArray((right - left) * Coefficients)
        val prototypes = prototypeValues.duplicate()
        for (y in top until bottom) {
            prototypes.position((y * maskWidth + left) * Coefficients)
            prototypes.get(row)
            for (x in left until right) {
                val offset = (x - left) * Coefficients
                var logit = 0f
                for (channel in 0 until Coefficients) logit += row[offset + channel] * coefficients[channel]
                mask[y * maskWidth + x] = logit > 0f
            }
        }
        return PersonMask.wrap(maskWidth, maskHeight, mask, detection.score)
    }
}
