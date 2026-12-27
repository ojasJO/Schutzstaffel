package dev.cameramatch.app

import dev.cameramatch.vision.LocalObservation
import dev.cameramatch.vision.ObservationRing
import dev.cameramatch.vision.PixelTransform
import dev.cameramatch.vision.ShotMatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DelayedShotsTest {
    @Test
    fun aFullMagazineKeepsItsOrderAndFireRateWithoutFallingBehind() {
        val shots = DelayedShots<Int>()
        val ring = ObservationRing()
        // Frame spacing and age measured on the Galaxy M55 with the 486x230 input.
        val spacing = 133
        val age = 240
        val sent = mutableListOf<Pair<Int, Int>>()
        var fired = 0
        var matched = 0
        for (now in 0..7_000) {
            val scene = now - age
            if (scene >= 0 && scene % spacing == 0) assertTrue(ring.record(frame(scene, now), 1))
            // The held trigger repeats after 200 ms plus a few milliseconds of scheduling.
            if (now >= 1_000 && (now - 1_000) % 204 == 0 && fired < 25) assertTrue(shots.fire(fired++, ms(now), 1, ms(190)))
            if (now % 8 == 0) shots.next(ms(now)) { at, generation -> ring.match(at, generation, ms(now)) }?.let {
                if (it.frame is ShotMatch.Found) matched++
                sent.add(it.shot to now)
            }
        }
        assertEquals((0 until 25).toList(), sent.map { it.first })
        assertEquals(25, matched)
        // The authority refuses rounds less than 170 ms apart.
        assertTrue(sent.zipWithNext().all { (before, after) -> after.second - before.second >= 190 })
        assertTrue(sent.all { (shot, at) -> at - (1_000 + shot * 204) in 100..400 })
    }

    @Test
    fun aFasterGunSendsItsRoundsFaster() {
        val shots = DelayedShots<Int>()
        for (round in 0..2) assertTrue(shots.fire(round, ms(1_000 + round * 100), 1, ms(90)))
        // One late frame decides all three. They still leave one at a time, at the gun's own rate.
        val sent = (1_300..1_600 step 8).filter { shots.next(ms(it)) { _, _ -> ShotMatch.Missed } != null }
        assertEquals(3, sent.size)
        assertTrue(sent.zipWithNext().all { (before, after) -> after - before in 90..98 })
    }

    @Test
    fun laterRoundsKeepTheirOwnFrameButNeverOvertake() {
        val shots = DelayedShots<String>()
        assertTrue(shots.fire("first", ms(1_000), 1, ms(190)))
        assertFalse(shots.fire("too soon", ms(1_100), 1, ms(190)))
        assertTrue(shots.fire("second", ms(1_200), 1, ms(190)))
        val frame = ShotMatch.Found(frame(1_120, 1_300))
        assertNull(shots.next(ms(1_300)) { at, _ -> if (at == ms(1_000)) ShotMatch.Waiting else frame })
        // The second round's frame has left the history by now.
        assertEquals("first", shots.next(ms(1_500)) { _, _ -> ShotMatch.Missed }?.shot)
        assertNull(shots.next(ms(1_600)) { _, _ -> ShotMatch.Missed })
        val second = shots.next(ms(1_690)) { _, _ -> ShotMatch.Missed }
        assertEquals("second", second?.shot)
        assertSame(frame, second?.frame)
        assertEquals(0, shots.size)
    }

    private fun frame(scene: Int, completed: Int) = LocalObservation(
        scene.toLong(), ms(scene), ms(completed), 0, 1, 100, 100, "test",
        PixelTransform(1.0, 0.0, 0.0, 0.0, 1.0, 0.0), emptyList(),
    )

    private fun ms(value: Int) = value * 1_000_000L
}
