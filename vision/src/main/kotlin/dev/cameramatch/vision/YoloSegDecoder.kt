package dev.cameramatch.vision

import kotlin.math.ceil
import kotlin.math.floor

/**
 * Pure-Kotlin decoder for Ultralytics YOLO26n-seg LiteRT exports (`end2end=False`).
 *
 * Expected tensors:
 * - predictions: `[1, 116, anchors]` flattened row-major (`4` xywh box + `80` COCO classes + `32` mask coeffs)
 * - prototypes:  `[1, maskHeight, maskWidth, 32]` NHWC flattened row-major
 *
 * Coordinates may be normalized `[0, 1]` (standard Ultralytics TFLite export) or pixel-space `[0, inputSide]`.
 */
internal object YoloSegDecoder {
    const val BoxChannels = 4
    const val Classes = 80
    const val Coefficients = 32
    const val PredictionChannels = BoxChannels + Classes + Coefficients // 116
    const val MaximumMasks = 8
    const val DefaultScoreThreshold = 0.25f
    const val DefaultNmsIouThreshold = 0.5f

    private data class Detection(
        val anchor: Int,
        val score: Float,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    ) {
        val area: Float get() = (right - left) * (bottom - top)

        fun overlap(other: Detection): Float {
            val w = (minOf(right, other.right) - maxOf(left, other.left)).coerceAtLeast(0f)
            val h = (minOf(bottom, other.bottom) - maxOf(top, other.top)).coerceAtLeast(0f)
            val inter = w * h
            val union = area + other.area - inter
            return if (union > 0f) inter / union else 0f
        }
    }

    fun decode(
        predictions: FloatArray,
        anchors: Int,
        prototypes: FloatArray,
        maskWidth: Int,
        maskHeight: Int,
        protoNchw: Boolean = false,
        inputWidth: Int = 320,
        inputHeight: Int = 320,
        scoreThreshold: Float = DefaultScoreThreshold,
        nmsIouThreshold: Float = DefaultNmsIouThreshold,
    ): DecodedPeople {
        require(anchors > 0) { "Anchor count must be positive" }
        require(maskWidth > 0 && maskHeight > 0) { "Mask dimensions must be positive" }
        require(predictions.size >= PredictionChannels * anchors) {
            "Expected at least ${PredictionChannels * anchors} prediction floats, got ${predictions.size}"
        }
        require(prototypes.size >= maskWidth * maskHeight * Coefficients) {
            "Expected at least ${maskWidth * maskHeight * Coefficients} prototype floats, got ${prototypes.size}"
        }

        val candidates = ArrayList<Detection>(16)
        val personRow = BoxChannels * anchors
        for (a in 0 until anchors) {
            val personScore = predictions[personRow + a]
            if (!personScore.isFinite() || personScore < scoreThreshold) continue

            // Reject anchors where a competing COCO class outscores person.
            var personWins = true
            for (c in 1 until Classes) {
                val other = predictions[(BoxChannels + c) * anchors + a]
                if (other > personScore) {
                    personWins = false
                    break
                }
            }
            if (!personWins) continue

            val cx = predictions[a]
            val cy = predictions[anchors + a]
            val w = predictions[2 * anchors + a]
            val h = predictions[3 * anchors + a]
            if (!cx.isFinite() || !cy.isFinite() || !w.isFinite() || !h.isFinite() || w <= 0f || h <= 0f) continue

            // Ultralytics TFLite exports usually emit normalized [0, 1] boxes; raw pixel exports exceed 2.0.
            val scaleX = if (cx > 2f || w > 2f) 1f / inputWidth else 1f
            val scaleY = if (cy > 2f || h > 2f) 1f / inputHeight else 1f
            val left = ((cx - w * 0.5f) * scaleX).coerceIn(0f, 1f)
            val top = ((cy - h * 0.5f) * scaleY).coerceIn(0f, 1f)
            val right = ((cx + w * 0.5f) * scaleX).coerceIn(0f, 1f)
            val bottom = ((cy + h * 0.5f) * scaleY).coerceIn(0f, 1f)
            if (right <= left || bottom <= top) continue

            candidates.add(Detection(a, personScore, left, top, right, bottom))
        }

        if (candidates.isEmpty()) return DecodedPeople(emptyList(), crowded = false)
        candidates.sortByDescending { it.score }

        val kept = ArrayList<Detection>(minOf(candidates.size, MaximumMasks + 1))
        var crowded = false
        for (candidate in candidates) {
            if (kept.any { it.overlap(candidate) > nmsIouThreshold }) continue
            if (kept.size == MaximumMasks) {
                crowded = true
                break
            }
            kept.add(candidate)
        }

        val coeffOffset = (BoxChannels + Classes) * anchors
        val coeffs = FloatArray(Coefficients)
        val masks = ArrayList<PersonMask>(kept.size)
        for (det in kept) {
            for (k in 0 until Coefficients) {
                coeffs[k] = predictions[coeffOffset + k * anchors + det.anchor]
            }
            val x1 = floor(det.left * maskWidth).toInt().coerceIn(0, maskWidth)
            val y1 = floor(det.top * maskHeight).toInt().coerceIn(0, maskHeight)
            val x2 = ceil(det.right * maskWidth).toInt().coerceIn(0, maskWidth)
            val y2 = ceil(det.bottom * maskHeight).toInt().coerceIn(0, maskHeight)
            val cells = BooleanArray(maskWidth * maskHeight)
            var anySet = false
            val planeSize = maskWidth * maskHeight
            for (y in y1 until y2) {
                val rowBase = y * maskWidth
                for (x in x1 until x2) {
                    val cell = rowBase + x
                    var dot = 0f
                    if (protoNchw) {
                        for (k in 0 until Coefficients) {
                            dot += coeffs[k] * prototypes[k * planeSize + cell]
                        }
                    } else {
                        val protoBase = cell * Coefficients
                        for (k in 0 until Coefficients) {
                            dot += coeffs[k] * prototypes[protoBase + k]
                        }
                    }
                    if (dot > 0f) {
                        cells[cell] = true
                        anySet = true
                    }
                }
            }
            if (anySet) {
                masks.add(PersonMask.wrap(maskWidth, maskHeight, cells, det.score))
            }
        }
        return DecodedPeople(masks, crowded)
    }
}
