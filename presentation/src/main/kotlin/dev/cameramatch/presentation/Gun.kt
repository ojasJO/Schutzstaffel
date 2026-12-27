package dev.cameramatch.presentation

/** The length of every reload clip. The clip and its sounds are stretched to the gun's own reload time. */
internal const val RELOAD_MS = 2_000L

/** The length of every fire clip. A faster gun starts the next one early. */
internal const val FIRE_MS = 180L

internal class ReloadSound(val atMs: Long, val sample: Int)

private infix fun Int.at(ms: Long) = ReloadSound(ms, this)

private val magazineReload = listOf(
    R.raw.mag_out at 240, R.raw.mag_in at 860, R.raw.mag_seat at 1_120, R.raw.charge_back at 1_370,
    R.raw.charge_forward at 1_570,
)

/**
 * The looks and sounds of a gun. Its damage, fire rate, magazine and reload time are in WeaponSpec under the same name.
 * Sound times follow the reload clips in presentation/tools/import_guns.py. The names are saved in the player's settings.
 * [pitch] speeds up the shot sound slightly where two guns share one recording.
 */
enum class Gun(
    val title: String,
    internal val fire: Int,
    internal val draw: Int,
    internal val reload: List<ReloadSound>,
    internal val pitch: Float = 1f,
) {
    RIFLE("Rifle", R.raw.fire_rifle, R.raw.draw_rifle, magazineReload),
    CARBINE("Carbine", R.raw.fire_rifle, R.raw.draw_rifle, magazineReload, pitch = 1.14f),
    SMG("SMG", R.raw.fire_smg, R.raw.draw_rifle, magazineReload),
    PISTOL(
        "Pistol", R.raw.fire_pistol, R.raw.draw_pistol,
        listOf(
            R.raw.pistol_mag_out at 240, R.raw.pistol_mag_in at 900, R.raw.pistol_mag_seat at 1_120,
            R.raw.slide_back at 1_380, R.raw.slide_forward at 1_570,
        ),
    ),
    REVOLVER(
        "Revolver", R.raw.fire_revolver, R.raw.draw_pistol,
        listOf(R.raw.cylinder at 230, R.raw.cylinder_load at 940, R.raw.mag_seat at 1_080, R.raw.cylinder at 1_480),
    ),
    SHOTGUN(
        "Shotgun", R.raw.fire_shotgun, R.raw.draw_rifle,
        listOf(
            R.raw.shell_one at 460, R.raw.shell_two at 800, R.raw.shell_three at 1_140,
            R.raw.pump_back at 1_390, R.raw.pump_forward at 1_570,
        ),
    ),
    SNIPER(
        "Sniper rifle", R.raw.fire_sniper, R.raw.draw_rifle,
        listOf(
            R.raw.bolt_lift at 100, R.raw.bolt_back at 200, R.raw.mag_out at 340, R.raw.mag_seat at 1_120,
            R.raw.bolt_forward at 1_320, R.raw.bolt_down at 1_500,
        ),
    ),
    PROJECTOR("Projector", R.raw.pulse, R.raw.draw_rifle, listOf(R.raw.slide at 350, R.raw.slide at 1_350));

    /** The projector is one sealed device without finishes or attachments. */
    val customizable get() = this != PROJECTOR

    internal val asset get() = "guns/${name.lowercase()}.glb"
    val picture get() = "guns/${name.lowercase()}.webp"

    /** Sounds left in a reload that finishes at [reloadEnd], as delays from [now]. A late joiner hears only the rest. */
    internal fun reloadSounds(reloadEnd: Long, now: Long, durationMs: Long = RELOAD_MS) = reload.mapNotNull {
        val wait = reloadEnd - durationMs + it.atMs * durationMs / RELOAD_MS - now
        if (wait < -100) null else ReloadSound(wait.coerceAtLeast(0), it.sample)
    }

    companion object {
        fun saved(name: String?) = entries.firstOrNull { it.name == name } ?: RIFLE
    }
}
