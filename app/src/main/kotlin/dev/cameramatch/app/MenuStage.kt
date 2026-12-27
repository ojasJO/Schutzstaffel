package dev.cameramatch.app

import android.content.Context
import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import dev.cameramatch.presentation.Finish
import dev.cameramatch.presentation.WeaponLayer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private val Settle = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

/** Where the gun stands, as fractions of the screen. The gun glides from one place to the next. */
private class Place(val x: Float, val y: Float, val scale: Float, val ring: Float)

private val WideHome = Place(0.705f, 0.47f, 0.76f, 0.285f)
private val WideLoadout = Place(0.5f, 0.385f, 0.82f, 0.29f)
private val TallHome = Place(0.5f, 0.45f, 1f, 0.40f)
private val TallLoadout = Place(0.5f, 0.32f, 1f, 0.40f)

/**
 * The home screen and the loadout share one stage with the player's gun, so the gun stays in view between them.
 * Dragging turns the gun.
 */
@Composable
internal fun MenuStage(
    context: Context,
    loadoutOpen: Boolean,
    onLoadout: () -> Unit,
    onHome: () -> Unit,
    onPlay: () -> Unit,
    onPractice: () -> Unit,
    onGuide: () -> Unit,
    onSettings: () -> Unit,
) {
    val settings = gameSettings(context)
    val still = settings.reducedMotion
    val scope = rememberCoroutineScope()
    val turn = remember { Animatable(0f) }
    val entry = remember { Animatable(0f) }
    var shot by remember { mutableLongStateOf(0L) }
    var reloadEnd by remember(settings.gun) { mutableLongStateOf(0L) }
    LaunchedEffect(settings.loaded) {
        if (settings.loaded) entry.animateTo(1f, if (still) snap() else tween(1_100, easing = Settle))
    }
    LaunchedEffect(loadoutOpen) { if (!loadoutOpen) turn.animateTo(0f, spring(stiffness = 120f)) }
    LaunchedEffect(reloadEnd) {
        if (reloadEnd > 0) {
            delay(reloadEnd - SystemClock.elapsedRealtime())
            reloadEnd = 0
        }
    }
    val open = animateFloatAsState(
        if (loadoutOpen) 1f else 0f, if (still) snap() else spring(dampingRatio = 0.92f, stiffness = 190f), label = "stage",
    )
    AltRealityTheme {
        BoxWithConstraints(
            Modifier.fillMaxSize().background(StageBlack).pointerInput(still) {
                val speed = VelocityTracker()
                val perPixel = 220f / size.width.coerceAtLeast(1)
                detectHorizontalDragGestures(
                    onDragStart = { speed.resetTracking() },
                    onDragEnd = {
                        val fling = speed.calculateVelocity().x * perPixel
                        scope.launch {
                            if (!still) turn.animateDecay(fling, exponentialDecay(frictionMultiplier = 1.6f))
                            if (abs(turn.value) > 360f) turn.snapTo(turn.value % 360f)
                        }
                    },
                ) { change, amount ->
                    speed.addPointerInputChange(change)
                    change.consume()
                    scope.launch { turn.snapTo(turn.value + amount * perPixel) }
                }
            },
        ) {
            val wide = maxWidth >= 600.dp && maxWidth > maxHeight
            val home = if (wide) WideHome else TallHome
            val loadout = if (wide) WideLoadout else TallLoadout
            StageBackdrop(home, loadout, wide, open, entry.asState(), turn.asState())
            if (settings.loaded) WeaponLayer(
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    val place = open.value
                    val scale = lerp(home.scale, loadout.scale, place)
                    scaleX = scale
                    scaleY = scale
                    translationX = (lerp(home.x, loadout.x, place) - 0.5f) * size.width
                    translationY = (lerp(home.y, loadout.y, place) - 0.5f) * size.height
                },
                loadout = settings.loadout,
                mirrored = false,
                reducedMotion = still,
                volume = if (loadoutOpen) settings.volume else 0f,
                haptics = settings.haptics && loadoutOpen,
                strongHaptics = settings.strongHaptics,
                shot = shot,
                reloadEnd = reloadEnd,
                reloadDurationMs = settings.gun.spec.reloadMs,
                showcase = { turn.value },
            )
            val shift = if (still) 0 else 1
            AnimatedVisibility(
                !loadoutOpen,
                enter = fadeIn(tween(260)) + slideInHorizontally(tween(420, easing = Settle)) { -it / 14 * shift },
                exit = fadeOut(tween(140)) + slideOutHorizontally(tween(220)) { -it / 14 * shift },
            ) {
                val large = LocalDensity.current.fontScale > 1.3f
                HomeControls(
                    settings, wide, large, home, entry.asState(), onLoadout, onPlay, onPractice, onGuide, onSettings,
                )
            }
            AnimatedVisibility(
                loadoutOpen,
                enter = fadeIn(tween(260, delayMillis = 60)) + slideInVertically(tween(460, easing = Settle)) { it / 10 * shift },
                exit = fadeOut(tween(140)) + slideOutVertically(tween(220)) { it / 10 * shift },
            ) {
                LoadoutControls(
                    settings = settings,
                    busy = reloadEnd > 0,
                    onChange = { scope.launch { saveLoadout(context, it) } },
                    onShot = { shot++ },
                    onReload = { reloadEnd = SystemClock.elapsedRealtime() + settings.gun.spec.reloadMs },
                    onBack = onHome,
                )
            }
        }
    }
}

@Composable
private fun HomeControls(
    settings: GameSettings,
    wide: Boolean,
    large: Boolean,
    place: Place,
    entry: State<Float>,
    onLoadout: () -> Unit,
    onPlay: () -> Unit,
    onPractice: () -> Unit,
    onGuide: () -> Unit,
    onSettings: () -> Unit,
) {
    /** Lets a part of the page arrive a little after the part before it. */
    fun Modifier.arrive(order: Int) = graphicsLayer {
        val progress = ((entry.value * 1.6f - order * 0.12f) / 0.9f).coerceIn(0f, 1f)
        alpha = progress
        translationY = (1 - progress) * 26.dp.toPx()
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val middle = maxWidth * place.x
        val height = maxHeight
        if (wide) {
            Column(Modifier.align(Alignment.Center).offset(x = middle - maxWidth / 2, y = height * 0.36f).arrive(3)) {
                GunLabel(settings, onLoadout)
            }
        }
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = if (wide) 36.dp else 24.dp, vertical = 14.dp)) {
            Row(Modifier.align(Alignment.TopEnd).arrive(3)) {
                QuietButton(stringResource(R.string.how_to_play), onGuide)
                QuietButton(stringResource(R.string.settings), onSettings)
            }
            Column(
                Modifier.align(Alignment.TopStart).padding(top = if (wide) (height * 0.12f).coerceAtMost(72.dp) else 52.dp),
            ) {
                val title = when {
                    large -> 44.sp
                    wide && height < 340.dp -> 52.sp
                    else -> 62.sp
                }
                Text(
                    stringResource(R.string.app_name).replace(' ', '\n'),
                    style = MaterialTheme.typography.displayLarge.copy(
                        fontSize = title, lineHeight = title * 0.94f, letterSpacing = (-2).sp, fontWeight = FontWeight.Bold,
                    ),
                    color = AltPalette.WarmOffWhite,
                    modifier = Modifier.semantics { heading() }.arrive(0),
                )
                Text(
                    stringResource(R.string.game_tagline),
                    style = MaterialTheme.typography.bodyLarge,
                    color = StageMuted,
                    modifier = Modifier.padding(top = 10.dp).arrive(1),
                )
            }
            if (wide) {
                Row(
                    Modifier.align(Alignment.BottomStart).padding(bottom = 10.dp).arrive(2),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    StageButton(stringResource(R.string.play_together), Modifier.widthIn(min = 216.dp), main = true, onPlay)
                    StageButton(stringResource(R.string.range), Modifier.widthIn(min = 112.dp), main = false, onPractice)
                }
            } else {
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().arrive(2),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    GunLabel(settings, onLoadout)
                    StageButton(stringResource(R.string.play_together), Modifier.fillMaxWidth(), main = true, onPlay)
                    StageButton(stringResource(R.string.range), Modifier.fillMaxWidth(), main = false, onPractice)
                }
            }
        }
    }
}

@Composable
private fun GunLabel(settings: GameSettings, onLoadout: () -> Unit) {
    val loadout = settings.loadout
    val finish = loadout.finish.takeIf { it != Finish.FACTORY }
    Row(
        Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onLoadout).padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            listOfNotNull(loadout.gun.title, finish?.title).joinToString("  "),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = AltPalette.WarmOffWhite,
        )
        Text(
            stringResource(R.string.customise),
            style = MaterialTheme.typography.titleMedium,
            color = AltPalette.ChampagneGold,
        )
    }
}

@Composable
private fun QuietButton(text: String, onClick: () -> Unit) {
    TextButton(onClick, Modifier.heightIn(min = 48.dp)) {
        Text(text, style = MaterialTheme.typography.titleMedium, color = StageMuted)
    }
}

/** A menu button that gives slightly under the finger. */
@Composable
internal fun StageButton(text: String, modifier: Modifier = Modifier, main: Boolean, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val scale = animateFloatAsState(if (pressed) 0.965f else 1f, spring(stiffness = 900f), label = "press")
    val shape = CutCornerShape(topEnd = 12.dp, bottomStart = 12.dp)
    Box(
        modifier
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .height(62.dp)
            .clip(shape)
            .then(
                if (main) Modifier.background(Brush.verticalGradient(listOf(Color(0xFFDDC083), AltPalette.ChampagneGold)))
                else Modifier.background(StageBlack.copy(alpha = 0.6f)).border(1.5.dp, Color(0xFF57524A), shape)
            )
            .clickable(touch, ripple(), role = Role.Button, onClick = onClick)
            .padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleLarge.copy(fontSize = if (main) 21.sp else 17.sp, fontWeight = FontWeight.Bold),
            color = if (main) AltPalette.SoftBlack else AltPalette.WarmOffWhite,
            textAlign = TextAlign.Center,
            maxLines = 1,
        )
    }
}

/** A dark wall with a lit panel and a sight around the gun. The sight closes in when the page opens. */
@Composable
private fun StageBackdrop(
    home: Place, loadout: Place, wide: Boolean, open: State<Float>, entry: State<Float>, turn: State<Float>,
) {
    Canvas(Modifier.fillMaxSize()) {
        val place = open.value
        val arrived = entry.value
        val focus = Offset(lerp(home.x, loadout.x, place) * size.width, lerp(home.y, loadout.y, place) * size.height)
        if (wide) {
            val panel = Path().apply {
                moveTo(lerp(0.497f, -0.10f, place) * size.width, 0f)
                lineTo(size.width, 0f)
                lineTo(size.width, size.height)
                lineTo(lerp(0.345f, -0.25f, place) * size.width, size.height)
                close()
            }
            drawPath(panel, StagePanel)
        } else drawRect(StagePanel)
        val reach = size.minDimension * 0.95f
        drawCircle(
            Brush.radialGradient(
                listOf(Color(0xFF3A3227).copy(alpha = 0.85f * arrived), Color.Transparent), center = focus, radius = reach,
            ),
            reach, focus,
        )
        val radius = size.minDimension * lerp(home.ring, loadout.ring, place) * (1.28f - 0.28f * arrived)
        ring(focus, radius, arrived * lerp(1f, 0.34f, place), turn.value * 0.12f)
    }
}

private fun DrawScope.ring(center: Offset, radius: Float, visible: Float, turned: Float) {
    val color = AltPalette.ChampagneGold.copy(alpha = 0.78f * visible)
    val corner = center - Offset(radius, radius)
    val stroke = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round)
    for (quarter in 0..3) drawArc(color, 12f + 90f * quarter + turned, 66f, false, corner, Size(radius * 2, radius * 2), style = stroke)
    val inside = radius * 0.80f
    val outside = radius * 1.12f
    for ((x, y) in listOf(1f to 0f, -1f to 0f, 0f to 1f, 0f to -1f)) {
        val to = Offset(x, y)
        drawLine(
            AltPalette.ChampagneGold.copy(alpha = visible), center + to * inside, center + to * outside,
            2.5.dp.toPx(), StrokeCap.Round,
        )
    }
}

internal val StageBlack = Color(0xFF0B0A09)
internal val StagePanel = Color(0xFF171613)
internal val StageMuted = Color(0xFFCFC7B8)
