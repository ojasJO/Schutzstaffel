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

    @Test fun aStrangerInTheCrosshairIsNotTheOpponent() {
        val besides = PersonMask(10, 10, BooleanArray(100) { it % 10 < 3 }, 0.9f)
        val crowd = observed(listOf(besides, mask))
        assertEquals(ReticleResult.VISIBLE_PERSON, assessReticle(crowd, Point(5.0, 5.0), 3_000, 4))
        assertEquals(ReticleResult.VISIBLE_PERSON, assessReticle(crowd.withStrangers(setOf(0)), Point(5.0, 5.0), 3_000, 4))
        assertEquals(ReticleResult.OTHER_PERSON, assessReticle(crowd.withStrangers(setOf(1)), Point(5.0, 5.0), 3_000, 4))
        assertEquals(ReticleResult.OTHER_PERSON, assessReticle(crowd.withStrangers(setOf(0)), Point(1.0, 5.0), 3_000, 4))
        assertEquals(ReticleResult.NO_TARGET, assessReticle(crowd.withStrangers(setOf(1)), Point(8.0, 5.0), 3_000, 4))
    }

    @Test fun shotgunSpreadCanReachTheOpponentWithoutAwardingBystanderHits() {
        val aim = Point(2.6, 5.0)
        val frame = observed(listOf(mask))
        assertEquals(ReticleResult.NO_TARGET, assessReticle(frame, aim, 3_000, 4))
        assertEquals(ReticleResult.VISIBLE_PERSON, assessReticle(frame, aim, 3_000, 4, shotgunSpread = true))
        assertEquals(
            ReticleResult.NO_TARGET,
            assessReticle(frame.withStrangers(setOf(0)), aim, 3_000, 4, shotgunSpread = true),
        )
        val bystander = PersonMask(10, 10, BooleanArray(100) { it % 10 < 3 }, 0.9f)
        val covered = observed(listOf(bystander, mask)).withStrangers(setOf(0))
        assertEquals(ReticleResult.OTHER_PERSON, assessReticle(covered, aim, 3_000, 4, shotgunSpread = true))
    }

    @Test fun aBlastReachesAVisibleOpponentNearTheCrosshairOnly() {
        fun blast(from: Int, to: Int, strangers: Set<Int> = emptySet(), rows: IntRange = 10..89): ReticleResult {
            val person = PersonMask(100, 100, BooleanArray(10_000) { it % 100 in from..to && it / 100 in rows }, 0.9f)
            val frame = LocalObservation(1, 1_000, 2_000, 100, 4, 100, 100, "test", identity, listOf(person))
            return assessBlast(ShotMatch.Found(frame.withStrangers(strangers)), 4)
        }
        assertEquals(ReticleResult.VISIBLE_PERSON, blast(45, 55))
        assertEquals(ReticleResult.VISIBLE_PERSON, blast(68, 90))
        assertEquals(ReticleResult.NO_TARGET, blast(82, 99))
        assertEquals(ReticleResult.OTHER_PERSON, blast(45, 55, strangers = setOf(0)))
        // One hand above the sofa.
        assertEquals(ReticleResult.NO_TARGET, blast(48, 53, rows = 48..53))
        assertEquals(ReticleResult.STALE, assessBlast(ShotMatch.Missed, 4))
    }

    @Test fun rejectsFutureStaleAndAfterTransformChange() {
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
