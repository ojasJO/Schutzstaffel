package dev.cameramatch.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpponentLookTest {
    private val look = OpponentLook()
    private var now = 0L
    private var frameId = 0L

    private class Person(val left: Int, val color: Int, val top: Int = 10, val width: Int = 24, val height: Int = 80)

    private val red = 0xc03028
    private val blue = 0x2850c0

    @Test
    fun aStrangerInFrontOfAHiddenOpponentIsNotTheOpponent() {
        scanOpponent()
        // Only the stranger is visible, because the opponent stands exactly behind them.
        assertEquals(ReticleResult.OTHER_PERSON, aim(Person(38, blue)))
        now += ms(1_000)
        assertEquals(ReticleResult.VISIBLE_PERSON, aim(Person(38, red)))
        // The stranger steps in front again, exactly where the opponent was a moment ago.
        assertEquals(ReticleResult.OTHER_PERSON, aim(Person(38, blue)))
    }

    @Test
    fun theOpponentCountsInACrowdWhereverTheyStand() {
        scanOpponent()
        assertEquals(ReticleResult.VISIBLE_PERSON, aim(Person(4, blue), Person(38, red), Person(70, blue)))
        assertEquals(ReticleResult.OTHER_PERSON, aim(Person(4, red), Person(38, blue)))
        assertEquals(ReticleResult.NO_TARGET, aim(Person(4, red), Person(70, blue)))
    }

    @Test
    fun onlyOnePersonCanBeTheOpponent() {
        scanOpponent()
        val judged = judge(Person(4, 0xb83830), Person(38, red))
        assertEquals(setOf(0), judged.strangers)
    }

    @Test
    fun aFigureTooSmallToRecogniseCountsOnlyWhileNobodyElseIsAround() {
        scanOpponent()
        val far = Person(47, red, top = 45, width = 6, height = 14)
        assertEquals(ReticleResult.VISIBLE_PERSON, aim(far))
        now += ms(2_000)
        assertEquals(ReticleResult.OTHER_PERSON, aim(Person(38, blue)))
        now += ms(2_000)
        assertEquals(ReticleResult.OTHER_PERSON, aim(far))
        now += ms(6_000)
        assertEquals(ReticleResult.VISIBLE_PERSON, aim(far))
    }

    @Test
    fun oneBadFrameDoesNotLoseAnOpponentWhoIsFollowed() {
        scanOpponent()
        repeat(3) { assertEquals(ReticleResult.VISIBLE_PERSON, aim(Person(38, red))) }
        // The torso disappears behind an arm or a gun. The person is still the same one.
        assertEquals(ReticleResult.VISIBLE_PERSON, aim(Person(38, NoColor)))
        // Trousers fill the picture while the player aims low. Nobody else is around.
        repeat(5) { assertEquals(ReticleResult.VISIBLE_PERSON, aim(Person(38, blue, top = 0, height = 90))) }
    }

    @Test
    fun withoutAScanOnlySomebodyWhoIsAloneCounts() {
        assertFalse(look.ready)
        assertEquals(ReticleResult.VISIBLE_PERSON, aim(Person(38, blue)))
        assertEquals(ReticleResult.OTHER_PERSON, aim(Person(38, blue), Person(70, red)))
    }

    @Test
    fun theScanNeedsAWholePersonNearbyWhoStandsAlone() {
        look.startScan()
        assertEquals(ScanHint.AIM_AT_OPPONENT, hintFor())
        assertEquals(ScanHint.AIM_AT_OPPONENT, hintFor(Person(4, red)))
        assertEquals(ScanHint.MOVE_CLOSER, hintFor(Person(42, red, top = 35, width = 14, height = 30)))
        assertEquals(ScanHint.SHOW_WHOLE_BODY, hintFor(Person(38, red, top = 0, height = 100)))
        assertEquals(ScanHint.ONE_PERSON_ONLY, hintFor(Person(38, red), Person(58, blue)))
        assertEquals(0f, checkNotNull(look.scan).progress)
        assertNull(hintFor(Person(38, red)))
        assertTrue(checkNotNull(look.scan).progress > 0f)
        assertFalse(look.ready)
    }

    @Test
    fun theScanIgnoresSomebodyElseWhoTakesTheOpponentsPlace() {
        look.startScan()
        repeat(4) { judge(Person(38, red)) }
        val before = checkNotNull(look.scan).progress
        now += ms(3_000)
        assertEquals(ScanHint.SOMEONE_ELSE, hintFor(Person(38, blue)))
        assertEquals(before, checkNotNull(look.scan).progress)
        assertNull(hintFor(Person(38, red)))
        repeat(20) { judge(Person(38, red)) }
        assertTrue(look.ready)
        assertEquals(ReticleResult.OTHER_PERSON, aim(Person(38, blue)))
    }

    @Test
    fun theScanLearnsTheFrontAndTheBack() {
        look.startScan()
        repeat(6) { judge(Person(38, red)) }
        repeat(6) { judge(Person(38, 0x30a040)) }
        assertTrue(look.ready)
        assertEquals(ReticleResult.VISIBLE_PERSON, aim(Person(38, red)))
        now += ms(5_000)
        assertEquals(ReticleResult.VISIBLE_PERSON, aim(Person(38, 0x30a040)))
        now += ms(5_000)
        assertEquals(ReticleResult.OTHER_PERSON, aim(Person(38, blue)))
    }

    @Test
    fun itFollowsSlowChangesOfLightButForgetsThemWithTheNextScan() {
        scanOpponent()
        // Half of the light goes within five seconds.
        for (step in 0..19) {
            val light = 1 - step * 0.5 / 19
            val shade = listOf(16, 8, 0).sumOf { ((red shr it and 255) * light).toInt() shl it }
            assertEquals("step $step", ReticleResult.VISIBLE_PERSON, aim(Person(38, shade)))
        }
        look.clear()
        assertFalse(look.ready)
        assertNull(look.scan)
    }

    private fun scanOpponent() {
        look.startScan()
        repeat(12) { judge(Person(38, red)) }
        assertTrue(look.ready)
        now += ms(10_000)
    }

    private fun hintFor(vararg people: Person): ScanHint? {
        judge(*people)
        return checkNotNull(look.scan).hint
    }

    private fun aim(vararg people: Person): ReticleResult =
        judge(*people).let { assessReticle(it, Point(50.0, 50.0), it.completedAtNanos, 1) }

    private fun judge(vararg people: Person): LocalObservation {
        now += ms(260)
        val masks = people.map { person ->
            PersonMask(100, 100, BooleanArray(10_000) {
                it % 100 in person.left until person.left + person.width && it / 100 in person.top until person.top + person.height
            }, 0.9f)
        }
        val features = masks.mapIndexed { index, mask ->
            if (people[index].color == NoColor) null else torsoFeature(mask) { _, _ -> people[index].color }
        }
        return look.judge(LocalObservation(++frameId, now, now + ms(20), 0, 1, 100, 100, "test",
            PixelTransform(1.0, 0.0, 0.0, 0.0, 1.0, 0.0), masks, features))
    }

    private fun ms(value: Long) = value * 1_000_000L

    private companion object {
        const val NoColor = -1
    }
}
