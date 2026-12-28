package dev.cameramatch.transport

import dev.cameramatch.core.Command
import dev.cameramatch.core.EventKind
import dev.cameramatch.core.GameReducer
import dev.cameramatch.core.GrenadeSpec
import dev.cameramatch.core.Mode
import dev.cameramatch.core.RoomInput
import dev.cameramatch.core.RoomState
import dev.cameramatch.core.Rules
import dev.cameramatch.core.Target
import dev.cameramatch.core.Transition
import dev.cameramatch.core.WeaponSpec
import dev.cameramatch.protocol.GrenadeType
import dev.cameramatch.protocol.ProtocolVersion
import dev.cameramatch.protocol.WeaponType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WireStateTest {
    @Test
    fun everyGunHasAWireType() {
        val types = WeaponType.entries.filter { it != WeaponType.WEAPON_TYPE_UNSPECIFIED && it != WeaponType.UNRECOGNIZED }
        assertEquals(WeaponSpec.entries.toSet(), types.map { it.core() }.toSet())
        for (gun in WeaponSpec.entries) assertEquals(gun, WeaponType.valueOf("WEAPON_TYPE_${gun.name}").core())
    }

    @Test
    fun aHitReportsTheDamageOfTheGunThatFired() {
        for (gun in WeaponSpec.entries) {
            val hit = hit(gun)
            val damage = checkNotNull(hit.events.single { it.kind == EventKind.DAMAGE }.wire(hit.state)).event.damage
            assertEquals(gun.damage, damage.damage)
            assertEquals(100 - gun.damage, damage.health)
        }
    }

    @Test
    fun everyGrenadeHasAWireType() {
        val types = GrenadeType.entries.filter { it != GrenadeType.GRENADE_TYPE_UNSPECIFIED && it != GrenadeType.UNRECOGNIZED }
        assertEquals(GrenadeSpec.entries.toSet(), types.map { it.core() }.toSet())
        for (grenade in GrenadeSpec.entries) assertEquals(grenade, GrenadeType.valueOf("GRENADE_TYPE_${grenade.name}").core())
    }

    @Test
    fun bothPhonesSeeAThrownGrenadeAndWhatItDid() {
        val match = Match()
        val thrownAt = match.now
        match.act(1, Command.ThrowGrenade(1, GrenadeSpec.FRAG))
        val thrower = match.state.wireSnapshot(0).snapshot.playersList.first { it.slot == 1 }
        assertEquals(GrenadeType.GRENADE_TYPE_FRAG, thrower.liveGrenade)
        assertEquals(thrownAt + GrenadeSpec.FUSE_MS, thrower.grenadeExplodesAtMs)
        assertEquals(0, thrower.grenades)
        match.now = thrower.grenadeExplodesAtMs
        val blast = match.act(1, Command.GrenadeReport(1, Target(2, 1)))
        val damage = checkNotNull(blast.events.single().wire(blast.state)).event.damage
        assertEquals(GrenadeSpec.FRAG.damage, damage.damage)
        assertEquals(GrenadeType.GRENADE_TYPE_FRAG, damage.grenade)
        assertFalse(match.state.wireSnapshot(0).snapshot.playersList.first { it.slot == 1 }.hasGrenadeExplodesAtMs())
    }

    /** Phones with different rules must not play together. After a rule change, raise MAJOR and then update this line. */
    @Test
    fun changedRulesNeedANewProtocolVersion() {
        val guns = WeaponSpec.entries.map { listOf(it, it.damage, it.magazine, it.fireIntervalMs, it.reloadMs, it.effect, it.automatic) }
        val grenades = GrenadeSpec.entries.map { listOf(it, it.damage, it.effectMs) }
        val times = listOf(GrenadeSpec.PER_LIFE, GrenadeSpec.FUSE_MS, GrenadeSpec.REPORT_MS, GrenadeSpec.SMOKE_RISE_MS, GrenadeSpec.SMOKE_CLEAR_MS)
        assertEquals("version 2, rules 406144925", "version ${ProtocolVersion.MAJOR}, rules ${"$guns $grenades $times".hashCode()}")
    }

    private fun hit(gun: WeaponSpec): Transition = Match(gun).act(1, Command.Shot(1, Target(2, 1)))

    private class Match(gun: WeaponSpec = WeaponSpec.RIFLE) {
        var state = RoomState(rules = Rules(Mode.DUEL, 300_000))
        var now = 0L

        init {
            step(RoomInput.Join(1))
            step(RoomInput.Join(2))
            act(1, Command.SelectWeapon(gun))
            val roster = state.rosterRevision
            for (slot in 1..2) act(slot, Command.Ready(roster, true))
            act(1, Command.Start)
            for (slot in 1..2) act(slot, Command.CalibrationStatus(roster, 0, true))
            now = checkNotNull(state.startAt)
            step(RoomInput.Tick)
        }

        fun step(input: RoomInput) = GameReducer.reduce(state, input, now++).also { state = it.state }
        fun act(slot: Int, command: Command) = step(RoomInput.Action(slot, command))
    }
}
