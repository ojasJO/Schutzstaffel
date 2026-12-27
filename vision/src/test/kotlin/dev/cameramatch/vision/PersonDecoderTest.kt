package dev.cameramatch.vision

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Properties
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonDecoderTest {
    private val decoder = PersonDecoder(PersonModel.Width, PersonModel.Height)

    @Test
    fun theBundledModelMatchesItsManifestAndTheDecoder() {
        val folder = listOf(File("src/main/assets/models"), File("vision/src/main/assets/models")).first { it.isDirectory }
        val manifest = Properties().apply { File(folder, "rtmdet-ins-tiny.properties").inputStream().use(::load) }
        for ((name, file) in listOf("graph" to "rtmdet-ins-tiny.ncnn.param", "weights" to "rtmdet-ins-tiny.ncnn.bin")) {
            val bytes = File(folder, file).readBytes()
            assertEquals(manifest.getProperty("${name}_bytes"), bytes.size.toString())
            assertEquals(manifest.getProperty("${name}_sha256"),
                MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        }
        assertEquals("3,${PersonModel.Height},${PersonModel.Width}", manifest.getProperty("input_shape"))
        val places = decoder.places
        assertEquals("$places,1;$places,4;$places,169;${PersonModel.Height / 8},${PersonModel.Width / 8},8",
            manifest.getProperty("output_shapes"))
        assertEquals("Apache-2.0", manifest.getProperty("license"))
        assertTrue("Apache License" in File(folder, "RTMDET-LICENSE.txt").readText())
        assertTrue("BSD 3-Clause License" in File(folder, "NCNN-LICENSE.txt").readText())
    }

    /** Real model outputs for a person who is half hidden by another. tools/import_rtmdet.py wrote the expected masks. */
    @Test
    fun masksOfOverlappingPeopleMatchTheDesktopReference() {
        val data = ByteBuffer.wrap(checkNotNull(javaClass.getResourceAsStream("/two-people.bin")).use { it.readBytes() })
            .order(ByteOrder.LITTLE_ENDIAN)
        val outputs = Outputs()
        val places = data.getInt()
        val expectedPeople = data.getInt()
        repeat(places) {
            val place = data.getInt()
            outputs.scores[place] = data.getFloat()
            repeat(4) { outputs.reach[place * 4 + it] = data.getFloat() }
            repeat(PersonDecoder.KernelSize) { outputs.kernels[place * PersonDecoder.KernelSize + it] = data.getFloat() }
        }
        for (i in outputs.features.indices) outputs.features[i] = data.getFloat()

        val people = outputs.decode()
        assertEquals(expectedPeople, people.size)
        for (mask in people) {
            assertEquals(data.getFloat(), mask.confidence, 0.0001f)
            val packed = ByteArray(mask.width * mask.height / 8).also(data::get)
            val expected = List(mask.width * mask.height) { packed[it / 8].toInt() shr (7 - it % 8) and 1 == 1 }
            val differing = expected.indices.count { mask.contains(it % mask.width, it / mask.width) != expected[it] }
            assertTrue("$differing cells differ", differing <= 2)
        }
        assertFalse(data.hasRemaining())
        assertNoSharedCells(people)
    }

    @Test
    fun thePersonInFrontOwnsEveryCellWhereTwoMasksMeet() {
        val outputs = Outputs()
        outputs.person(column = 20, row = 14, logit = 2f, strength = 1f, halfWidth = 10f, halfHeight = 12f)
        outputs.person(column = 32, row = 14, logit = 1f, strength = 3f, halfWidth = 10f, halfHeight = 12f)
        val (behind, front) = outputs.decode()
        // Cells between both people lie inside both masks. The stronger one is in front, even with a lower score.
        assertTrue(front.contains(96, 56))
        assertFalse(behind.contains(96, 56))
        assertTrue(behind.contains(60, 56))
        assertNoSharedCells(listOf(behind, front))
    }

    @Test
    fun oneBodyNeverBecomesTwoPeopleAndWeakOrBrokenBoxesDisappear() {
        val outputs = Outputs()
        outputs.person(column = 20, row = 14, logit = 2f, strength = 2f, halfWidth = 8f, halfHeight = 12f)
        outputs.person(column = 21, row = 14, logit = 1f, strength = 1f, halfWidth = 4f, halfHeight = 6f)
        outputs.person(column = 45, row = 14, logit = -1f, strength = 1f, halfWidth = 6f, halfHeight = 6f)
        outputs.person(column = 50, row = 14, logit = 1f, strength = 1f, halfWidth = Float.NaN, halfHeight = 6f)
        outputs.person(column = 55, row = 14, logit = Float.NaN, strength = 1f, halfWidth = 4f, halfHeight = 6f)
        assertEquals(1, outputs.decode().size)
        assertTrue(Outputs().decode().isEmpty())
    }

    @Test
    fun aDecoderKeepsNothingFromTheFrameBefore() {
        val outputs = Outputs()
        outputs.person(column = 20, row = 14, logit = 2f, strength = 1f, halfWidth = 6f, halfHeight = 6f)
        fun cells() = outputs.decode().single().let { mask ->
            BooleanArray(mask.width * mask.height) { mask.contains(it % mask.width, it / mask.width) }
        }
        val first = cells()
        Outputs().apply {
            person(column = 24, row = 14, logit = 2f, strength = 5f, halfWidth = 14f, halfHeight = 12f)
            decode()
        }
        assertArrayEquals(first, cells())
    }

    private fun assertNoSharedCells(people: List<PersonMask>) {
        val mask = people.first()
        assertTrue((0 until mask.width * mask.height).all { cell ->
            people.count { it.contains(cell % mask.width, cell / mask.width) } <= 1
        })
    }

    private inner class Outputs {
        val scores = FloatArray(decoder.places) { -10f }
        val reach = FloatArray(decoder.places * 4)
        val kernels = FloatArray(decoder.places * PersonDecoder.KernelSize)
        val features = FloatArray(PersonModel.Width / 8 * (PersonModel.Height / 8) * PersonDecoder.FeatureSize)

        fun decode() = decoder.decode(scores, reach, kernels, features)

        /** A person at the finest level whose mask fills the box evenly with the given strength. */
        fun person(column: Int, row: Int, logit: Float, strength: Float, halfWidth: Float, halfHeight: Float) {
            val place = row * PersonModel.Width / 8 + column
            scores[place] = logit
            for ((side, distance) in listOf(halfWidth, halfHeight, halfWidth, halfHeight).withIndex()) {
                reach[place * 4 + side] = distance
            }
            kernels[place * PersonDecoder.KernelSize + PersonDecoder.KernelSize - 1] = strength
        }
    }
}
