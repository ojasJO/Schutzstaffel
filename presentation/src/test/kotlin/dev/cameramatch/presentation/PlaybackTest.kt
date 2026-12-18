package dev.cameramatch.presentation

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackTest {
    private val start = Signals(4, 8, 0, false)
    private val cues = mutableListOf<Cue>()

    @Test fun aShotCanMissAndConfirmationIsIndependent() {
        val player = Playback(start)
        val shot = start.copy(shot = 5)
        player.update(shot, cues::add)
        player.update(shot, cues::add)
        assertEquals(listOf(Cue.FIRE), cues)
        player.update(shot.copy(hit = 9), cues::add)
        player.update(shot.copy(hit = 0, damage = 10), cues::add)
        assertEquals(listOf(Cue.FIRE, Cue.HIT, Cue.DAMAGE), cues)
    }

    @Test fun recoveryDoesNotReplayDamageOrReload() {
        val restored = Signals(20, 0, 15, true)
        val playback = Playback(restored)
        playback.update(restored, cues::add)
        playback.update(restored.copy(reloading = false), cues::add)
        playback.update(restored, cues::add)
        playback.update(restored, cues::add)
        assertEquals(listOf(Cue.RELOAD), cues)
    }
}
