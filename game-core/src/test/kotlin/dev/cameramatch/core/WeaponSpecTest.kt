package dev.cameramatch.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
    fun projectorJamDelaysTargetActiveReload() {
        var state = activeDuel(WeaponSpec.PROJECTOR, WeaponSpec.RIFLE)
        val t0 = state.lastAdvancedMs
        // Player 2 fires one shot and starts reloading.
        state = GameReducer.reduce(state, RoomInput.Action(2, Command.Shot(1, null)), t0).state
        state = GameReducer.reduce(state, RoomInput.Action(2, Command.Reload(1)), t0 + 250).state
        val reloadBefore = state.players.getValue(2).reloadUntil
        assertNotNull(reloadBefore)

        val hit = GameReducer.reduce(state, RoomInput.Action(1, Command.Shot(1, Target(2, 1))), t0 + 300)
        assertEquals(reloadBefore!! + WeaponEffect.JAM_MS, hit.state.players.getValue(2).reloadUntil)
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
