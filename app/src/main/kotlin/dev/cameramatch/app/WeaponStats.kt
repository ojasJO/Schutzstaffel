package dev.cameramatch.app

import dev.cameramatch.core.WeaponSpec
import dev.cameramatch.presentation.Gun
import dev.cameramatch.protocol.PlayerState

/** The rules for a gun. The names in both lists are the same. */
internal val Gun.spec get() = WeaponSpec.valueOf(name)

/** The gun that the authority gave this player. A gun from a newer version counts as a rifle. */
internal val PlayerState.spec
    get() = WeaponSpec.entries.firstOrNull { "WEAPON_TYPE_${it.name}" == weapon.name } ?: WeaponSpec.RIFLE

internal val WeaponSpec.roundsPerMinute get() = (60_000 / fireIntervalMs).toInt()

/** Two rounds may arrive this close together. The authority allows a little less than the full interval. */
internal val WeaponSpec.spacingNanos get() = (fireIntervalMs - 10) * 1_000_000
