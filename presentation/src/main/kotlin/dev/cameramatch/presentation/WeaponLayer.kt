package dev.cameramatch.presentation

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay

/**
 * A screen-relative layer between CameraX and the HUD. All times are local elapsed milliseconds.
 * With a [showcase], which gives a turn in degrees, the gun is shown from the side instead of in the player's hand.
 * With a [range], the training room is drawn behind the gun and nothing below this layer is visible.
 */
@Composable
fun WeaponLayer(
    modifier: Modifier,
    loadout: Loadout,
    mirrored: Boolean,
    reducedMotion: Boolean,
    volume: Float,
    haptics: Boolean,
    shot: Long,
    hit: Long = 0,
    hitSound: Boolean = true,
    damage: Long = 0,
    reloadEnd: Long = 0,
    alive: Boolean = true,
    aiming: Boolean = false,
    showcase: (() -> Float)? = null,
    range: RangeScene? = null,
    reloadDurationMs: Long = RELOAD_MS,
    strongHaptics: Boolean = false,
    rendering: Boolean = true,
    homeShowcase: Boolean = false,
    prepareAudio: Boolean = true,
    onFirstFrame: ((Boolean) -> Unit)? = null,
) {
    val gun = loadout.gun
    val context = LocalContext.current
    val host = LocalView.current
    val signals = Signals(shot, hit, damage, alive)
    // Seed from the current snapshot so reconnects and recreated surfaces do not replay old effects.
    val playback = remember { Playback(signals) }
    val currentVolume by rememberUpdatedState(volume)
    val currentEnd by rememberUpdatedState(reloadEnd)
    var cycleShot by remember { mutableLongStateOf(shot) }
    LaunchedEffect(gun, shot, alive) {
        val advanced = shot > cycleShot
        cycleShot = shot
        if (alive && advanced) {
            val start = SystemClock.elapsedRealtime()
            for (sound in gun.cycle) {
                delay(start + sound.atMs - SystemClock.elapsedRealtime())
                playback.audio?.play(sound.sample, currentVolume)
            }
        }
    }
    if (prepareAudio) DisposableEffect(context, gun, loadout.fireSound) {
        val audio = Audio(context.applicationContext, gun, loadout.fireSound)
        playback.audio = audio
        audio.play(gun.draw, currentVolume)
        onDispose {
            playback.audio = null
            audio.release()
        }
    }
    SideEffect {
        playback.update(signals) { cue ->
            playback.audio?.play(
                when (cue) {
                    Cue.FIRE -> loadout.fireSound
                    Cue.HIT -> R.raw.confirm
                    Cue.DAMAGE -> R.raw.impact
                    Cue.DRAW -> gun.draw
                },
                if (cue == Cue.HIT) volume * if (hitSound) 0.45f else 0f else volume,
            )
            if (haptics) {
                val feedback = when (cue) {
                    Cue.FIRE -> HapticFeedbackConstants.CLOCK_TICK
                    Cue.DAMAGE -> HapticFeedbackConstants.LONG_PRESS
                    Cue.HIT, Cue.DRAW -> if (strongHaptics) HapticFeedbackConstants.LONG_PRESS
                        else HapticFeedbackConstants.VIRTUAL_KEY
                }
                host.performHapticFeedback(feedback)
            }
        }
    }
    // Leaving the reload, by death, reconnecting or finishing it, cancels the sounds that remain.
    LaunchedEffect(gun, alive && reloadEnd > 0, reloadDurationMs, if (gun == Gun.SHOTGUN) reloadEnd else 0L) {
        if (!alive || currentEnd <= 0) return@LaunchedEffect
        val start = SystemClock.elapsedRealtime()
        for (sound in gun.reloadSounds(currentEnd, start, reloadDurationMs)) {
            delay(start + sound.atMs - SystemClock.elapsedRealtime())
            playback.audio?.play(sound.sample, currentVolume)
        }
    }
    AndroidView(
        factory = { Projector(it, showcase != null, range != null).also { view -> view.loadout = loadout } },
        modifier = modifier,
        update = { projector ->
            projector.onFirstFrame = onFirstFrame
            projector.visibility = if (alive) View.VISIBLE else View.INVISIBLE
            projector.loadout = loadout
            projector.active = alive && rendering
            projector.left = mirrored
            projector.motion = !reducedMotion
            projector.reloadEnd = reloadEnd
            projector.reloadDurationMs = reloadDurationMs
            projector.aiming = aiming && alive
            projector.turn = showcase?.invoke() ?: 0f
            projector.homeShowcase = homeShowcase
            projector.range = range
            if (projector.shot != shot) {
                if (projector.shot != null) projector.fired = SystemClock.elapsedRealtime()
                projector.shot = shot
            }
        },
    )
}

internal enum class Cue { FIRE, HIT, DAMAGE, DRAW }
internal data class Signals(val shot: Long, val hit: Long, val damage: Long, val alive: Boolean)

internal class Playback(private var previous: Signals) {
    var audio: Audio? = null

    fun update(current: Signals, play: (Cue) -> Unit) {
        if (current.shot > previous.shot) play(Cue.FIRE)
        if (current.hit > previous.hit) play(Cue.HIT)
        if (current.damage > previous.damage) play(Cue.DAMAGE)
        if (current.alive && !previous.alive) play(Cue.DRAW)
        previous = current
    }
}

internal class Audio(context: Context, gun: Gun, fire: Int) {
    private val pool = SoundPool.Builder().setMaxStreams(8).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    ).build()
    private val loaded = mutableSetOf<Int>()
    private val drawSample = gun.draw
    private var waitingDraw = 0f
    private val samples: Map<Int, Int>

    init {
        val sounds = listOf(fire, gun.draw, R.raw.confirm, R.raw.impact) + (gun.reload + gun.cycle).map { it.sample }
        samples = sounds.distinct().associateWith { pool.load(context, it, 1) }
        pool.setOnLoadCompleteListener { _, id, status ->
            if (status == 0) loaded += id
            // The gun appears while its sounds load. Play the draw sound late, but never a late shot.
            if (id == samples[drawSample]) {
                if (waitingDraw > 0f) play(drawSample, waitingDraw)
                waitingDraw = 0f
            }
        }
    }

    fun play(sample: Int, volume: Float) {
        val id = samples.getValue(sample)
        if (id !in loaded) {
            if (sample == drawSample) waitingDraw = volume
        } else if (volume > 0f) pool.play(id, volume, volume, 1, 0, 1f)
    }

    fun release() = pool.release()
}
