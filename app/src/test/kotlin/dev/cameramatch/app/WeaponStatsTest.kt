package dev.cameramatch.app

import dev.cameramatch.core.WeaponSpec
import dev.cameramatch.presentation.Gun
import dev.cameramatch.protocol.PlayerState
import dev.cameramatch.protocol.WeaponType
import org.junit.Assert.assertEquals
import org.junit.Test

class WeaponStatsTest {
    @Test
    fun everyGunHasRulesAndANameOnTheWire() {
        assertEquals(Gun.entries.map { it.name }.toSet(), WeaponSpec.entries.map { it.name }.toSet())
        for (gun in Gun.entries) {
            val player = PlayerState.newBuilder().setWeapon(WeaponType.valueOf("WEAPON_TYPE_${gun.name}")).build()
            assertEquals(gun.spec, player.spec)
        }
    }

    @Test
    fun anUnknownGunCountsAsARifle() {
        assertEquals(WeaponSpec.RIFLE, PlayerState.newBuilder().setWeaponValue(99).build().spec)
    }
}
