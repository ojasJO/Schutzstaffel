package dev.cameramatch.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WeaponSpecTest {
    private fun activeDuel(weapon1: WeaponSpec, weapon2: WeaponSpec): RoomState {
        var state = RoomState(rules = Rules(Mode.DUEL, 300_000))
        state = GameReducer.reduce(state, RoomInput.Join(1), 0).state
        state = GameReducer.reduce(state, RoomInput.Join(2), 1).state
        state = GameReducer.reduce(state, RoomInput.Action(1, Command.SelectWeapon(weapon1)), 2).state
        state = GameReducer.reduce(state, RoomInput.Action(2, Command.SelectWeapon(weapon2)), 3).state
        val rev = state.rosterRevision
        state = GameReducer.reduce(state, RoomInput.Action(1, Command.Ready(rev, true)), 4).state
        state = GameReducer.reduce(state, RoomInput.Action(2, Command.Ready(rev, true)), 5).state
        state = GameReducer.reduce(state, RoomInput.Action(1, Command.Start), 6).state
        state = GameReducer.reduce(state, RoomInput.Action(1, Command.CalibrationStatus(rev, 0, true)), 7).state
        state = GameReducer.reduce(state, RoomInput.Action(2, Command.CalibrationStatus(rev, 0, true)), 8).state
        val startAt = requireNotNull(state.startAt)
        return GameReducer.reduce(state, RoomInput.Tick, startAt).state
    }

    @Test
    fun selectWeaponSetsMagazineInLobbyAndRejectsInActive() {
        val duel = activeDuel(WeaponSpec.SHOTGUN, WeaponSpec.PISTOL)
        assertEquals(WeaponSpec.SHOTGUN.magazine, duel.players.getValue(1).ammo)
        assertEquals(WeaponSpec.PISTOL.magazine, duel.players.getValue(2).ammo)

        val denied = GameReducer.reduce(duel, RoomInput.Action(1, Command.SelectWeapon(WeaponSpec.SMG)), duel.lastAdvancedMs + 10)
        assertFalse(denied.reply!!.accepted)
        assertEquals(Reason.WRONG_PHASE, denied.reply!!.reason)
    }

    @Test
    fun shotgunDeals50DamageAndEnforces700MsFireRate() {
        var state = activeDuel(WeaponSpec.SHOTGUN, WeaponSpec.RIFLE)
        val t0 = state.lastAdvancedMs
        val hit1 = GameReducer.reduce(state, RoomInput.Action(1, Command.Shot(1, Target(2, 1))), t0)
        assertTrue(hit1.reply!!.accepted)
        assertEquals(50, hit1.state.players.getValue(2).hp)
        assertEquals(5, hit1.state.players.getValue(1).ammo)

        val tooEarly = GameReducer.reduce(hit1.state, RoomInput.Action(1, Command.Shot(1, Target(2, 1))), t0 + 300)
        assertFalse(tooEarly.reply!!.accepted)
        assertEquals(Reason.TOO_EARLY, tooEarly.reply!!.reason)

        val hit2 = GameReducer.reduce(hit1.state, RoomInput.Action(1, Command.Shot(1, Target(2, 1))), t0 + 700)
        assertTrue(hit2.reply!!.accepted)
        assertEquals(0, hit2.state.players.getValue(2).hp)
        assertEquals(1, hit2.state.players.getValue(1).eliminations)
    }

    @Test
    fun sniperConcussDelaysTargetNextFire() {
        val state = activeDuel(WeaponSpec.SNIPER, WeaponSpec.RIFLE)
        val t0 = state.lastAdvancedMs
        val hit = GameReducer.reduce(state, RoomInput.Action(1, Command.Shot(1, Target(2, 1))), t0)
        assertEquals(25, hit.state.players.getValue(2).hp)
        assertEquals(t0 + WeaponEffect.CONCUSS_MS, hit.state.players.getValue(2).nextFireAt)
    }

    @Test
    fun shotgunReloadAddsOneShellAndAcceptedShotCancelsTheRest() {
        val initial = activeDuel(WeaponSpec.SHOTGUN, WeaponSpec.RIFLE)
        val start = initial.lastAdvancedMs
        val interval = WeaponSpec.SHOTGUN.fireIntervalMs
        val step = WeaponSpec.SHOTGUN.reloadStepMs
        val first = GameReducer.reduce(initial, RoomInput.Action(1, Command.Shot(1, null)), start)
        val second = GameReducer.reduce(first.state, RoomInput.Action(1, Command.Shot(1, null)), start + interval)
        val reloadAt = start + 2 * interval
        val reload = GameReducer.reduce(second.state, RoomInput.Action(1, Command.Reload(1)), reloadAt)
        val before = GameReducer.reduce(reload.state, RoomInput.Tick, reloadAt + step - 1)
        assertEquals(4, before.state.players.getValue(1).ammo)
        val chambered = GameReducer.reduce(before.state, RoomInput.Tick, reloadAt + step)
        assertEquals(5, chambered.state.players.getValue(1).ammo)
        assertEquals(reloadAt + 2 * step, chambered.state.players.getValue(1).reloadUntil)
        val fire = GameReducer.reduce(chambered.state, RoomInput.Action(1, Command.Shot(1, null)), reloadAt + step)
        assertTrue(fire.reply!!.accepted)
        val settled = GameReducer.reduce(fire.state, RoomInput.Tick, reloadAt + 3 * step)
        assertEquals(4, settled.state.players.getValue(1).ammo)
        assertEquals(null, settled.state.players.getValue(1).reloadUntil)
    }

    @Test
    fun pistolReloadCompletesIn1300Ms() {
        var state = activeDuel(WeaponSpec.PISTOL, WeaponSpec.RIFLE)
        val t0 = state.lastAdvancedMs
        state = GameReducer.reduce(state, RoomInput.Action(1, Command.Shot(1, null)), t0).state
        state = GameReducer.reduce(state, RoomInput.Action(1, Command.Reload(1)), t0 + 200).state
        assertEquals(t0 + 200 + WeaponSpec.PISTOL.reloadMs, state.players.getValue(1).reloadUntil)
        val finished = GameReducer.reduce(state, RoomInput.Tick, t0 + 200 + WeaponSpec.PISTOL.reloadMs).state
        assertEquals(WeaponSpec.PISTOL.magazine, finished.players.getValue(1).ammo)
    }
}
