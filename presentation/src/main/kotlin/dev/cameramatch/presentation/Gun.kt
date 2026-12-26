package dev.cameramatch.presentation

/** How long the authority takes to reload. Every reload clip has this length. */
internal const val RELOAD_MS = 2_000L

/** Fire clips are shorter than the 200 ms between shots, so held fire shows every shot. */
internal const val FIRE_MS = 180L

internal class ReloadSound(val atMs: Long, val sample: Int)

private infix fun Int.at(ms: Long) = ReloadSound(ms, this)

/**
 * A gun changes the model, animation and sound only. Damage, fire rate, magazine and reload time are the same for all.
 * Sound times follow the reload clips in presentation/tools/import_guns.py. The names are saved in the player's settings.
 */
enum class Gun(
    val title: String,
    internal val fire: Int,
    internal val draw: Int,
    internal val reload: List<ReloadSound>,
) {
    RIFLE(
        "Rifle", R.raw.fire_rifle, R.raw.draw_rifle,
        listOf(R.raw.bolt_back at 280, R.raw.mag_in at 760, R.raw.mag_seat at 1_240, R.raw.bolt_forward at 1_560),
    ),
    SMG(
        "Submachine gun", R.raw.fire_smg, R.raw.draw_rifle,
        listOf(
            R.raw.mag_out at 260, R.raw.mag_in at 1_020, R.raw.mag_seat at 1_430,
            R.raw.charge_back at 1_600, R.raw.charge_forward at 1_760,
        ),
    ),
    PISTOL(
        "Pistol", R.raw.fire_pistol, R.raw.draw_pistol,
        listOf(
            R.raw.pistol_mag_out at 220, R.raw.pistol_mag_in at 960, R.raw.pistol_mag_seat at 1_230,
            R.raw.slide_back at 1_450, R.raw.slide_forward at 1_640,
        ),
    ),
    REVOLVER(
        "Revolver", R.raw.fire_revolver, R.raw.draw_pistol,
        listOf(R.raw.cylinder at 260, R.raw.cylinder_load at 800, R.raw.mag_seat at 1_160, R.raw.cylinder at 1_560),
    ),
    SHOTGUN(
        "Shotgun", R.raw.fire_shotgun, R.raw.draw_rifle,
        listOf(
            R.raw.shell_one at 400, R.raw.shell_two at 750, R.raw.shell_three at 1_100,
            R.raw.pump_back at 1_420, R.raw.pump_forward at 1_610,
        ),
    ),
    SNIPER(
        "Sniper rifle", R.raw.fire_sniper, R.raw.draw_rifle,
        listOf(
            R.raw.bolt_lift at 220, R.raw.bolt_back at 340, R.raw.mag_out at 560, R.raw.mag_seat at 1_240,
            R.raw.bolt_forward at 1_480, R.raw.bolt_down at 1_640,
        ),
    ),
    PROJECTOR("Projector", R.raw.pulse, R.raw.draw_rifle, listOf(R.raw.slide at 350, R.raw.slide at 1_350));

    internal val asset get() = "guns/${name.lowercase()}.glb"

    /** Sounds left in a reload that finishes at [reloadEnd], as delays from [now]. A late joiner hears only the rest. */
    internal fun reloadSounds(reloadEnd: Long, now: Long, durationMs: Long = RELOAD_MS) = reload.mapNotNull {
        val wait = reloadEnd - durationMs + it.atMs * durationMs / RELOAD_MS - now
        if (wait < -100) null else ReloadSound(wait.coerceAtLeast(0), it.sample)
    }

    companion object {
        fun saved(name: String?) = entries.firstOrNull { it.name == name } ?: RIFLE
    }
}
