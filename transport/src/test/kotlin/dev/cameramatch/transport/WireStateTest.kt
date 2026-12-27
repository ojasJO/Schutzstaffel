package dev.cameramatch.transport

import dev.cameramatch.core.Command
import dev.cameramatch.core.EventKind
import dev.cameramatch.core.GameReducer
import dev.cameramatch.core.Mode
import dev.cameramatch.core.RoomInput
import dev.cameramatch.core.RoomState
import dev.cameramatch.core.Rules
import dev.cameramatch.core.Target
import dev.cameramatch.core.Transition
import dev.cameramatch.core.WeaponSpec
import dev.cameramatch.protocol.WeaponType
import org.junit.Assert.assertEquals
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

    private fun hit(gun: WeaponSpec): Transition {
        var state = RoomState(rules = Rules(Mode.DUEL, 300_000))
        var now = 0L
        fun step(input: RoomInput) = GameReducer.reduce(state, input, now++).also { state = it.state }
        step(RoomInput.Join(1))
        step(RoomInput.Join(2))
        step(RoomInput.Action(1, Command.SelectWeapon(gun)))
        val roster = state.rosterRevision
        for (slot in 1..2) step(RoomInput.Action(slot, Command.Ready(roster, true)))
        step(RoomInput.Action(1, Command.Start))
        for (slot in 1..2) step(RoomInput.Action(slot, Command.CalibrationStatus(roster, 0, true)))
        now = checkNotNull(state.startAt)
        step(RoomInput.Tick)
        return step(RoomInput.Action(1, Command.Shot(1, Target(2, 1))))
    }
}
