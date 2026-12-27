package dev.cameramatch.core

/** Per-weapon combat effect applied deterministically by [GameReducer]. */
enum class WeaponEffect {
    NONE,
    /** Fast micro-shake stagger cue on hit. */
    STAGGER,
    /** Heavy recoil flinch cue on hit. */
    FLINCH,
    /** Forgiving close-range reticle spread tolerance on client. */
    SPREAD,
    /** Delays the target's next shot by [CONCUSS_MS]. */
    CONCUSS,
    /** Delays an active reload on the target by [JAM_MS]. */
    JAM;

    companion object {
        const val CONCUSS_MS = 400L
        const val JAM_MS = 300L
    }
}

/**
 * Authoritative weapon stats shared by the embedded LAN host and dedicated JVM service.
 * Names match `dev.cameramatch.presentation.Gun` and `dev.cameramatch.protocol.WeaponType`.
 */
enum class WeaponSpec(
    val ammoLabel: String,
    val damage: Int,
    val magazine: Int,
    val fireIntervalMs: Long,
    val reloadMs: Long,
    val effect: WeaponEffect,
    val effectLabel: String,
) {
    RIFLE("5.56 Standard", damage = 20, magazine = 25, fireIntervalMs = 200L, reloadMs = 2_000L, WeaponEffect.NONE, "Balanced"),
    CARBINE("5.56 Short", damage = 17, magazine = 30, fireIntervalMs = 160L, reloadMs = 1_900L, WeaponEffect.NONE, "Fast handling"),
    SMG("9mm Rapid", damage = 12, magazine = 32, fireIntervalMs = 100L, reloadMs = 1_800L, WeaponEffect.STAGGER, "Rapid stagger"),
    PISTOL("9mm Sidearm", damage = 20, magazine = 15, fireIntervalMs = 180L, reloadMs = 1_300L, WeaponEffect.NONE, "Fast reload"),
    REVOLVER(".44 Magnum", damage = 35, magazine = 6, fireIntervalMs = 420L, reloadMs = 2_200L, WeaponEffect.FLINCH, "Heavy flinch"),
    SHOTGUN("12-Gauge Buck", damage = 50, magazine = 6, fireIntervalMs = 700L, reloadMs = 2_400L, WeaponEffect.SPREAD, "Wide spread"),
    SNIPER(".308 Bolt", damage = 75, magazine = 5, fireIntervalMs = 1_050L, reloadMs = 2_600L, WeaponEffect.CONCUSS, "Concuss (+0.4s)"),
    PROJECTOR("Pulse Cell", damage = 18, magazine = 20, fireIntervalMs = 190L, reloadMs = 1_700L, WeaponEffect.JAM, "EMP jam (+0.3s)"),
}
