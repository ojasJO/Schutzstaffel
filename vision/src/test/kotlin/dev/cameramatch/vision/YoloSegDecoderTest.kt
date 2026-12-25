package dev.cameramatch.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YoloSegDecoderTest {
    private fun emptyPredictions(anchors: Int) = FloatArray(YoloSegDecoder.PredictionChannels * anchors)

    private fun setDetection(
        pred: FloatArray,
        anchors: Int,
        anchor: Int,
        cx: Float,
        cy: Float,
        w: Float,
        h: Float,
        personScore: Float,
        classId: Int = 0,
        coeff0: Float = 1f,
    ) {
        pred[anchor] = cx
        pred[anchors + anchor] = cy
        pred[2 * anchors + anchor] = w
        pred[3 * anchors + anchor] = h
        pred[(YoloSegDecoder.BoxChannels + classId) * anchors + anchor] = personScore
        pred[(YoloSegDecoder.BoxChannels + YoloSegDecoder.Classes) * anchors + anchor] = coeff0
    }

    private fun constantProto(width: Int, height: Int, value: Float = 1f): FloatArray {
        val proto = FloatArray(width * height * YoloSegDecoder.Coefficients)
        for (i in 0 until width * height) {
            proto[i * YoloSegDecoder.Coefficients] = value
        }
        return proto
    }

    @Test
    fun returnsEmptyForBlankPredictions() {
        val decoded = YoloSegDecoder.decode(
            predictions = emptyPredictions(4),
            anchors = 4,
            prototypes = constantProto(8, 8),
            maskWidth = 8,
            maskHeight = 8,
        )
        assertTrue(decoded.masks.isEmpty())
        assertFalse(decoded.crowded)
    }

    @Test
    fun decodesNormalizedSinglePersonAndRejectsCompetingClass() {
        val anchors = 2
        val pred = emptyPredictions(anchors)
        setDetection(pred, anchors, 0, cx = 0.5f, cy = 0.5f, w = 0.5f, h = 0.5f, personScore = 0.8f)
        // Anchor 1 has person score 0.7 but class 1 beats it at 0.9.
        setDetection(pred, anchors, 1, cx = 0.2f, cy = 0.2f, w = 0.2f, h = 0.2f, personScore = 0.7f)
        pred[(YoloSegDecoder.BoxChannels + 1) * anchors + 1] = 0.9f

        val decoded = YoloSegDecoder.decode(
            predictions = pred,
            anchors = anchors,
            prototypes = constantProto(8, 8, 1f),
            maskWidth = 8,
            maskHeight = 8,
        )
        assertEquals(1, decoded.masks.size)
        val mask = decoded.masks.single()
        assertTrue(mask.contains(4, 4))
        assertFalse(mask.contains(0, 0))
    }

    @Test
    fun suppressesOverlappingDuplicateWithNmsAndKeepsSeparatedPeople() {
        val anchors = 3
        val pred = emptyPredictions(anchors)
        setDetection(pred, anchors, 0, cx = 0.25f, cy = 0.5f, w = 0.3f, h = 0.5f, personScore = 0.9f)
        // Duplicate of anchor 0 with lower score.
        setDetection(pred, anchors, 1, cx = 0.26f, cy = 0.5f, w = 0.3f, h = 0.5f, personScore = 0.6f)
        // Distinct second person on the right.
        setDetection(pred, anchors, 2, cx = 0.75f, cy = 0.5f, w = 0.3f, h = 0.5f, personScore = 0.85f)

        val decoded = YoloSegDecoder.decode(
            predictions = pred,
            anchors = anchors,
            prototypes = constantProto(16, 16, 1f),
            maskWidth = 16,
            maskHeight = 16,
        )
        assertEquals(2, decoded.masks.size)
    }

    @Test
    fun capsMasksAtEightAndMarksCrowded() {
        val anchors = 10
        val pred = emptyPredictions(anchors)
        for (i in 0 until anchors) {
            val cx = 0.05f + i * 0.095f
            setDetection(pred, anchors, i, cx = cx, cy = 0.5f, w = 0.06f, h = 0.4f, personScore = 0.9f - i * 0.01f)
        }
        val decoded = YoloSegDecoder.decode(
            predictions = pred,
            anchors = anchors,
            prototypes = constantProto(40, 20, 1f),
            maskWidth = 40,
            maskHeight = 20,
        )
        assertEquals(YoloSegDecoder.MaximumMasks, decoded.masks.size)
        assertTrue(decoded.crowded)
    }

    @Test
    fun handlesPixelSpaceCoordinates() {
        val anchors = 1
        val pred = emptyPredictions(anchors)
        setDetection(pred, anchors, 0, cx = 160f, cy = 160f, w = 160f, h = 160f, personScore = 0.9f)
        val decoded = YoloSegDecoder.decode(
            predictions = pred,
            anchors = anchors,
            prototypes = constantProto(8, 8, 1f),
            maskWidth = 8,
            maskHeight = 8,
            inputWidth = 320,
            inputHeight = 320,
        )
        assertEquals(1, decoded.masks.size)
        assertTrue(decoded.masks.single().contains(4, 4))
        assertFalse(decoded.masks.single().contains(0, 0))
    }
}
