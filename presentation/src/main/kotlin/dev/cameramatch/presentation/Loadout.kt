package dev.cameramatch.presentation

/** A painted finish. The files are made by presentation/tools/make_skins.py. */
enum class Finish(val title: String, internal val metal: Boolean = false) {
    FACTORY("Factory"),
    GOLD("Gilded", metal = true),
    EMBER("Ember"),
    BENGAL("Bengal"),
    SIGNAL("Signal"),
    NIGHTDRIVE("Night drive"),
    BLOOM("Heat bloom", metal = true),
    DAMASCUS("Damascus", metal = true),
    WHITEOUT("Whiteout"),
    THICKET("Thicket");

    /** A small picture of the pattern, or null for the gun's own surface. */
    val picture get() = if (this == FACTORY) null else "skins/${name.lowercase()}.jpg"
}

enum class Muzzle(val title: String, internal val asset: String?) {
    STANDARD("No attachment", null),
    SILENCER("Silencer", "attachments/suppressor.glb"),
    COMPENSATOR("Compensator", "attachments/compensator.glb");

    val picture get() = asset?.replace(".glb", ".webp")
}

/** Every gun gets the same zoom from the same sight, so no gun sees further than another. */
enum class Sight(val title: String, val zoom: Float, internal val asset: String?) {
    IRON("Iron sights", 1.5f, null),
    RED_DOT("Red dot", 1.5f, "attachments/red_dot.glb"),
    HOLO("Holographic", 1.5f, "attachments/holo.glb"),
    SCOPE("3x scope", MAX_ZOOM, "attachments/prism_3x.glb");

    val picture get() = asset?.replace(".glb", ".webp")
}

/** Parts supported by each in-game model. A one-item list represents fixed equipment. */
val Gun.availableSights: List<Sight>
    get() = when (this) {
        Gun.SNIPER -> listOf(Sight.SCOPE)
        Gun.REVOLVER -> listOf(Sight.IRON)
        Gun.PISTOL, Gun.SHOTGUN -> listOf(Sight.IRON, Sight.RED_DOT)
        Gun.RIFLE, Gun.CARBINE, Gun.SMG -> listOf(Sight.IRON, Sight.RED_DOT, Sight.HOLO, Sight.SCOPE)
    }

val Gun.availableMuzzles: List<Muzzle>
    get() = when (this) {
        Gun.SHOTGUN -> listOf(Muzzle.STANDARD)
        else -> Muzzle.entries
    }

const val MAX_ZOOM = 3f

/** How the player set up one gun. It changes looks, sound and zoom, but never the gun's damage, fire rate or reload. */
data class Loadout(
    val gun: Gun = Gun.RIFLE,
    val finish: Finish = Finish.FACTORY,
    val muzzle: Muzzle = Muzzle.STANDARD,
    val sight: Sight = standardSight(gun),
) {
    fun withSupportedParts(): Loadout = copy(
        muzzle = muzzle.takeIf { it in gun.availableMuzzles } ?: Muzzle.STANDARD,
        sight = sight.takeIf { it in gun.availableSights } ?: standardSight(gun),
    )

    /** The choices without the gun, which is the key they are saved under. */
    fun saved() = "${finish.name},${muzzle.name},${sight.name}"

    internal val fireSound: Int
        get() = if (muzzle != Muzzle.SILENCER) gun.fire else when (gun) {
            Gun.RIFLE -> R.raw.fire_suppressed_rifle
            Gun.CARBINE -> R.raw.fire_suppressed_carbine
            Gun.SMG -> R.raw.fire_suppressed_smg
            Gun.PISTOL -> R.raw.fire_silenced
            Gun.REVOLVER -> R.raw.fire_suppressed_revolver
            Gun.SHOTGUN -> gun.fire
            Gun.SNIPER -> R.raw.fire_suppressed_sniper
        }

    companion object {
        private fun standardSight(gun: Gun) = if (gun == Gun.SNIPER) Sight.SCOPE else Sight.IRON

        /** Unknown names, for example from a newer version, fall back to the gun's standard parts. */
        fun restore(gun: Gun, saved: String?): Loadout {
            val standard = Loadout(gun)
            val names = saved.orEmpty().split(',')
            return Loadout(
                gun,
                Finish.entries.firstOrNull { it.name == names.getOrNull(0) } ?: standard.finish,
                Muzzle.entries.firstOrNull { it.name == names.getOrNull(1) } ?: standard.muzzle,
                Sight.entries.firstOrNull { it.name == names.getOrNull(2) } ?: standard.sight,
            ).withSupportedParts()
        }
    }
}
