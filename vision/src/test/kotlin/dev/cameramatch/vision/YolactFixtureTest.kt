package dev.cameramatch.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.Properties

class YolactFixtureTest {
    private val modelsDir: File by lazy {
        listOf(
            File("src/main/assets/models"),
            File("vision/src/main/assets/models"),
        ).first { it.isDirectory }
    }

    @Test
    fun packagedModelManifestAndLicensesMatchDesktopReference() {
        val manifestFile = File(modelsDir, "yolact-edge.properties")
        val modelFile = File(modelsDir, "yolact-edge.tflite")
        val nxpLicense = File(modelsDir, "NXP-LICENSE.txt")
        val modelLicense = File(modelsDir, "YOLACT-EDGE-MODEL-LICENSE.txt")

        assertTrue(manifestFile.isFile)
        assertTrue(modelFile.isFile)
        assertTrue(nxpLicense.isFile)
        assertTrue(modelLicense.isFile)

        val manifest = Properties().apply { manifestFile.inputStream().use(::load) }
        assertEquals("MIT", manifest.getProperty("license"))
        assertEquals("1,550,550,3", manifest.getProperty("input_shape"))
        assertEquals("INT8", manifest.getProperty("input_type"))
        assertEquals("1.0", manifest.getProperty("input_scale"))
        assertEquals("-128", manifest.getProperty("input_zero_point"))
        assertEquals("BGR", manifest.getProperty("channel_order"))
        assertEquals("FLOAT32", manifest.getProperty("output_type"))
        assertEquals(
            "1,19248,4;1,80,19248;1,138,138,32;1,19248,32",
            manifest.getProperty("output_shapes"),
        )
        assertEquals("0", manifest.getProperty("person_label_index"))

        val modelBytes = modelFile.readBytes()
        assertEquals(8_752_416, modelBytes.size)
        assertEquals(
            "da7fa76f1b4a510581b9c7e99217f2fb751dd2c99cc540e2831d63cd02a123e4",
            sha256(modelBytes),
        )
        // TFLite flatbuffers carry "TFL3" as the 4-byte file identifier at offset 4.
        assertEquals("TFL3", String(modelBytes, 4, 4, Charsets.US_ASCII))

        val nxpBytes = nxpLicense.readBytes()
        assertEquals(1061, nxpBytes.size)
        assertEquals(
            "b04ea36b5aa92fac8b9efaf9b7d0544ada54f058522cc9e5c4ecd7c9f5b088c0",
            sha256(nxpBytes),
        )

        val yolactLicenseBytes = modelLicense.readBytes()
        assertEquals(1094, yolactLicenseBytes.size)
        assertEquals(
            "aff8ba9e2a7681acd5f5df6d6bbf784d9f95343465f03c3a4ead155abaae696a",
            sha256(yolactLicenseBytes),
        )
    }

    @Test
    fun inputQuantizationReversesRgbToBgrWithZeroPointOffset() {
        val quantized = YolactDecoder.quantizedLookup(scale = 1.0f, zeroPoint = -128)
        val rgb = byteArrayOf(
            0, 0, 0,
            255.toByte(), 128.toByte(), 10,
        )
        val dst = ByteBuffer.allocateDirect(6)
        YolactDecoder.packRgbToQuantizedBgr(rgb, pixelCount = 2, quantized = quantized, dst = dst)
        dst.rewind()

        assertEquals((-128).toByte(), dst.get())
        assertEquals((-128).toByte(), dst.get())
        assertEquals((-128).toByte(), dst.get())
        assertEquals((10 - 128).toByte(), dst.get())
        assertEquals((128 - 128).toByte(), dst.get())
        assertEquals((255 - 128).toByte(), dst.get())
    }

    @Test
    fun geometryMatchesPinnedAndDerivedTensorContracts() {
        val pinned = YolactDecoder.PinnedGeometry
        assertEquals(YolactDecoder.Anchors, pinned.anchors)
        assertEquals(YolactDecoder.MaskSide, pinned.maskWidth)
        assertEquals(YolactDecoder.MaskSide, pinned.maskHeight)
        assertEquals(1f, pinned.boxScaleX, 0f)
        assertEquals(1f, pinned.boxScaleY, 0f)

        // Shapes reported by LiteRT for the models that tools/resize_yolact.py writes.
        fun shapes(width: Int, height: Int) = YolactGeometry(width, height).run { listOf(anchors, maskWidth, maskHeight) }
        assertEquals(listOf(3882, 90, 42), shapes(358, 166))
        assertEquals(listOf(5430, 106, 50), shapes(422, 198))
        assertEquals(listOf(7206, 122, 58), shapes(486, 230))
    }

    @Test
    fun wideModelScalesBoxesAndMaskRowsIndependently() {
        val wide = YolactGeometry(358, 166)
        fun floats(count: Int) = FloatBuffer.allocate(count)
        val boxes = floats(wide.anchors * 4)
        val scores = floats(YolactDecoder.Classes * wide.anchors)
        val prototypes = floats(wide.maskWidth * wide.maskHeight * YolactDecoder.Coefficients)
        val coefficients = floats(wide.anchors * YolactDecoder.Coefficients)
        val anchor = wide.anchors - 1
        // The person covers x 50% to 75% and y 25% to 100% of the input, as pixels divided by 550.
        floatArrayOf(.50f * 358 / 550, .25f * 166 / 550, .75f * 358 / 550, 166f / 550)
            .forEachIndexed { index, value -> boxes.put(anchor * 4 + index, value) }
        scores.put(anchor, .9f)
        coefficients.put(anchor * YolactDecoder.Coefficients, 1f)
        for (pixel in 0 until wide.maskWidth * wide.maskHeight) prototypes.put(pixel * YolactDecoder.Coefficients, 1f)

        val mask = YolactDecoder.decode(boxes, scores, prototypes, coefficients, wide).masks.single()
        assertEquals(90, mask.width)
        assertEquals(42, mask.height)
        assertTrue(mask.contains(45, 11) && mask.contains(66, 41))
        assertFalse(mask.contains(43, 20) || mask.contains(69, 20) || mask.contains(50, 9))

        // A stronger class at the same anchor must use this model's row stride.
        scores.put(5 * wide.anchors + anchor, .95f)
        assertTrue(YolactDecoder.decode(boxes, scores, prototypes, coefficients, wide).masks.isEmpty())
    }

    @Test
    fun blankFixtureProducesNoPersonCandidates() {
        val tensors = ReferenceTensors()
        for (i in 0 until YolactDecoder.Anchors) {
            tensors.scores.put(i, 0.19f)
        }
        val decoded = tensors.decode()
        assertTrue(decoded.masks.isEmpty())
        assertFalse(decoded.crowded)

        val observation = observationFor(decoded, sceneTimeNanos = 10_000_000L, completedAtNanos = 25_000_000L)
        assertEquals(
            ReticleResult.NO_TARGET,
            assessReticle(observation, Point(70.0, 55.0), nowNanos = 30_000_000L, currentGeneration = 1L),
        )
    }

    @Test
    fun referencePersonMaskDecodesAndEnforces100MsFreshnessGate() {
        val tensors = ReferenceTensors()
        val anchor = 42
        tensors.setBox(anchor, 0.15f, 0.10f, 0.85f, 0.95f)
        tensors.setScore(anchor, classIndex = 0, value = 0.9883f)
        tensors.setScore(anchor, classIndex = 1, value = 0.01f)
        tensors.setCoefficient(anchor, channel = 0, value = 1.0f)

        // Non-person anchor with higher class-1 score must be ignored.
        tensors.setBox(100, 0.0f, 0.0f, 1.0f, 1.0f)
        tensors.setScore(100, classIndex = 0, value = 0.50f)
        tensors.setScore(100, classIndex = 1, value = 0.95f)

        // Populate prototype channel 0 inside [21..117, 14..131] so area ~= 7,830 cells and (70, 55) is inside.
        for (y in 20 until 110) {
            for (x in 26 until 113) {
                tensors.setPrototype(x, y, channel = 0, value = 1.0f)
            }
        }

        val decoded = tensors.decode()
        assertFalse(decoded.crowded)
        assertEquals(1, decoded.masks.size)
        val mask = decoded.masks.single()
        assertEquals(YolactDecoder.MaskSide, mask.width)
        assertEquals(YolactDecoder.MaskSide, mask.height)
        assertEquals(0.9883f, mask.confidence, 1e-6f)
        assertTrue(mask.contains(70, 55))
        assertFalse(mask.contains(130, 5))

        var area = 0
        for (y in 0 until mask.height) {
            for (x in 0 until mask.width) {
                if (mask.contains(x, y)) area++
            }
        }
        assertTrue("Expected reference mask area in 7300..8300, got $area", area in 7300..8300)

        val ring = ObservationRing()
        val observation = observationFor(decoded, sceneTimeNanos = 1_000_000_000L, completedAtNanos = 1_040_000_000L)
        assertTrue(ring.record(observation, currentGeneration = 1L))

        val fresh = ring.select(nowNanos = 1_100_000_000L, currentGeneration = 1L)
        assertNotNull(fresh)
        assertEquals(
            ReticleResult.VISIBLE_PERSON,
            assessReticle(fresh, Point(70.0, 55.0), nowNanos = 1_100_000_000L, currentGeneration = 1L),
        )

        // Strictly keep the 100 ms freshness gate.
        assertNull(ring.select(nowNanos = 1_100_000_001L, currentGeneration = 1L))
        assertEquals(
            ReticleResult.STALE,
            assessReticle(observation, Point(70.0, 55.0), nowNanos = 1_100_000_001L, currentGeneration = 1L),
        )
    }

    @Test
    fun nmsSuppressesOverlappingBoxesAndCrowdedSetsAmbiguous() {
        val tensors = ReferenceTensors()
        // Two heavily overlapping boxes for the same person -> NMS keeps 1.
        tensors.setBox(0, 0.1f, 0.1f, 0.5f, 0.8f)
        tensors.setScore(0, classIndex = 0, value = 0.92f)
        tensors.setBox(1, 0.11f, 0.11f, 0.51f, 0.81f)
        tensors.setScore(1, classIndex = 0, value = 0.85f)
        assertEquals(1, tensors.decode().masks.size)
        assertEquals(1, tensors.decode(duelOnly = true).masks.size)

        tensors.setBox(2, 0.60f, 0.1f, 0.95f, 0.8f)
        tensors.setScore(2, classIndex = 0, value = 0.75f)
        val duel = tensors.decode(duelOnly = true)
        assertTrue(duel.crowded)
        assertTrue(duel.masks.isEmpty())
        assertEquals(2, tensors.decode().masks.size)
        assertEquals(
            ReticleResult.AMBIGUOUS,
            assessReticle(observationFor(duel, 10_000_000L, 20_000_000L), Point(40.0, 40.0), 25_000_000L, 1L),
        )

        // Add 8 more distinct non-overlapping people (total 9 > MaximumMasks=8) -> crowded = true, capped at 8.
        for (idx in 2..9) {
            val left = (idx - 2) * 0.1f
            tensors.setBox(idx, left, 0.0f, left + 0.05f, 0.2f)
            tensors.setScore(idx, classIndex = 0, value = 0.80f - idx * 0.01f)
        }
        val crowdedDecoded = tensors.decode()
        assertTrue(crowdedDecoded.crowded)
        assertEquals(YolactDecoder.MaximumMasks, crowdedDecoded.masks.size)
        assertEquals(
            ReticleResult.AMBIGUOUS,
            assessReticle(
                observationFor(crowdedDecoded, sceneTimeNanos = 10_000_000L, completedAtNanos = 20_000_000L),
                Point(40.0, 40.0),
                nowNanos = 25_000_000L,
                currentGeneration = 1L,
            ),
        )
    }

    private fun observationFor(
        decoded: DecodedPeople,
        sceneTimeNanos: Long,
        completedAtNanos: Long,
    ) = LocalObservation(
        frameId = 1L,
        sceneTimeNanos = sceneTimeNanos,
        completedAtNanos = completedAtNanos,
        inferenceNanos = completedAtNanos - sceneTimeNanos,
        transformGeneration = 1L,
        previewWidth = YolactDecoder.MaskSide,
        previewHeight = YolactDecoder.MaskSide,
        cropDescription = "550x550 · 0°",
        previewToMask = PixelTransform(1.0, 0.0, 0.0, 0.0, 1.0, 0.0),
        masks = decoded.masks,
        crowded = decoded.crowded,
    )

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private class ReferenceTensors {
        val boxes: FloatBuffer = allocateFloats(YolactDecoder.Anchors * 4)
        val scores: FloatBuffer = allocateFloats(YolactDecoder.Classes * YolactDecoder.Anchors)
        val prototypes: FloatBuffer = allocateFloats(
            YolactDecoder.MaskSide * YolactDecoder.MaskSide * YolactDecoder.Coefficients,
        )
        val coefficients: FloatBuffer = allocateFloats(YolactDecoder.Anchors * YolactDecoder.Coefficients)

        fun setBox(anchor: Int, x1: Float, y1: Float, x2: Float, y2: Float) {
            val base = anchor * 4
            boxes.put(base, x1)
            boxes.put(base + 1, y1)
            boxes.put(base + 2, x2)
            boxes.put(base + 3, y2)
        }

        fun setScore(anchor: Int, classIndex: Int, value: Float) {
            scores.put(classIndex * YolactDecoder.Anchors + anchor, value)
        }

        fun setPrototype(x: Int, y: Int, channel: Int, value: Float) {
            val pixel = y * YolactDecoder.MaskSide + x
            prototypes.put(pixel * YolactDecoder.Coefficients + channel, value)
        }

        fun setCoefficient(anchor: Int, channel: Int, value: Float) {
            coefficients.put(anchor * YolactDecoder.Coefficients + channel, value)
        }

        fun decode(duelOnly: Boolean = false): DecodedPeople =
            YolactDecoder.decode(boxes, scores, prototypes, coefficients, duelOnly = duelOnly)

        private fun allocateFloats(count: Int): FloatBuffer =
            ByteBuffer.allocateDirect(count * Float.SIZE_BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }
}
