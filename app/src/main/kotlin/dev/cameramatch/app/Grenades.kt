package dev.cameramatch.app

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.annotation.RawRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.cameramatch.core.GrenadeSpec
import dev.cameramatch.protocol.PlayerState
import dev.cameramatch.vision.BLAST_VIEWPORT_RADIUS
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal val GrenadeSpec.title
    get() = when (this) {
        GrenadeSpec.FRAG -> "Frag"
        GrenadeSpec.FLASH -> "Flash"
        GrenadeSpec.SMOKE -> "Smoke"
    }

internal val GrenadeSpec.note
    get() = when (this) {
        GrenadeSpec.FRAG -> "$damage damage"
        GrenadeSpec.FLASH -> "Blinds for ${effectMs / 1_000f} s"
        GrenadeSpec.SMOKE -> "Hides all for ${effectMs / 1_000} s"
    }

internal val GrenadeSpec.picture get() = "grenades/${name.lowercase()}.webp"

/** The grenade this player has in the air, or null. A kind from a newer version is not shown. */
internal val PlayerState.airborne: GrenadeSpec?
    get() = if (!hasGrenadeExplodesAtMs()) null
    else GrenadeSpec.entries.firstOrNull { "GRENADE_TYPE_${it.name}" == liveGrenade.name }

/**
 * Finds the moment at which this phone shows each grenade going off. The room clears a grenade once it is decided,
 * which can reach this phone a little before its own clock gets there, and every grenade must go off exactly once.
 */
internal class GrenadeWatch {
    class Blast(val slot: Int, val spec: GrenadeSpec)
    private class Fuse(val spec: GrenadeSpec, var explodesAt: Long, var shown: Boolean = false)

    private val fuses = sortedMapOf<Int, Fuse>()

    fun update(players: List<PlayerState>, roomNow: Long): List<Blast> {
        val live = players.filter { it.airborne != null }.associateBy { it.slot }
        val due = mutableListOf<Blast>()
        for ((slot, player) in live) {
            val fuse = fuses.getOrPut(slot) { Fuse(checkNotNull(player.airborne), player.grenadeExplodesAtMs) }
            // A pause moves the blast.
            fuse.explodesAt = player.grenadeExplodesAtMs
        }
        for ((slot, fuse) in fuses) if (!fuse.shown && (slot !in live || roomNow >= fuse.explodesAt)) {
            fuse.shown = true
            due += Blast(slot, fuse.spec)
        }
        fuses.keys.retainAll(live.keys)
        return due
    }

    fun clear() = fuses.clear()
}

/** What the screen shows of thrown grenades. Times are local elapsed milliseconds. */
@Stable
internal class GrenadeStage {
    class Blast(val spec: GrenadeSpec, val atMs: Long, val own: Boolean)

    var thrown by mutableStateOf<GrenadeSpec?>(null)
        private set
    var thrownAt by mutableLongStateOf(0L)
        private set
    var blast by mutableStateOf<Blast?>(null)
        private set

    fun toss(spec: GrenadeSpec, now: Long = SystemClock.elapsedRealtime()) {
        thrown = spec
        thrownAt = now
    }

    /** The room refused the throw, or the grenade is back after a respawn. */
    fun cancelToss() { thrown = null }

    fun explode(spec: GrenadeSpec, own: Boolean, now: Long = SystemClock.elapsedRealtime()) {
        if (own) thrown = null
        blast = Blast(spec, now, own)
    }

    /** Removes [shown] unless another blast has replaced it. */
    fun finish(shown: Blast) { if (blast === shown) blast = null }

    fun clear() {
        thrown = null
        blast = null
    }
}

/** How strongly a flash still blinds, from 1 to 0. */
internal fun flashStrength(until: Long, now: Long): Float = ((until - now) / 1_400f).coerceIn(0f, 1f)

/** Grenades in the air, blasts, smoke and blindness. It lies over the camera, gun and crosshair, below the buttons. */
@Composable
internal fun GrenadeLayer(stage: GrenadeStage, smoke: Float, flash: Float, mirrored: Boolean, reducedMotion: Boolean, centerOnly: Boolean = false) {
    val blast = stage.blast
    val moving = stage.thrown != null || blast != null || smoke > 0f
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(moving) {
        while (moving) {
            withFrameNanos { now = SystemClock.elapsedRealtime() }
            stage.blast?.let { if (now - it.atMs > BLAST_MS) stage.finish(it) }
        }
    }
    val picture = assetPicture(stage.thrown?.picture)
    if (!moving && flash <= 0f) return
    Canvas(Modifier.fillMaxSize()) {
        stage.thrown?.let { spec ->
            if (spec != GrenadeSpec.SMOKE) blastCircle((now - stage.thrownAt) / GrenadeSpec.FUSE_MS.toFloat(), centerOnly)
            if (picture != null && !reducedMotion) flight(picture, (now - stage.thrownAt) / FLIGHT_MS, mirrored)
        }
        if (smoke > 0f) smoke(smoke, if (reducedMotion) 0f else now % 600_000 / 1_000f)
        if (blast != null) burst(blast, ((now - blast.atMs) / BLAST_MS).coerceIn(0f, 1f), reducedMotion)
        // One steady fade and never a flicker. With reduced motion the screen dims instead of turning white.
        if (flash > 0f) drawRect((if (reducedMotion) Color(0xFF2B1A05) else Color.White).copy(alpha = flash))
    }
}

private const val FLIGHT_MS = 620f
private const val BLAST_MS = 750f

/** Where the opponent must still be visible, with the fuse burning down around it. */
private fun DrawScope.blastCircle(burnt: Float, centerOnly: Boolean) {
    val radius = if (centerOnly) 14.dp.toPx() else size.minDimension * BLAST_VIEWPORT_RADIUS.toFloat()
    if (centerOnly) drawCircle(AltPalette.WarmOffWhite, radius = 2.dp.toPx())
    val corner = center - Offset(radius, radius)
    drawCircle(Color.Black.copy(alpha = 0.35f), radius, style = Stroke(4.dp.toPx()))
    drawCircle(AltPalette.WarmOffWhite.copy(alpha = 0.35f), radius, style = Stroke(1.5.dp.toPx()))
    drawArc(
        AltPalette.ChampagneGold, -90f, 360f * (1f - burnt.coerceIn(0f, 1f)), false,
        corner, Size(radius * 2, radius * 2), style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round),
    )
}

private fun DrawScope.flight(picture: ImageBitmap, progress: Float, mirrored: Boolean) {
    if (progress !in 0f..1f) return
    val far = 1f - (1f - progress) * (1f - progress)
    val from = Offset(size.width * if (mirrored) 0.2f else 0.8f, size.height * 1.05f)
    val at = Offset(
        from.x + (center.x - from.x) * far,
        from.y + (center.y + size.height * 0.06f - from.y) * far - sin(progress * PI.toFloat()) * size.height * 0.2f,
    )
    val side = 104.dp.toPx() * (1f - far) + 12.dp.toPx()
    rotate(progress * if (mirrored) -640f else 640f, at) {
        drawImage(
            picture, dstOffset = IntOffset((at.x - side / 2).toInt(), (at.y - side / 2).toInt()),
            dstSize = IntSize(side.toInt(), side.toInt()), alpha = ((1f - progress) * 5f).coerceIn(0f, 1f),
        )
    }
}

private fun DrawScope.burst(blast: GrenadeStage.Blast, age: Float, still: Boolean) {
    // The thrower sees the blast where the crosshair points. For everybody else it goes off at their feet.
    val at = if (blast.own) center else Offset(center.x, size.height)
    val fade = (1f - age) * (1f - age)
    val grown = if (still) 0.8f else 0.25f + 0.75f * (1f - (1f - age) * (1f - age) * (1f - age))
    val radius = size.height * (if (blast.own) 0.55f else 0.8f) * grown
    fun glow(strength: Float, vararg colors: Pair<Float, Color>) = drawCircle(
        Brush.radialGradient(
            *colors.map { (stop, color) -> stop to color.copy(alpha = color.alpha * strength) }.toTypedArray(),
            center = at, radius = radius,
        ),
        radius, at,
    )
    when (blast.spec) {
        GrenadeSpec.FRAG -> {
            glow(fade, 0f to Color(0xFFFFF6D8), 0.25f to Color(0xFFFFC04D), 0.6f to Color(0xD9E2571B), 1f to Color(0x00401505))
            if (!still) for (spark in 0 until 18) {
                val angle = spark * 2.399f
                val reach = radius * (0.75f + 0.5f * (spark % 5) / 4f)
                val way = Offset(cos(angle), sin(angle))
                drawLine(Color(0xFFFFD27A).copy(alpha = fade), at + way * (reach * 0.72f), at + way * reach, 2.dp.toPx(), StrokeCap.Round)
            }
        }
        GrenadeSpec.FLASH -> glow(fade * if (still) 0.4f else 1f, 0f to Color.White, 0.5f to Color(0xCCFFFFFF), 1f to Color(0x00FFFFFF))
        GrenadeSpec.SMOKE -> glow(fade, 0f to SmokeGrey, 0.6f to SmokeGrey.copy(alpha = 0.7f), 1f to SmokeGrey.copy(alpha = 0f))
    }
}

private val SmokeGrey = Color(0xFFA9A7A1)

private fun DrawScope.smoke(density: Float, seconds: Float) {
    drawRect(SmokeGrey.copy(alpha = 0.985f * density))
    for (puff in 0 until 11) {
        val drift = seconds * (0.05f + 0.012f * (puff % 4)) + puff * 1.7f
        val at = Offset(
            size.width * (0.5f + 0.55f * sin(drift + puff * 2.1f)),
            size.height * (0.5f + 0.5f * cos(drift * 0.8f + puff * 1.3f)),
        )
        val radius = size.height * (0.42f + 0.07f * (puff % 5))
        val tone = if (puff % 2 == 0) Color(0xFFD2D0C9) else Color(0xFF7E7C77)
        drawCircle(Brush.radialGradient(listOf(tone.copy(alpha = 0.5f * density), tone.copy(alpha = 0f)), at, radius), radius, at)
    }
}

@Composable
internal fun GrenadeButton(spec: GrenadeSpec, left: Int, enabled: Boolean, onThrow: () -> Unit) {
    val ready = enabled && left > 0
    val toss by rememberUpdatedState(onThrow)
    Box(
        Modifier.size(54.dp).clip(TacticalActionShape)
            .background(AltPalette.HudSurface.copy(alpha = if (ready) 0.78f else 0.42f))
            .border(1.dp, if (ready) AltPalette.HudBorder else Color.Transparent, TacticalActionShape)
            .semantics {
                role = Role.Button
                contentDescription = if (left > 0) "Throw ${spec.title.lowercase()} grenade" else "No grenade left"
                if (ready) onClick { toss(); true }
            }
            .pointerInput(ready) { if (ready) detectTapGestures(onPress = { toss() }) },
        contentAlignment = Alignment.Center,
    ) {
        assetPicture(spec.picture)?.let {
            Image(it, null, Modifier.fillMaxSize().padding(8.dp).alpha(if (ready) 1f else 0.3f))
        }
    }
}

/** The sounds and vibration of grenades, loaded once for a whole match or practice. */
internal class GrenadeSounds(context: Context) {
    private val pool = SoundPool.Builder().setMaxStreams(4).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
    ).build()
    private val samples = listOf(
        R.raw.grenade_frag, R.raw.grenade_flash, R.raw.grenade_smoke, R.raw.grenade_beep, R.raw.grenade_ring, PIN,
    ).associateWith { pool.load(context, it, 1) }

    var volume = 0f

    fun toss() = play(PIN)
    fun warn() = play(R.raw.grenade_beep)
    fun ring() = play(R.raw.grenade_ring)
    fun explode(spec: GrenadeSpec) = play(
        when (spec) {
            GrenadeSpec.FRAG -> R.raw.grenade_frag
            GrenadeSpec.FLASH -> R.raw.grenade_flash
            GrenadeSpec.SMOKE -> R.raw.grenade_smoke
        },
    )

    private fun play(@RawRes sound: Int) {
        if (volume > 0f) pool.play(samples.getValue(sound), volume, volume, 1, 0, 1f)
    }

    fun release() = pool.release()

    private companion object {
        /** The click of a magazine release passes for the safety pin. */
        val PIN = dev.cameramatch.presentation.R.raw.pistol_mag_out
    }
}

@Composable
internal fun rememberGrenadeSounds(context: Context, settings: GameSettings): GrenadeSounds {
    val sounds = remember(context) { GrenadeSounds(context.applicationContext) }
    sounds.volume = settings.volume
    DisposableEffect(sounds) { onDispose { sounds.release() } }
    return sounds
}

/** Plays what a new throw, blast or flash needs, and never replays one after the screen is recreated. */
@Composable
internal fun GrenadeCues(stage: GrenadeStage, sounds: GrenadeSounds, haptics: Boolean, incoming: Boolean, flashed: Boolean) {
    val view = LocalView.current
    val blast = stage.blast
    LaunchedEffect(stage.thrownAt) { if (stage.thrown != null) sounds.toss() }
    LaunchedEffect(blast) {
        if (blast == null) return@LaunchedEffect
        sounds.explode(blast.spec)
        if (haptics && blast.spec != GrenadeSpec.SMOKE) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }
    LaunchedEffect(flashed) { if (flashed) sounds.ring() }
    LaunchedEffect(incoming) {
        var pause = 420L
        while (incoming) {
            sounds.warn()
            if (haptics) view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            delay(pause)
            pause = (pause * 7 / 10).coerceAtLeast(110)
        }
    }
}
