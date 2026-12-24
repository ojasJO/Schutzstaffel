package dev.cameramatch.presentation

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView

/** A screen-relative layer between CameraX and the HUD. All times are local elapsed milliseconds. */
@Composable
fun WeaponLayer(
    modifier: Modifier,
    mirrored: Boolean,
    reducedMotion: Boolean,
    volume: Float,
    haptics: Boolean,
    shot: Long,
    hit: Long = 0,
    damage: Long = 0,
    reloadEnd: Long = 0,
    alive: Boolean = true,
) {
    val context = LocalContext.current
    val host = LocalView.current
    val signals = Signals(shot, hit, damage, alive && reloadEnd > 0)
    // Seed from the current snapshot so reconnects and recreated surfaces do not replay old effects.
    val playback = remember { Playback(signals) }
    DisposableEffect(context) {
        val audio = Audio(context.applicationContext)
        playback.audio = audio
        onDispose {
            playback.audio = null
            audio.release()
        }
    }
    SideEffect {
        playback.update(signals) { cue ->
            playback.audio?.play(cue, volume)
            if (haptics && (cue == Cue.FIRE || cue == Cue.DAMAGE)) {
                host.performHapticFeedback(
                    if (cue == Cue.FIRE) HapticFeedbackConstants.CLOCK_TICK else HapticFeedbackConstants.LONG_PRESS
                )
            }
        }
    }
    AndroidView(
        factory = { Projector(it) },
        modifier = modifier,
        update = { projector ->
            projector.visibility = if (alive) View.VISIBLE else View.INVISIBLE
            projector.active = alive
            projector.left = mirrored
            projector.motion = !reducedMotion
            projector.reloadEnd = reloadEnd
            if (projector.shot != shot) {
                if (projector.shot != null) projector.fired = SystemClock.elapsedRealtime()
                projector.shot = shot
            }
        },
    )
}

internal enum class Cue { FIRE, HIT, DAMAGE, RELOAD }
internal data class Signals(val shot: Long, val hit: Long, val damage: Long, val reloading: Boolean)

internal class Playback(private var previous: Signals) {
    var audio: Audio? = null

    fun update(current: Signals, play: (Cue) -> Unit) {
        if (current.shot > previous.shot) play(Cue.FIRE)
        if (current.hit > previous.hit) play(Cue.HIT)
        if (current.damage > previous.damage) play(Cue.DAMAGE)
        if (current.reloading && !previous.reloading) play(Cue.RELOAD)
        previous = current
    }
}

internal class Audio(context: Context) {
    private val pool = SoundPool.Builder().setMaxStreams(5).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    ).build()
    private val samples = mapOf(
        Cue.FIRE to pool.load(context, R.raw.pulse, 1),
        Cue.HIT to pool.load(context, R.raw.confirm, 1),
        Cue.DAMAGE to pool.load(context, R.raw.impact, 1),
        Cue.RELOAD to pool.load(context, R.raw.slide, 1),
    )

    fun play(cue: Cue, volume: Float) {
        if (volume > 0f) pool.play(samples.getValue(cue), volume, volume, 1, 0, 1f)
    }

    fun release() = pool.release()
}
