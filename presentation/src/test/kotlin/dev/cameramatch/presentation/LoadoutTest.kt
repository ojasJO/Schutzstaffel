package dev.cameramatch.presentation

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoadoutTest {
    private val assets = File("src/main/assets")

    @Test fun everyChoiceSurvivesBeingSaved() {
        for (gun in Gun.entries.filter { it.customizable }) for (finish in Finish.entries) for (muzzle in Muzzle.entries) {
            for (sight in Sight.entries) {
                val loadout = Loadout(gun, finish, muzzle, sight)
                assertEquals(loadout, Loadout.restore(gun, loadout.saved()))
            }
        }
    }

    @Test fun unreadableChoicesFallBackToTheStandardParts() {
        assertEquals(Loadout(Gun.RIFLE), Loadout.restore(Gun.RIFLE, null))
        assertEquals(Loadout(Gun.RIFLE), Loadout.restore(Gun.RIFLE, ""))
        assertEquals(
            Loadout(Gun.RIFLE, Finish.GOLD, Muzzle.STANDARD, Sight.HOLO),
            Loadout.restore(Gun.RIFLE, "GOLD,FLAMETHROWER,HOLO,SOMETHING_NEWER"),
        )
        // The projector cannot be changed, whatever was saved.
        assertEquals(Loadout(Gun.PROJECTOR), Loadout.restore(Gun.PROJECTOR, "GOLD,SILENCER,SCOPE"))
    }

    @Test fun zoomDependsOnTheSightAndNeverPassesTheLimit() {
        assertEquals(Sight.SCOPE, Loadout(Gun.SNIPER).sight)
        assertTrue(Sight.entries.all { it.zoom in 1f..MAX_ZOOM })
        assertEquals(MAX_ZOOM, Sight.SCOPE.zoom)
    }

    @Test fun everyPictureModelAndSkinIsInTheApp() {
        val wanted = Gun.entries.flatMap { listOf(it.asset, it.picture) } +
            Finish.entries.mapNotNull { it.picture } +
            Muzzle.entries.flatMap { listOfNotNull(it.asset, it.picture) } +
            Sight.entries.flatMap { listOfNotNull(it.asset, it.picture) } +
            Gun.entries.filter { it.customizable }.flatMap { gun ->
                val folder = "skins/${gun.name.lowercase()}"
                Finish.entries.filter { it != Finish.FACTORY }.map { "$folder/${it.name.lowercase()}.jpg" } +
                    listOf("$folder/surface_metal.jpg", "$folder/surface_paint.jpg")
            }
        assertEquals(emptyList<String>(), wanted.filterNot { File(assets, it).isFile })
    }
}
