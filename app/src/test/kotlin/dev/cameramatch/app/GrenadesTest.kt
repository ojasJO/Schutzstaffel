package dev.cameramatch.app

import dev.cameramatch.core.GrenadeSpec
import dev.cameramatch.protocol.GrenadeType
import dev.cameramatch.protocol.PlayerState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GrenadesTest {
    private fun thrower(slot: Int, explodesAt: Long, type: GrenadeType = GrenadeType.GRENADE_TYPE_FRAG) =
        PlayerState.newBuilder().setSlot(slot).setLiveGrenade(type).setGrenadeExplodesAtMs(explodesAt).build()

    private fun player(slot: Int) = PlayerState.newBuilder().setSlot(slot).build()

    private fun GrenadeWatch.slots(players: List<PlayerState>, now: Long) = update(players, now).map { it.slot }

    @Test fun everyGrenadeGoesOffExactlyOnce() {
        val watch = GrenadeWatch()
        val live = listOf(thrower(1, 1_500), player(2))
        assertEquals(emptyList<Int>(), watch.slots(live, 1_499))
        assertEquals(listOf(1), watch.slots(live, 1_500))
        assertEquals(emptyList<Int>(), watch.slots(live, 1_540))
        assertEquals(emptyList<Int>(), watch.slots(listOf(player(1), player(2)), 1_700))
        // The next life brings another one.
        assertEquals(listOf(1), watch.slots(listOf(thrower(1, 9_000), player(2)), 9_000))
    }

    @Test fun aGrenadeTheRoomAlreadyDecidedStillGoesOff() {
        val watch = GrenadeWatch()
        watch.update(listOf(thrower(1, 1_500), thrower(2, 1_600, GrenadeType.GRENADE_TYPE_SMOKE)), 1_450)
        val blasts = watch.update(listOf(player(1), player(2)), 1_490)
        assertEquals(listOf(1 to GrenadeSpec.FRAG, 2 to GrenadeSpec.SMOKE), blasts.map { it.slot to it.spec })
    }

    @Test fun aPauseMovesTheBlast() {
        val watch = GrenadeWatch()
        watch.update(listOf(thrower(1, 1_500)), 1_000)
        assertEquals(emptyList<Int>(), watch.slots(listOf(thrower(1, 4_500)), 4_000))
        assertEquals(listOf(1), watch.slots(listOf(thrower(1, 4_500)), 4_500))
    }

    @Test fun aGrenadeFromANewerVersionIsNotShown() {
        val unknown = PlayerState.newBuilder().setSlot(1).setLiveGrenadeValue(99).setGrenadeExplodesAtMs(1_000).build()
        assertEquals(emptyList<Int>(), GrenadeWatch().slots(listOf(unknown), 2_000))
    }

    @Test fun aFlashFadesInsteadOfEndingAtOnce() {
        assertEquals(1f, flashStrength(until = 2_500, now = 0))
        assertTrue(flashStrength(until = 2_500, now = 1_800) in 0.4f..0.6f)
        assertEquals(0f, flashStrength(until = 2_500, now = 2_500))
    }
}
