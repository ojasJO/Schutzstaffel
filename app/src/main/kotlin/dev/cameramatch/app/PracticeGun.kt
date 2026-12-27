package dev.cameramatch.app

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.cameramatch.core.WeaponSpec
import dev.cameramatch.presentation.Gun
import kotlinx.coroutines.delay

/** Ammo, fire rate and reload in practice, where no authority keeps them. The rules are the same as in a match. */
@Stable
internal class PracticeGun(val spec: WeaponSpec) {
    var ammo by mutableIntStateOf(spec.magazine)
        private set
    var reloadEnd by mutableLongStateOf(0L)
        private set
    private var nextFireAt = 0L

    val reloading get() = reloadEnd > 0
    val canFire get() = ammo > 0 && (!reloading || spec.loadsSingleRounds)
    val canReload get() = !reloading && ammo < spec.magazine

    /** Returns false when the gun cannot fire yet. The last round starts a reload. */
    fun fire(now: Long = SystemClock.elapsedRealtime()): Boolean {
        if (!canFire || now < nextFireAt - 10) return false
        reloadEnd = 0
        ammo--
        nextFireAt = now + spec.fireIntervalMs
        if (ammo == 0) reload(now)
        return true
    }

    fun reload(now: Long = SystemClock.elapsedRealtime()) {
        if (canReload) reloadEnd = now + spec.reloadStepMs
    }

    fun reset() {
        ammo = spec.magazine
        reloadEnd = 0L
        nextFireAt = 0L
    }

    fun finishReload() {
        ammo = if (spec.loadsSingleRounds) ammo + 1 else spec.magazine
        reloadEnd = if (ammo < spec.magazine) reloadEnd + spec.reloadStepMs else 0
    }
}

@Composable
internal fun rememberPracticeGun(gun: Gun): PracticeGun {
    val state = remember(gun) { PracticeGun(gun.spec) }
    LaunchedEffect(state, state.reloadEnd) {
        if (state.reloading) {
            delay(state.reloadEnd - SystemClock.elapsedRealtime())
            state.finishReload()
        }
    }
    return state
}
