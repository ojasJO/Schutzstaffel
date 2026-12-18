package dev.cameramatch.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReticleTest {
    private val identity = PixelTransform(1.0, 0.0, 0.0, 0.0, 1.0, 0.0)
    private val mask = PersonMask(10, 10, BooleanArray(100) { it % 10 in 3..6 && it / 10 in 3..6 }, 0.9f)
    private fun observed(masks: List<PersonMask>) = LocalObservation(
        1, 1_000, 2_000, 100, 4, 10, 10, "test", identity, masks,
    )

    @Test fun emptyCoveredAndForegroundPixelsAreDistinct() {
        assertEquals(ReticleResult.NO_TARGET, assessReticle(observed(emptyList()), Point(5.0, 5.0), 3_000, 4))
        assertEquals(ReticleResult.VISIBLE_PERSON, assessReticle(observed(listOf(mask)), Point(5.0, 5.0), 3_000, 4))
        assertEquals(ReticleResult.NO_TARGET, assessReticle(observed(listOf(mask)), Point(2.0, 5.0), 3_000, 4))
    }

    @Test fun rejectsAmbiguousFutureStaleAndAfterTransformChange() {
        assertEquals(ReticleResult.AMBIGUOUS, assessReticle(observed(listOf(mask, mask)), Point(5.0, 5.0), 3_000, 4))
        assertEquals(ReticleResult.STALE, assessReticle(observed(listOf(mask)), Point(5.0, 5.0), 3_000, 5))
        assertEquals(ReticleResult.STALE, assessReticle(observed(listOf(mask)), Point(5.0, 5.0), 1_500, 4))
        assertEquals(ReticleResult.STALE, assessReticle(observed(listOf(mask)), Point(5.0, 5.0), 110_000_000, 4))
    }

    @Test fun inverseRestoresRotatedAndCroppedCoordinates() {
        val p = Point(20.0, 35.0)
        val transform = PixelTransform(0.0, 0.5, 14.0, -0.5, 0.0, 98.0)
        assertEquals(p, checkNotNull(transform.inverse()).map(transform.map(p)))
        assertNull(PixelTransform(0.0, 0.0, 1.0, 0.0, 0.0, 1.0).inverse())
    }
}
