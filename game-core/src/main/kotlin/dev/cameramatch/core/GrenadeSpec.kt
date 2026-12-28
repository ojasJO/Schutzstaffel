package dev.cameramatch.core

/**
 * Grenade rules shared by the embedded LAN host and dedicated JVM service.
 * Names match `dev.cameramatch.protocol.GrenadeType`.
 *
 * The room knows no positions. The authority times the fuse, and the thrower's camera then reports whether the
 * opponent is still in view. Smoke needs no report, because it covers the whole room.
 */
enum class GrenadeSpec(val damage: Int = 0, val effectMs: Long = 0) {
    FRAG(damage = 60),
    /** The target sees nothing and can neither fire, reload nor throw. */
    FLASH(effectMs = 2_500),
    /** Nobody can hit anybody while the smoke is thick. */
    SMOKE(effectMs = 5_000);

    companion object {
        const val PER_LIFE = 1
        const val FUSE_MS = 1_500L
        /** Time after the blast in which the thrower's phone may report whom its camera saw. */
        const val REPORT_MS = 1_000L
        const val SMOKE_RISE_MS = 400L
        const val SMOKE_CLEAR_MS = 1_200L

        /** How much of the view the smoke hides, from 0 to 1, for smoke that is gone at [until]. */
        fun smokeDensity(until: Long, now: Long): Float {
            val left = until - now
            val age = SMOKE.effectMs - left
            if (left <= 0 || age <= 0) return 0f
            return minOf(1f, age / SMOKE_RISE_MS.toFloat(), left / SMOKE_CLEAR_MS.toFloat())
        }
    }
}

data class LiveGrenade(val spec: GrenadeSpec, val explodesAt: Long) {
    /** Smoke starts at once. The others wait for the thrower's report and are spent without one. */
    internal val endsAt get() = if (spec == GrenadeSpec.SMOKE) explodesAt else explodesAt + GrenadeSpec.REPORT_MS
}
