package dev.cameramatch.app

import dev.cameramatch.presentation.RangeScene
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RangeImpactTest {
    @Test
    fun spreadImpactStaysNearTheMovingTarget() {
        val impact = checkNotNull(rangeImpact(0f, 0f, 0.8f, hit = true, at = 42))
        assertTrue(hypot(impact.x - 0.8, impact.y) < RangeScene.TARGET_RADIUS)
        assertEquals(RangeScene.TARGET_DISTANCE.toDouble(), impact.depth, 0.0)
        assertEquals(42L, impact.at)
    }

    @Test
    fun onlyKnownFloorHitsProduceMissEffects() {
        assertNull(rangeImpact(0f, 0f, 0f, hit = false, at = 0))
        assertNull(rangeImpact(27f, -12f, 0f, hit = false, at = 0))
        val floor = checkNotNull(rangeImpact(0f, -15f, 0f, hit = false, at = 0))
        assertEquals(-1.37, floor.y, 0.0)
        assertTrue(floor.depth in 2.0..8.0)
    }
}
