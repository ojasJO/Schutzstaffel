package dev.cameramatch.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupAppearanceTest {
    private val red = checkNotNull(torsoFeature(rectangle(15, 42)) { _, _ -> 0xea301c })
    private val blue = checkNotNull(torsoFeature(rectangle(65, 92)) { _, _ -> 0x1d5bd5 })
    private val similarRed = checkNotNull(torsoFeature(rectangle(65, 92)) { _, _ -> 0xf0351d })

    @Test
    fun refusesSimilarOutfitsOnHeldOutViews() {
        val group = enrolled(blueSide = similarRed)
        val status = group.calibration()
        assertTrue(status.missingSlots.isEmpty())
        assertEquals(setOf(2, 3), status.conflictingSlots)
        assertFalse(status.ready)
        assertTrue(group.associate(1, ms(100), listOf(person(15, red))).isEmpty())
    }

    @Test
    fun heldOutFramesCannotBeReusedAsTraining() {
        val group = GroupAppearance(localSlot = 1)
        group.resetRoster(1, setOf(1, 2, 3))
        assertTrue(group.beginEnrollment(1, 2))
        assertTrue(group.enroll(1, 2, 12, TorsoView.FRONT, EnrollmentSample.TRAIN, red))
        assertFalse(group.enroll(1, 2, 12, TorsoView.FRONT, EnrollmentSample.HELD_OUT, red))
        assertEquals(setOf(2, 3), group.calibration().missingSlots)
        assertFalse(group.enroll(1, 3, 13, TorsoView.FRONT, EnrollmentSample.TRAIN, blue))
    }

    @Test
    fun attributesKnownColorsOnlyAfterRecentConsistentObservations() {
        val group = enrolled()
        assertTrue(group.calibration().ready)
        val scene = listOf(person(12, red), person(68, blue))
        assertEquals(listOf(null, null), group.associate(1, ms(100), scene).slots())
        assertEquals(listOf(null, null), group.associate(1, ms(160), scene).slots())
        val known = group.associate(1, ms(220), scene)
        assertEquals(listOf(2, 3), known.slots())
        assertNotEquals(known[0].trackId, known[1].trackId)
        assertTrue(group.associate(1, ms(200), scene).isEmpty())
        assertEquals(listOf(null, null), group.associate(1, ms(480), scene).slots())
    }

    @Test
    fun refusesBothTracksAtACrossingAndReacquiresAfterTheySeparate() {
        val group = enrolled()
        val initial = listOf(person(12, red), person(68, blue))
        group.associate(1, ms(100), initial)
        group.associate(1, ms(150), initial)
        val before = group.associate(1, ms(200), initial)
        assertEquals(listOf(2, 3), before.slots())
        val overlap = listOf(person(32, red), person(40, blue))
        assertEquals(listOf(null, null), group.associate(1, ms(250), overlap).slots())
        assertEquals(listOf(null, null), group.associate(1, ms(300), overlap).slots())
        val swapped = listOf(person(12, blue), person(68, red))
        assertEquals(listOf(null, null), group.associate(1, ms(350), swapped).slots())
        assertEquals(listOf(null, null), group.associate(1, ms(400), swapped).slots())
        val after = group.associate(1, ms(450), swapped)
        assertEquals(listOf(3, 2), after.slots())
        assertTrue(after.none { it.trackId in before.map(LocalAttribution::trackId) })
    }

    @Test
    fun occlusionClearsEvidenceAndExpiredTracksAreNotReused() {
        val group = enrolled()
        val scene = listOf(person(20, red))
        group.associate(1, ms(100), scene)
        group.associate(1, ms(150), scene)
        val before = group.associate(1, ms(200), scene).single()
        assertEquals(2, before.slot)
        assertTrue(group.associate(1, ms(240), emptyList()).isEmpty())
        assertNull(group.associate(1, ms(280), scene).single().slot)
        val after = group.associate(1, ms(700), scene).single()
        assertNotEquals(before.trackId, after.trackId)
        assertNull(after.slot)
        assertNull(group.associate(1, ms(740), scene).single().slot)
        assertEquals(2, group.associate(1, ms(780), scene).single().slot)
    }

    @Test
    fun rejectsDuplicateClaimsAndClearsGalleryOnRosterChange() {
        val group = enrolled()
        for (now in listOf(100L, 150L, 200L, 250L)) {
            val result = group.associate(1, ms(now), listOf(person(12, red), person(68, red)))
            assertEquals(listOf(null, null), result.slots())
        }
        group.resetRoster(2, setOf(1, 2, 3))
        assertFalse(group.calibration().ready)
        assertEquals(setOf(2, 3), group.calibration().missingSlots)
        assertFalse(group.beginEnrollment(1, 2))
        assertTrue(group.associate(2, ms(400), listOf(person(12, red))).isEmpty())
        group.clear()
        assertFalse(group.beginEnrollment(2, 2))
    }

    @Test
    fun maskSamplingExcludesTheFaceAndRejectsUnreliableCoverage() {
        val group = enrolled()
        val mask = rectangle(12, 39)
        val shirt = checkNotNull(torsoFeature(mask) { _, y -> if (y < 28) 0x1d5bd5 else 0xea301c })
        val scene = listOf(VisiblePerson(mask, shirt))
        group.associate(1, ms(100), scene)
        group.associate(1, ms(150), scene)
        assertEquals(2, group.associate(1, ms(200), scene).single().slot)
        assertNull(torsoFeature(mask) { x, _ -> if (x < 20) 0xea301c else null })
        assertNull(torsoFeature(rectangle(12, 17)) { _, _ -> 0xea301c })
    }

    private fun enrolled(blueSide: TorsoFeature = blue): GroupAppearance {
        val group = GroupAppearance(localSlot = 1)
        group.resetRoster(1, setOf(1, 2, 3))
        var frame = 1L
        for ((slot, color) in listOf(2 to red, 3 to blueSide)) {
            assertTrue(group.beginEnrollment(1, slot))
            for (view in TorsoView.entries) {
                assertTrue(group.enroll(1, slot, frame++, view, EnrollmentSample.TRAIN, color))
                assertTrue(group.enroll(1, slot, frame++, view, EnrollmentSample.HELD_OUT, color))
            }
        }
        return group
    }

    private fun person(left: Int, feature: TorsoFeature) = VisiblePerson(rectangle(left, left + 27), feature)

    private fun rectangle(left: Int, right: Int) =
        PersonMask(110, 90, BooleanArray(110 * 90) { it % 110 in left..right && it / 110 in 10..79 }, 0.9f)

    private fun List<LocalAttribution>.slots(): List<Int?> = map(LocalAttribution::slot)
    private fun ms(value: Long) = value * 1_000_000
}
