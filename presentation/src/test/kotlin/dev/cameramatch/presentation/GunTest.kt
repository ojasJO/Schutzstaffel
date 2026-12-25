package dev.cameramatch.presentation

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GunTest {
    @Test fun reloadSoundsFollowTheAuthoritysDeadline() {
        for (gun in Gun.entries) {
            assertEquals(gun.reload.map { it.atMs }, gun.reload.map { it.atMs }.sorted())
            assertTrue(gun.reload.all { it.atMs in 0 until RELOAD_MS })
            // The reload finishes at 12,000, so it began at 10,000. The snapshot arrived 60 ms later.
            assertEquals(gun.reload.map { it.atMs - 60 }, gun.reloadSounds(12_000, 10_060).map { it.atMs })
        }
    }

    @Test fun joiningDuringAReloadSkipsSoundsThatHavePassed() {
        val late = Gun.PISTOL.reloadSounds(12_000, 11_400)
        assertEquals(listOf(50L, 240L), late.map { it.atMs })
        assertEquals(Gun.PISTOL.reload.takeLast(2).map { it.sample }, late.map { it.sample })
        assertTrue(Gun.PISTOL.reloadSounds(12_000, 12_000).isEmpty())
    }

    @Test fun anUnknownSavedGunFallsBackToTheRifle() {
        assertEquals(Gun.SHOTGUN, Gun.saved("SHOTGUN"))
        assertEquals(Gun.RIFLE, Gun.saved("LASER"))
        assertEquals(Gun.RIFLE, Gun.saved(null))
    }

    @Test fun everyModelHasTheClipsAndLengthsTheRendererUses() {
        for (gun in Gun.entries) {
            val bytes = File("src/main/assets/${gun.asset}").readBytes()
            val size = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(12)
            val json = String(bytes, 20, size)
            val lengths = clipLengths(json)
            assertEquals("${gun.name} clips", setOf("Idle", "Fire", "Reload"), lengths.keys)
            assertEquals(gun.name, 2f, lengths.getValue("Idle"), 0.001f)
            assertEquals(gun.name, RELOAD_MS / 1000f, lengths.getValue("Reload"), 0.001f)
            assertTrue(gun.name, lengths.getValue("Fire") <= FIRE_MS / 1000f)
        }
    }

    /** Longest input time of each clip. The generators write compact JSON, so matching text is enough here. */
    private fun clipLengths(json: String): Map<String, Float> {
        val accessors = objects(json.substringAfter("\"accessors\":["))
        return objects(json.substringAfter("\"animations\":[")).associate { clip ->
            val name = Regex("\"name\":\"(\\w+)\"").find(clip)!!.groupValues[1]
            name to Regex("\"input\":(\\d+)").findAll(clip).maxOf { input ->
                Regex("\"max\":\\[([^]]+)]").find(accessors[input.groupValues[1].toInt()])!!.groupValues[1].toFloat()
            }
        }
    }

    private fun objects(array: String): List<String> {
        val found = mutableListOf<String>()
        var depth = 0
        var start = 0
        for ((i, c) in array.withIndex()) when (c) {
            '{' -> if (depth++ == 0) start = i
            '}' -> if (--depth == 0) found += array.substring(start, i + 1)
            ']' -> if (depth == 0) return found
        }
        return found
    }
}
