package dev.cameramatch.app

import android.content.Context
import android.os.SystemClock
import android.view.SoundEffectConstants
import android.graphics.Typeface
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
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
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import dev.cameramatch.presentation.Finish
import dev.cameramatch.presentation.WeaponLayer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import java.util.Locale

private val Settle = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

/** Where the gun stands, as fractions of the screen. The gun glides from one place to the next. */
private class Place(val x: Float, val y: Float, val scale: Float, val ring: Float)

private val WideHome = Place(0.735f, 0.44f, 0.67f, 0.285f)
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
    settings: GameSettings,
    visible: Boolean,
    loadoutOpen: Boolean,
    onLoadout: () -> Unit,
    onHome: () -> Unit,
    onPlay: () -> Unit,
    onPractice: () -> Unit,
    onGuide: () -> Unit,
    onSettings: () -> Unit,
) {
    val still = settings.reducedMotion
    val scope = rememberCoroutineScope()
    val turn = remember { Animatable(0f) }
    val reveal = remember { Animatable(0f) }
    var mountWeapon by remember { mutableStateOf(false) }
    var startupComplete by remember { mutableStateOf(false) }
    var weaponFrameReady by remember { mutableStateOf(false) }
    LaunchedEffect(still) {
        if (startupComplete) return@LaunchedEffect
        snapshotFlow { weaponFrameReady }.first { it }
        if (!still) {
            // The first buffer is visible. Give the home UI a frame to lay out behind the reticle.
            withFrameNanos { }
            reveal.animateTo(1f, tween(420, easing = LinearEasing))
        }
        startupComplete = true
    }
    LaunchedEffect(settings.loaded, visible) {
        if (settings.loaded && visible && !mountWeapon) {
            withFrameNanos { }
            mountWeapon = true
        }
    }
    var shot by remember { mutableLongStateOf(0L) }
    var reloadEnd by remember(settings.gun) { mutableLongStateOf(0L) }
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
            Modifier.fillMaxSize().graphicsLayer { alpha = if (visible) 1f else 0f }
                .background(StageBlack).pointerInput(still, visible, startupComplete) {
                if (!visible || !startupComplete) return@pointerInput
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
            if (visible) StageBackdrop(home, loadout, wide, open, turn.asState())
            if (mountWeapon) WeaponLayer(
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
                reducedMotion = still || !startupComplete,
                volume = if (loadoutOpen) settings.volume else 0f,
                haptics = settings.haptics && loadoutOpen,
                strongHaptics = settings.strongHaptics,
                shot = shot,
                reloadEnd = reloadEnd,
                reloadDurationMs = settings.gun.spec.reloadMs,
                showcase = { turn.value },
                rendering = visible,
                homeShowcase = !loadoutOpen,
                prepareAudio = loadoutOpen,
                onFirstFrame = { if (it) weaponFrameReady = true },
            )
            if (!visible) return@BoxWithConstraints
            val shift = if (still) 0 else 1
            if (weaponFrameReady) AnimatedVisibility(
                !loadoutOpen,
                enter = fadeIn(tween(if (still) 0 else 180)) + slideInHorizontally(tween(420, easing = Settle)) { -it / 14 * shift },
                exit = fadeOut(tween(140)) + slideOutHorizontally(tween(220)) { -it / 14 * shift },
            ) {
                val large = LocalDensity.current.fontScale > 1.3f
                HomeControls(
                    settings, wide, large, onLoadout, onPlay, onPractice, onGuide, onSettings,
                )
            }
            AnimatedVisibility(
                startupComplete && loadoutOpen,
                enter = fadeIn(tween(260, delayMillis = 60)) + slideInVertically(tween(460, easing = Settle)) { it / 10 * shift },
                exit = fadeOut(tween(140)) + slideOutVertically(tween(220)) { it / 10 * shift },
            ) {
                LoadoutControls(
                    settings = settings,
                    busy = reloadEnd > 0,
                    onChange = { scope.launch { saveLoadout(context, it) } },
                    onGrenade = { scope.launch { saveGrenade(context, it) } },
                    onShot = { shot++ },
                    onReload = { reloadEnd = SystemClock.elapsedRealtime() + settings.gun.spec.reloadMs },
                    onBack = onHome,
                )
            }
            if (!startupComplete) WeaponStartup(reveal.asState())
        }
    }
}

@Composable
private fun WeaponStartup(progress: State<Float>) {
    Canvas(
        Modifier.fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            },
    ) {
        val time = progress.value
        val lock = (time / 0.44f).coerceIn(0f, 1f)
        val expand = ((time - 0.44f) / 0.56f).coerceIn(0f, 1f)
        val contraction = lock * lock * (3f - 2f * lock)
        val reveal = expand * expand * (3f - 2f * expand)
        val opacity = 1f - reveal
        drawRect(StageBlack.copy(alpha = opacity))

        val angle = lerp(-36f, 0f, contraction) + 16f * reveal
        val radius = size.minDimension * (lerp(0.19f, 0.13f, contraction) + 0.19f * reveal)
        val topLeft = center - Offset(radius, radius)
        val diameter = Size(radius * 2f, radius * 2f)
        val stroke = Stroke(1.25.dp.toPx())
        val ink = StageGold.copy(alpha = opacity)
        repeat(4) { index ->
            val rotation = angle + index * 90f
            drawArc(ink, rotation + 14f, 62f, false, topLeft, diameter, style = stroke)
            val radians = Math.toRadians(rotation.toDouble())
            val direction = Offset(kotlin.math.cos(radians).toFloat(), kotlin.math.sin(radians).toFloat())
            drawLine(ink, center + direction * (radius * 0.84f),
                center + direction * (radius * 1.12f), stroke.width)
        }
    }
}

private val StageWordmark = FontFamily(Typeface.create("sans-serif-condensed", Typeface.BOLD))
private val StageGold = Color(0xFFC3A66D)
private val StageLine = Color(0xFF57554B)

@Composable
private fun HomeControls(
    settings: GameSettings,
    wide: Boolean,
    large: Boolean,
    onLoadout: () -> Unit,
    onPlay: () -> Unit,
    onPractice: () -> Unit,
    onGuide: () -> Unit,
    onSettings: () -> Unit,
) {
    val view = LocalView.current
    val activate: (() -> Unit) -> Unit = { action ->
        view.playSoundEffect(SoundEffectConstants.CLICK)
        action()
    }
    BoxWithConstraints(
        Modifier.fillMaxSize().safeDrawingPadding()
            .padding(horizontal = if (wide) 34.dp else 22.dp, vertical = 16.dp),
    ) {
        val compact = maxHeight < 320.dp
        val brand: @Composable () -> Unit = {
            Column {
                BasicText(
                    stringResource(R.string.app_name),
                    style = MaterialTheme.typography.displayLarge.copy(
                        fontFamily = StageWordmark,
                        fontSize = if (large || compact) 44.sp else 56.sp,
                        lineHeight = androidx.compose.ui.unit.TextUnit.Unspecified,
                        letterSpacing = (-0.5).sp,
                        fontWeight = FontWeight.Black,
                        color = AltPalette.WarmOffWhite,
                    ),
                    autoSize = TextAutoSize.StepBased(29.sp, if (large || compact) 44.sp else 56.sp, 1.sp),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                BasicText(
                    stringResource(R.string.game_tagline).uppercase(Locale.ROOT),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontSize = 12.sp, lineHeight = androidx.compose.ui.unit.TextUnit.Unspecified,
                        letterSpacing = 0.9.sp, color = StageMuted.copy(alpha = 0.80f),
                    ),
                    autoSize = TextAutoSize.StepBased(9.sp, 12.sp, 0.5.sp),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val actions: @Composable () -> Unit = {
            Column(Modifier.widthIn(max = 300.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
                StageButton(stringResource(R.string.play_together), StageSymbol.Play, true, settings.reducedMotion) { activate(onPlay) }
                StageButton(stringResource(R.string.range), StageSymbol.Range, false, settings.reducedMotion) { activate(onPractice) }
            }
        }
        if (wide) {
            Row(Modifier.fillMaxSize()) {
                Column(
                    Modifier.weight(0.41f).padding(top = if (compact) 24.dp else 46.dp, end = 20.dp),
                ) {
                    Box(Modifier) { brand() }
                    Box(Modifier.padding(top = if (compact) 26.dp else 38.dp)) { actions() }
                }
                Box(Modifier.weight(0.59f).fillMaxHeight()) {
                    GunLabel(settings, { activate(onLoadout) },
                        Modifier.align(Alignment.BottomEnd).fillMaxWidth().padding(start = 14.dp))
                }
            }
        } else {
            Box(Modifier.align(Alignment.TopStart).padding(top = 48.dp)) { brand() }
            Column(
                Modifier.align(Alignment.BottomCenter).widthIn(max = 420.dp).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                GunLabel(settings, { activate(onLoadout) }, Modifier.fillMaxWidth())
                actions()
            }
        }
        Row(Modifier.align(Alignment.TopEnd)) {
            StageUtility(stringResource(R.string.how_to_play), StageSymbol.Guide) { activate(onGuide) }
            StageUtility(stringResource(R.string.settings), StageSymbol.Settings) { activate(onSettings) }
        }
    }
}

@Composable
private fun GunLabel(settings: GameSettings, onLoadout: () -> Unit, modifier: Modifier) {
    val loadout = settings.loadout
    val finish = loadout.finish.takeIf { it != Finish.FACTORY }
    Column(modifier) {
        HorizontalDivider(color = StageLine)
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("CURRENT LOADOUT", color = StageMuted, fontFamily = FontFamily.Monospace,
                    fontSize = 10.sp, letterSpacing = 1.4.sp)
                Text(
                    listOfNotNull(loadout.gun.title, finish?.title).joinToString(" / ").uppercase(Locale.ROOT),
                    color = AltPalette.WarmOffWhite, fontFamily = StageWordmark, fontWeight = FontWeight.Bold,
                    fontSize = 19.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            val touch = remember { MutableInteractionSource() }
            val pressed by touch.collectIsPressedAsState()
            val label = stringResource(R.string.customise)
            Row(
                Modifier.heightIn(min = 48.dp).clip(TacticalActionShape)
                    .background(StageGold.copy(alpha = if (pressed) 0.20f else 0.08f))
                    .border(1.dp, StageGold.copy(alpha = 0.56f), TacticalActionShape)
                    .semantics { contentDescription = label }
                    .clickable(touch, indication = null, role = Role.Button, onClick = onLoadout)
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("CHANGE", color = StageGold, fontFamily = StageWordmark, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun StageUtility(label: String, icon: StageSymbol, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    Box(
        Modifier.size(48.dp).semantics { contentDescription = label }
            .clickable(touch, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        StageGlyph(icon, if (pressed) StageGold else StageMuted)
    }
}

@Composable
private fun StageButton(text: String, icon: StageSymbol, main: Boolean, still: Boolean, onClick: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val press by animateFloatAsState(if (pressed) 1f else 0f, if (still) snap() else tween(80), label = "press")
    val fill by animateFloatAsState(if (pressed) 1f else 0f, if (still) snap() else tween(120), label = "fill")
    val ink = if (main) StageBlack else AltPalette.WarmOffWhite
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (main) 54.dp else 50.dp)
            .graphicsLayer { scaleX = 1f - press * 0.025f; scaleY = scaleX }
            .clip(TacticalActionShape)
            .background(if (main) StageGold else StagePanel)
            .then(if (main) Modifier else Modifier.border(1.dp, StageLine, TacticalActionShape))
            .clickable(touch, indication = null, role = Role.Button, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.fillMaxWidth()) {
            if (fill > 0f) {
                Canvas(Modifier.matchParentSize()) {
                    drawRect(ink.copy(alpha = 0.12f), size = Size(size.width * fill, size.height))
                }
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = if (main) 54.dp else 50.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StageGlyph(icon, ink)
                BasicText(
                    text.uppercase(Locale.ROOT),
                    style = MaterialTheme.typography.titleMedium.copy(
                        lineHeight = androidx.compose.ui.unit.TextUnit.Unspecified,
                        fontSize = if (main) 21.sp else 16.sp,
                        letterSpacing = 0.7.sp, fontFamily = StageWordmark, fontWeight = FontWeight.Bold, color = ink,
                    ),
                    autoSize = TextAutoSize.StepBased(12.sp, if (main) 21.sp else 16.sp, 0.5.sp),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (main) StageGlyph(StageSymbol.Arrow, ink)
            }
        }
    }
}

private enum class StageSymbol { Play, Range, Guide, Settings, Arrow }

@Composable
private fun StageGlyph(icon: StageSymbol, color: Color) {
    Canvas(Modifier.size(20.dp)) {
        val u = size.width / 20f
        val weight = 1.4.dp.toPx()
        fun line(x: Int, y: Int, toX: Int, toY: Int) {
            drawLine(color, Offset(x * u, y * u), Offset(toX * u, toY * u), weight)
        }
        when (icon) {
            StageSymbol.Play -> drawPath(Path().apply {
                moveTo(4 * u, 2 * u)
                lineTo(17 * u, 10 * u)
                lineTo(4 * u, 18 * u)
                close()
            }, color)
            StageSymbol.Range -> {
                drawCircle(color, radius = 6 * u, style = Stroke(weight))
                line(10, 1, 10, 6); line(10, 14, 10, 19)
                line(1, 10, 6, 10); line(14, 10, 19, 10)
            }
            StageSymbol.Guide -> {
                drawCircle(color, radius = 8 * u, style = Stroke(weight))
                line(10, 9, 10, 14)
                drawCircle(color, radius = weight / 2, center = Offset(10 * u, 6 * u))
            }
            StageSymbol.Settings -> {
                line(2, 5, 18, 5); line(2, 10, 18, 10); line(2, 15, 18, 15)
                line(7, 2, 7, 8); line(13, 7, 13, 13); line(8, 12, 8, 18)
            }
            StageSymbol.Arrow -> {
                line(7, 4, 13, 10); line(13, 10, 7, 16)
            }
        }
    }
}

/** A dark wall with a lit panel and a sight around the gun. The sight closes in when the page opens. */
@Composable
private fun StageBackdrop(
    home: Place, loadout: Place, wide: Boolean, open: State<Float>, turn: State<Float>,
) {
    Canvas(Modifier.fillMaxSize()) {
        val place = open.value
        val focus = Offset(lerp(home.x, loadout.x, place) * size.width, lerp(home.y, loadout.y, place) * size.height)
        if (wide) {
            val panel = Path().apply {
                moveTo(lerp(0.495f, -0.10f, place) * size.width, 0f)
                lineTo(size.width, 0f)
                lineTo(size.width, size.height)
                lineTo(lerp(0.375f, -0.25f, place) * size.width, size.height)
                close()
            }
            drawPath(panel, Color(0xFF22231D))
            drawLine(StageGold.copy(alpha = 0.24f),
                Offset(lerp(0.495f, -0.10f, place) * size.width, 0f),
                Offset(lerp(0.375f, -0.25f, place) * size.width, size.height), 1.dp.toPx())
        } else drawRect(StagePanel)
        val reach = size.minDimension * 0.95f
        drawCircle(
            Brush.radialGradient(
                listOf(Color(0xFF3A3227).copy(alpha = 0.35f), Color.Transparent), center = focus, radius = reach,
            ),
            reach, focus,
        )
        val radius = size.minDimension * lerp(home.ring, loadout.ring, place)
        ring(focus, radius, lerp(1f, 0.34f, place), turn.value * 0.12f)
    }
}

private fun DrawScope.ring(center: Offset, radius: Float, visible: Float, turned: Float) {
    val color = StageGold.copy(alpha = 0.58f * visible)
    val corner = center - Offset(radius, radius)
    val stroke = Stroke(1.dp.toPx())
    for (quarter in 0..3) drawArc(color, 12f + 90f * quarter + turned, 66f, false, corner, Size(radius * 2, radius * 2), style = stroke)
    drawCircle(color.copy(alpha = 0.19f * visible), radius * 0.79f, center, style = stroke)
    val inside = radius * 0.85f
    val outside = radius * 1.12f
    for ((x, y) in listOf(1f to 0f, -1f to 0f, 0f to 1f, 0f to -1f)) {
        val to = Offset(x, y)
        drawLine(
            AltPalette.ChampagneGold.copy(alpha = visible), center + to * inside, center + to * outside,
            1.6.dp.toPx(), StrokeCap.Butt,
        )
    }
}

internal val StageBlack = Color(0xFF0B0A09)
internal val StagePanel = Color(0xFF171613)
internal val StageMuted = Color(0xFFCFC7B8)
