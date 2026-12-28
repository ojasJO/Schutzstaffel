package dev.cameramatch.app

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.annotation.RawRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner

internal enum class MusicCue(@RawRes val resource: Int, val loops: Boolean = true) {
    HOME(R.raw.music_home),
    LOBBY(R.raw.music_lobby),
    LOADING(R.raw.music_loading, loops = false),
    CREDITS(R.raw.music_credits),
}

@Composable
internal fun MenuSoundtrack(context: Context, cue: MusicCue?, volume: Float) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val foreground = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val player = remember(context) { SoundtrackPlayer(context.applicationContext) }
    DisposableEffect(player) { onDispose { player.close() } }
    SideEffect { player.volume = volume }
    LaunchedEffect(player, cue, foreground, volume > 0f) {
        if (!foreground || volume == 0f) {
            player.close()
            return@LaunchedEffect
        }
        player.transitionTo(cue)
        val start = withFrameNanos { it }
        while (true) {
            val progress = ((withFrameNanos { it } - start) / 1_200_000_000f).coerceAtMost(1f)
            player.fade(progress)
            if (progress >= 1f) break
        }
    }
}

private class SoundtrackPlayer(private val context: Context) {
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_GAME)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private var cue: MusicCue? = null
    private var incoming: MediaPlayer? = null
    private var outgoing: MediaPlayer? = null
    private var incomingLevel = 0f
    private var outgoingLevel = 0f
    private var outgoingStart = 0f
    var volume = 0f
        set(value) {
            field = value.coerceIn(0f, 1f)
            applyVolume()
        }

    fun transitionTo(next: MusicCue?) {
        if (next == cue) return
        if (incoming != null) {
            outgoing?.release()
            outgoing = incoming
            outgoingLevel = incomingLevel
        }
        outgoingStart = outgoingLevel
        incomingLevel = 0f
        cue = next
        incoming = next?.let {
            MediaPlayer.create(context, it.resource, attributes, 0)?.apply {
                isLooping = it.loops
                setVolume(0f, 0f)
                start()
            }
        }
    }

    fun fade(progress: Float) {
        incomingLevel = progress
        outgoingLevel = outgoingStart * (1f - progress)
        applyVolume()
        if (progress >= 1f) {
            outgoing?.release()
            outgoing = null
        }
    }

    private fun applyVolume() {
        val inGain = incomingLevel * volume
        val outGain = outgoingLevel * volume
        incoming?.setVolume(inGain, inGain)
        outgoing?.setVolume(outGain, outGain)
    }

    fun close() {
        cue = null
        incoming?.release()
        outgoing?.release()
        incoming = null
        outgoing = null
        incomingLevel = 0f
        outgoingLevel = 0f
    }
}
