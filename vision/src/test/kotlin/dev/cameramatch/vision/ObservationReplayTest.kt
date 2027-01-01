package dev.cameramatch.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ObservationReplayTest {
    private val identity = PixelTransform(1.0, 0.0, 0.0, 0.0, 1.0, 0.0)

    @Test
    fun choosesLatestCompletedSceneAtOrBeforeTheDisplayEstimate() {
        val ring = ObservationRing(capacity = 2)
        val first = snapshot(1, 10, 20)
        val second = snapshot(2, 30, 50)
        val third = snapshot(3, 60, 80)
        assertTrue(ring.record(second, 1))
        assertTrue(ring.record(first, 1))
        assertSame(first, ring.select(ms(40), 1))
        assertTrue(ring.record(third, 1))
        assertFalse(ring.record(first, 1))
        assertFalse(ring.record(third, 1))
        assertNull(ring.select(ms(90), 1, displayedSceneTimeNanos = ms(29)))
        assertSame(second, ring.select(ms(90), 1, displayedSceneTimeNanos = ms(59)))
        assertSame(third, ring.select(ms(90), 1))
        assertSame(third, ring.select(ms(160), 1))
        assertNull(ring.select(ms(161), 1))
    }

    @Test
    fun rejectsEarlierGenerationsAndInFlightScenesAfterInvalidation() {
        val ring = ObservationRing()
        val before = snapshot(1, 10, 20)
        val after = snapshot(2, 30, 40, generation = 2)
        assertTrue(ring.record(before, 1))
        assertNull(ring.select(ms(30), null))
        assertTrue(ring.record(after, 2))
        assertFalse(ring.record(before, 2))
        assertFalse(ring.record(before, 1))
        assertNull(ring.select(ms(50), 1))
        ring.invalidate(ms(60))
        assertNull(ring.select(ms(70), 2))
        assertFalse(ring.record(snapshot(3, 59, 70, generation = 2), 2))
        assertFalse(ring.record(snapshot(4, 60, 72, generation = 2), 2))
        val fresh = snapshot(5, 61, 73, generation = 2)
        assertTrue(ring.record(fresh, 2))
        assertSame(fresh, ring.select(ms(74), 2))
    }

    @Test
    fun aRapidPanRequiresANewSceneAfterTheSettleWindow() {
        val ring = ObservationRing()
        assertTrue(ring.record(snapshot(1, 10, 20), 1))
        ring.markRapidMotion(ms(24), ms(40))
        assertNull(ring.select(ms(25), 1))
        assertFalse(ring.record(snapshot(2, 23, 28), 1))
        assertFalse(ring.record(snapshot(3, 44, 61), 1))
        ring.markRapidMotion(ms(50), ms(40))
        assertNull(ring.select(ms(95), 1))
        assertFalse(ring.record(snapshot(4, 89, 96), 1))
        val stable = snapshot(5, 90, 99)
        assertTrue(ring.record(stable, 1))
        assertNull(ring.select(ms(98), 1))
        assertSame(stable, ring.select(ms(99), 1))
    }

    @Test
    fun somebodyWhoStepsInFrontBlocksTheRoundAtOnce() {
        val ring = ObservationRing()
        val visible = mask(100) { x, y -> x in 40..60 && y in 40..60 }
        val occluded = mask(100) { x, y -> x in 53..60 && y in 40..60 }
        val center = Point(50.0, 50.0)
        assertTrue(ring.record(snapshot(1, 10, 20, masks = listOf(visible)), 1))
        assertEquals(ReticleResult.VISIBLE_PERSON, assessReticle(ring.select(ms(20), 1), center, ms(20), 1))
        assertTrue(ring.record(snapshot(2, 30, 40, masks = listOf(occluded)), 1))
        assertEquals(ReticleResult.NO_TARGET, assessReticle(ring.select(ms(40), 1), center, ms(40), 1))
        assertTrue(ring.record(snapshot(3, 50, 60, masks = listOf(occluded, visible)).withStrangers(setOf(1)), 1))
        assertEquals(ReticleResult.OTHER_PERSON, assessReticle(ring.select(ms(60), 1), center, ms(60), 1))
        assertTrue(ring.record(snapshot(4, 70, 80), 1))
        assertEquals(ReticleResult.NO_TARGET, assessReticle(ring.select(ms(80), 1), center, ms(80), 1))
    }

    @Test
    fun bothLandscapeRotationsMapViewportThroughTheCroppedMask() {
        val reticle = Point(400.0, 300.0)
        val clockwise = PixelTransform(0.0, 0.1, 8.0, -0.1, 0.0, 93.0)
        val counterclockwise = PixelTransform(0.0, -0.1, 90.0, 0.1, 0.0, 7.0)
        val firstMask = mask(100) { x, y -> x in 36..40 && y in 51..55 }
        val secondMask = mask(100) { x, y -> x in 58..62 && y in 45..49 }
        val first = snapshot(1, 0, 10, transform = clockwise, masks = listOf(firstMask), width = 800, height = 600)
        val second = snapshot(2, 10, 20, generation = 2, transform = counterclockwise,
            masks = listOf(secondMask), width = 800, height = 600)
        assertEquals(ReticleResult.VISIBLE_PERSON, assessReticle(first, reticle, ms(10), 1))
        assertEquals(ReticleResult.VISIBLE_PERSON, assessReticle(second, reticle, ms(20), 2))
        assertEquals(ReticleResult.NO_TARGET, assessReticle(second, Point(800.0, 300.0), ms(20), 2))
        assertEquals(ReticleResult.NO_TARGET, assessReticle(second, Point(200.0, 100.0), ms(20), 2))
        assertEquals(ReticleResult.STALE, assessReticle(first, reticle, ms(20), 2))
    }

    @Test
    fun rejectsInvalidTimestampsTransformsAndThinMaskEdges() {
        val ring = ObservationRing()
        val malformed = snapshot(1, 20, 10)
        assertFalse(ring.record(malformed, 1))
        assertEquals(ReticleResult.STALE, assessReticle(malformed, Point(10.0, 10.0), ms(30), 1))
        val mask = mask(1_000) { x, _ -> x == 500 }
        val thin = snapshot(2, 10, 20, masks = listOf(mask), width = 1_000, height = 1_000)
        assertEquals(ReticleResult.NO_TARGET, assessReticle(thin, Point(500.0, 500.0), ms(20), 1))
        val singular = snapshot(3, 10, 20, transform = PixelTransform(0.0, 0.0, 500.0, 0.0, 0.0, 500.0),
            masks = listOf(mask))
        assertEquals(ReticleResult.NO_TARGET, assessReticle(singular, Point(50.0, 50.0), ms(20), 1))
        assertEquals(ReticleResult.NO_TARGET, assessReticle(thin, Point(Double.NaN, 500.0), ms(20), 1))
    }

    @Test
    fun aRoundWaitsForTheFrameThatWasOnScreenAndNeverUsesALaterOne() {
        val ring = ObservationRing()
        // The M55 needs about 240 ms per frame, so the frame on screen finishes after the round.
        assertTrue(ring.record(snapshot(1, 700, 940), 1))
        assertSame(ShotMatch.Waiting, ring.match(ms(1_000), 1, ms(1_000)))
        val seen = snapshot(2, 860, 1_100)
        assertTrue(ring.record(seen, 1))
        assertSame(ShotMatch.Waiting, ring.match(ms(1_000), 1, ms(1_150)))
        val later = snapshot(3, 1_001, 1_240, masks = listOf(mask(100) { _, _ -> true }))
        assertTrue(ring.record(later, 1))
        // The result does not count before the model has finished it.
        assertSame(ShotMatch.Waiting, ring.match(ms(1_000), 1, ms(1_239)))
        assertSame(seen, found(ring.match(ms(1_000), 1, ms(1_240))))
        assertEquals(ReticleResult.NO_TARGET, assessShot(ring.match(ms(1_000), 1, ms(1_240)), 1))
    }

    @Test
    fun aRoundWithoutAFrameNearTheDisplayedSceneMissesAfterABoundedWait() {
        val person = listOf(mask(100) { _, _ -> true })
        val old = ObservationRing()
        assertTrue(old.record(snapshot(1, 819, 900, masks = person), 1))
        assertSame(ShotMatch.Waiting, old.match(ms(1_000), 1, ms(1_499)))
        assertSame(ShotMatch.Missed, old.match(ms(1_000), 1, ms(1_500)))
        assertEquals(ReticleResult.STALE, assessShot(old.match(ms(1_000), 1, ms(1_500)), 1))

        val oldest = ObservationRing()
        assertTrue(oldest.record(snapshot(1, 820, 900, masks = person), 1))
        assertEquals(ReticleResult.VISIBLE_PERSON, assessShot(oldest.match(ms(1_000), 1, ms(1_500)), 1))

        val onlyLater = ObservationRing()
        assertTrue(onlyLater.record(snapshot(1, 1_001, 1_100, masks = person), 1))
        assertSame(ShotMatch.Missed, onlyLater.match(ms(1_000), 1, ms(1_100)))
    }

    @Test
    fun aPanPauseOrPreviewChangeBeforeTheDecisionCancelsTheTarget() {
        fun ring() = ObservationRing().apply { assertTrue(record(snapshot(1, 930, 1_100), 1)) }
        assertTrue(ring().match(ms(1_000), 1, ms(1_100)) is ShotMatch.Found)
        assertSame(ShotMatch.Missed, ring().apply { markRapidMotion(ms(1_050)) }.match(ms(1_000), 1, ms(1_100)))
        assertSame(ShotMatch.Missed, ring().apply { invalidate(ms(1_050)) }.match(ms(1_000), 1, ms(1_100)))
        assertSame(ShotMatch.Missed, ring().match(ms(1_000), 2, ms(1_100)))
        val moved = ring().apply { assertTrue(record(snapshot(2, 1_110, 1_200, generation = 2), 2)) }
        assertSame(ShotMatch.Missed, moved.match(ms(1_000), 1, ms(1_200)))
    }

    @Test
    fun aBlastUsesTheClosestFrameEvenOnAPhoneThatSkipsFrames() {
        val before = snapshot(1, 700, 940)
        val after = snapshot(2, 1_150, 1_400)
        val ring = ObservationRing()
        assertTrue(ring.record(before, 1))
        assertSame(ShotMatch.Waiting, ring.matchBlast(ms(1_000), 1, ms(1_300)))
        assertSame(before, found(ring.matchBlast(ms(1_000), 1, ms(1_750))))
        assertTrue(ring.record(after, 1))
        // 220 ms before the picture that was on the screen, and 230 ms after it.
        assertSame(before, found(ring.matchBlast(ms(1_000), 1, ms(1_400))))
        assertTrue(ring.record(snapshot(3, 900, 1_120), 1))
        assertEquals(3L, found(ring.matchBlast(ms(1_000), 1, ms(1_400))).frameId)

        val late = ObservationRing()
        assertTrue(late.record(after, 1))
        assertSame(after, found(late.matchBlast(ms(1_000), 1, ms(1_400))))
        // A picture from long before or after the blast says nothing about it.
        assertSame(ShotMatch.Missed, late.matchBlast(ms(1_700), 1, ms(2_450)))
        assertSame(ShotMatch.Missed, late.matchBlast(ms(600), 1, ms(1_400)))
        assertSame(ShotMatch.Missed, late.matchBlast(ms(1_000), 2, ms(1_400)))
    }

    private fun found(match: ShotMatch) = (match as ShotMatch.Found).observation

    private fun snapshot(
        id: Long,
        scene: Long,
        completed: Long,
        generation: Long = 1,
        transform: PixelTransform = identity,
        masks: List<PersonMask> = emptyList(),
        width: Int = 100,
        height: Int = 100,
    ) = LocalObservation(
        id, ms(scene), ms(completed), 0, generation, width, height, "replay", transform, masks,
    )

    private fun mask(size: Int, isPerson: (x: Int, y: Int) -> Boolean) =
        PersonMask(size, size, BooleanArray(size * size) { isPerson(it % size, it / size) }, 0.9f)

    private fun ms(value: Long) = value * 1_000_000L
}
