package dev.cameramatch.app

import android.app.Activity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.random.Random

internal object AltPalette {
    val WarmOffWhite = Color(0xFFF4F0E8)
    val WarmCard = Color(0xFFFAF8F3)
    val WarmElevated = Color(0xFFECE6DA)
    val WarmBorder = Color(0xFFDAD1C2)
    val SoftBlack = Color(0xFF0B0A09)
    val SoftInkMuted = Color(0xFF575148)
    val ChampagneGold = Color(0xFFC8A96A)
    val ChampagneGoldSoft = Color(0x38C8A96A)
    val MutedRedLight = Color(0xFF9E332B)
    val MutedRedDark = Color(0xFFD96B62)
    val HudSurface = Color(0xB80B0A09)
    val HudSurfaceStrong = Color(0xDF0B0A09)
    val HudBorder = Color(0x47C8A96A)
    val HudBorderSubtle = Color(0x38F4F0E8)
}

internal val AltRealityLightColors = lightColorScheme(
    primary = AltPalette.SoftBlack,
    onPrimary = AltPalette.WarmOffWhite,
    primaryContainer = AltPalette.WarmElevated,
    onPrimaryContainer = AltPalette.SoftBlack,
    secondary = AltPalette.ChampagneGold,
    onSecondary = AltPalette.SoftBlack,
    secondaryContainer = AltPalette.WarmElevated,
    onSecondaryContainer = AltPalette.SoftBlack,
    background = AltPalette.WarmOffWhite,
    onBackground = AltPalette.SoftBlack,
    surface = AltPalette.WarmCard,
    onSurface = AltPalette.SoftBlack,
    surfaceVariant = AltPalette.WarmElevated,
    onSurfaceVariant = AltPalette.SoftInkMuted,
    outline = AltPalette.WarmBorder,
    outlineVariant = AltPalette.WarmBorder,
    error = AltPalette.MutedRedLight,
    onError = AltPalette.WarmOffWhite,
)

internal val AltRealityDarkColors = darkColorScheme(
    primary = AltPalette.ChampagneGold,
    onPrimary = AltPalette.SoftBlack,
    secondary = AltPalette.WarmOffWhite,
    onSecondary = AltPalette.SoftBlack,
    background = AltPalette.SoftBlack,
    onBackground = AltPalette.WarmOffWhite,
    surface = Color(0xFF171513),
    onSurface = AltPalette.WarmOffWhite,
    surfaceVariant = Color(0xFF24211D),
    onSurfaceVariant = Color(0xFFC9C1B4),
    outline = AltPalette.HudBorder,
    error = AltPalette.MutedRedDark,
    onError = AltPalette.SoftBlack,
)

@OptIn(ExperimentalTextApi::class)
private val MenuSansFamily = FontFamily(
    Font(
        resId = R.font.dm_sans,
        weight = FontWeight.Normal,
        variationSettings = FontVariation.Settings(FontVariation.weight(400)),
    ),
    Font(
        resId = R.font.dm_sans,
        weight = FontWeight.Medium,
        variationSettings = FontVariation.Settings(FontVariation.weight(500)),
    ),
    Font(
        resId = R.font.dm_sans,
        weight = FontWeight.SemiBold,
        variationSettings = FontVariation.Settings(FontVariation.weight(600)),
    ),
    Font(
        resId = R.font.dm_sans,
        weight = FontWeight.Bold,
        variationSettings = FontVariation.Settings(FontVariation.weight(700)),
    ),
)

internal val AltRealityTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = MenuSansFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 54.sp,
        lineHeight = 56.sp,
        letterSpacing = (-0.5).sp,
    ),
    displayMedium = TextStyle(
        fontFamily = MenuSansFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 42.sp,
        lineHeight = 46.sp,
        letterSpacing = (-0.4).sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = MenuSansFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 34.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.2).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = MenuSansFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 28.sp,
        lineHeight = 32.sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = MenuSansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 28.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = MenuSansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 21.sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = MenuSansFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = MenuSansFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 23.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = MenuSansFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = MenuSansFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = MenuSansFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.2.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = MenuSansFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.4.sp,
    ),
)

@Composable
private fun ApplySystemBarIcons(darkContent: Boolean) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.statusBars())
            controller.isAppearanceLightStatusBars = darkContent
            controller.isAppearanceLightNavigationBars = darkContent
        }
    }
}

@Composable
internal fun AltRealityMenuTheme(content: @Composable () -> Unit) {
    ApplySystemBarIcons(darkContent = true)
    MaterialTheme(
        colorScheme = AltRealityLightColors,
        typography = AltRealityTypography,
        content = content,
    )
}

@Composable
internal fun AltRealityHudTheme(content: @Composable () -> Unit) {
    ApplySystemBarIcons(darkContent = false)
    MaterialTheme(
        colorScheme = AltRealityDarkColors,
        typography = AltRealityTypography,
        content = content,
    )
}

@Composable
internal fun primaryPillColors() = ButtonDefaults.buttonColors(
    containerColor = AltPalette.SoftBlack,
    contentColor = AltPalette.WarmOffWhite,
    disabledContainerColor = AltPalette.WarmBorder,
    disabledContentColor = AltPalette.SoftInkMuted,
)

@Composable
internal fun MenuBackdrop(
    showArchitecturalArt: Boolean = false,
    content: @Composable () -> Unit,
) {
    val grainSeeds = remember {
        val rng = Random(42)
        FloatArray(360) { rng.nextFloat() }
    }
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = AltPalette.WarmOffWhite,
    ) {
        Box(Modifier.fillMaxSize()) {
            Canvas(Modifier.fillMaxSize()) {
                drawRect(
                    brush = Brush.verticalGradient(
                        listOf(
                            Color(0xFFF8F5EE),
                            AltPalette.WarmOffWhite,
                            Color(0xFFEDE7DB),
                        )
                    )
                )
                // Soft ambient gold wash in the upper right corner.
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0x1EC8A96A), Color.Transparent),
                        center = Offset(size.width * 0.78f, size.height * 0.42f),
                        radius = size.minDimension * 0.85f,
                    ),
                    radius = size.minDimension * 0.85f,
                    center = Offset(size.width * 0.78f, size.height * 0.42f),
                )
                // Subtle warm paper grain.
                val count = grainSeeds.size / 3
                for (i in 0 until count) {
                    val x = grainSeeds[i * 3] * size.width
                    val y = grainSeeds[i * 3 + 1] * size.height
                    val bright = grainSeeds[i * 3 + 2] > 0.5f
                    drawCircle(
                        color = if (bright) Color.White.copy(alpha = 0.25f)
                        else AltPalette.SoftBlack.copy(alpha = 0.025f),
                        radius = 1.dp.toPx(),
                        center = Offset(x, y),
                    )
                }
            }
            if (showArchitecturalArt) {
                Image(
                    painter = painterResource(R.drawable.art_hero),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.CenterEnd,
                    modifier = Modifier.fillMaxSize(),
                )
                // Gentle left-side warm scrim keeps display serif & buttons razor-sharp on 16:9 and 20:9.
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                0.0f to AltPalette.WarmOffWhite.copy(alpha = 0.92f),
                                0.36f to AltPalette.WarmOffWhite.copy(alpha = 0.78f),
                                0.56f to Color.Transparent,
                            )
                        )
                )
            }
            content()
        }
    }
}

@Composable
internal fun HudPill(
    modifier: Modifier = Modifier,
    strong: Boolean = false,
    accentBorder: Boolean = false,
    padding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (strong) AltPalette.HudSurfaceStrong else AltPalette.HudSurface)
            .border(
                BorderStroke(
                    width = 1.dp,
                    color = if (accentBorder) AltPalette.HudBorder else AltPalette.HudBorderSubtle,
                ),
                shape = shape,
            )
            .padding(padding),
    ) {
        content()
    }
}

// --- Thin-line original Compose icons (no SF Symbols) ---

@Composable
internal fun RoomStepIcon(color: Color = AltPalette.ChampagneGold, size: Dp = 20.dp) {
    Canvas(Modifier.size(size)) {
        val s = 1.5.dp.toPx()
        val p = Path().apply {
            moveTo(this@Canvas.size.width * 0.14f, this@Canvas.size.height * 0.46f)
            lineTo(this@Canvas.size.width * 0.50f, this@Canvas.size.height * 0.16f)
            lineTo(this@Canvas.size.width * 0.86f, this@Canvas.size.height * 0.46f)
            lineTo(this@Canvas.size.width * 0.86f, this@Canvas.size.height * 0.84f)
            lineTo(this@Canvas.size.width * 0.14f, this@Canvas.size.height * 0.84f)
            close()
        }
        drawPath(p, color, style = Stroke(s, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(color, radius = 2.dp.toPx(), center = Offset(this@Canvas.size.width * 0.38f, this@Canvas.size.height * 0.62f))
        drawCircle(color, radius = 2.dp.toPx(), center = Offset(this@Canvas.size.width * 0.62f, this@Canvas.size.height * 0.62f))
    }
}

@Composable
internal fun AimStepIcon(color: Color = AltPalette.ChampagneGold, size: Dp = 20.dp) {
    Canvas(Modifier.size(size)) {
        val s = 1.5.dp.toPx()
        drawRoundRect(
            color,
            topLeft = Offset(this.size.width * 0.12f, this.size.height * 0.26f),
            size = Size(this.size.width * 0.76f, this.size.height * 0.56f),
            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
            style = Stroke(s),
        )
        drawCircle(color, radius = this.size.minDimension * 0.16f, center = Offset(center.x, this.size.height * 0.54f), style = Stroke(s))
        drawLine(color, Offset(center.x, this.size.height * 0.30f), Offset(center.x, this.size.height * 0.36f), s)
    }
}

@Composable
internal fun SightStepIcon(color: Color = AltPalette.ChampagneGold, size: Dp = 20.dp) {
    Canvas(Modifier.size(size)) {
        val s = 1.5.dp.toPx()
        val p = Path().apply {
            moveTo(this@Canvas.size.width * 0.10f, center.y)
            quadraticTo(center.x, this@Canvas.size.height * 0.14f, this@Canvas.size.width * 0.90f, center.y)
            quadraticTo(center.x, this@Canvas.size.height * 0.86f, this@Canvas.size.width * 0.10f, center.y)
            close()
        }
        drawPath(p, color, style = Stroke(s, join = StrokeJoin.Round))
        drawCircle(color, radius = this.size.minDimension * 0.13f, center = center, style = Stroke(s))
        drawCircle(color, radius = 1.5.dp.toPx(), center = center)
    }
}

@Composable
internal fun HostSignalIcon(color: Color = AltPalette.ChampagneGold, size: Dp = 28.dp) {
    Canvas(Modifier.size(size)) {
        val s = 1.6.dp.toPx()
        drawCircle(color, radius = 2.4.dp.toPx(), center = center)
        drawLine(color, center, Offset(center.x, this.size.height * 0.86f), s, StrokeCap.Round)
        for (factor in listOf(0.24f, 0.42f)) {
            val r = this.size.minDimension * factor
            val tl = Offset(center.x - r, center.y - r)
            val sz = Size(r * 2f, r * 2f)
            drawArc(color, -45f, 90f, false, tl, sz, style = Stroke(s, cap = StrokeCap.Round))
            drawArc(color, 135f, 90f, false, tl, sz, style = Stroke(s, cap = StrokeCap.Round))
        }
    }
}

@Composable
internal fun QrFrameIcon(color: Color = AltPalette.ChampagneGold, size: Dp = 28.dp) {
    Canvas(Modifier.size(size)) {
        val s = 1.6.dp.toPx()
        val w = this.size.width
        val h = this.size.height
        val seg = w * 0.22f
        val pad = w * 0.14f
        // Four corner brackets
        drawLine(color, Offset(pad, pad), Offset(pad + seg, pad), s, StrokeCap.Round)
        drawLine(color, Offset(pad, pad), Offset(pad, pad + seg), s, StrokeCap.Round)
        drawLine(color, Offset(w - pad, pad), Offset(w - pad - seg, pad), s, StrokeCap.Round)
        drawLine(color, Offset(w - pad, pad), Offset(w - pad, pad + seg), s, StrokeCap.Round)
        drawLine(color, Offset(pad, h - pad), Offset(pad + seg, h - pad), s, StrokeCap.Round)
        drawLine(color, Offset(pad, h - pad), Offset(pad, h - pad - seg), s, StrokeCap.Round)
        drawLine(color, Offset(w - pad, h - pad), Offset(w - pad - seg, h - pad), s, StrokeCap.Round)
        drawLine(color, Offset(w - pad, h - pad), Offset(w - pad, h - pad - seg), s, StrokeCap.Round)
        // Minimal inner grid
        val cell = w * 0.16f
        drawRect(color, Offset(w * 0.31f, h * 0.31f), Size(cell, cell), style = Stroke(s))
        drawRect(color, Offset(w * 0.53f, h * 0.31f), Size(cell, cell), style = Stroke(s))
        drawRect(color, Offset(w * 0.31f, h * 0.53f), Size(cell, cell), style = Stroke(s))
        drawRect(color, Offset(w * 0.55f, h * 0.55f), Size(cell * 0.72f, cell * 0.72f))
    }
}

@Composable
internal fun BackChevronIcon(color: Color = AltPalette.SoftBlack, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val s = 1.7.dp.toPx()
        val p = Path().apply {
            moveTo(this@Canvas.size.width * 0.64f, this@Canvas.size.height * 0.18f)
            lineTo(this@Canvas.size.width * 0.32f, center.y)
            lineTo(this@Canvas.size.width * 0.64f, this@Canvas.size.height * 0.82f)
        }
        drawPath(p, color, style = Stroke(s, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
internal fun HeartLineIcon(color: Color = AltPalette.ChampagneGold, size: Dp = 18.dp) {
    Canvas(Modifier.size(size)) {
        val s = 1.5.dp.toPx()
        val w = this.size.width
        val h = this.size.height
        val p = Path().apply {
            moveTo(w * 0.5f, h * 0.82f)
            cubicTo(w * 0.14f, h * 0.56f, w * 0.14f, h * 0.22f, w * 0.35f, h * 0.22f)
            cubicTo(w * 0.44f, h * 0.22f, w * 0.49f, h * 0.28f, w * 0.5f, h * 0.34f)
            cubicTo(w * 0.51f, h * 0.28f, w * 0.56f, h * 0.22f, w * 0.65f, h * 0.22f)
            cubicTo(w * 0.86f, h * 0.22f, w * 0.86f, h * 0.56f, w * 0.5f, h * 0.82f)
            close()
        }
        drawPath(p, color, style = Stroke(s, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
internal fun MenuLinesIcon(color: Color = AltPalette.WarmOffWhite, size: Dp = 20.dp) {
    Canvas(Modifier.size(size)) {
        val s = 1.6.dp.toPx()
        val left = this.size.width * 0.18f
        val right = this.size.width * 0.82f
        for (yf in listOf(0.30f, 0.50f, 0.70f)) {
            drawLine(color, Offset(left, this.size.height * yf), Offset(right, this.size.height * yf), s, StrokeCap.Round)
        }
    }
}

@Composable
internal fun ReloadLineIcon(color: Color = AltPalette.WarmOffWhite, size: Dp = 22.dp) {
    Canvas(Modifier.size(size)) {
        val s = 1.7.dp.toPx()
        val r = this.size.minDimension * 0.34f
        drawArc(
            color,
            startAngle = -55f,
            sweepAngle = 290f,
            useCenter = false,
            topLeft = Offset(center.x - r, center.y - r),
            size = Size(r * 2f, r * 2f),
            style = Stroke(s, cap = StrokeCap.Round),
        )
        val tip = Offset(center.x + r * 0.58f, center.y - r * 0.82f)
        val p = Path().apply {
            moveTo(tip.x - 4.dp.toPx(), tip.y - 2.dp.toPx())
            lineTo(tip.x + 1.dp.toPx(), tip.y + 3.dp.toPx())
            lineTo(tip.x + 4.dp.toPx(), tip.y - 3.dp.toPx())
        }
        drawPath(p, color, style = Stroke(s, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
internal fun FireReticleIcon(color: Color = AltPalette.WarmOffWhite, size: Dp = 34.dp) {
    Canvas(Modifier.size(size)) {
        val s = 1.8.dp.toPx()
        val r = this.size.minDimension * 0.32f
        val outer = this.size.minDimension * 0.44f
        drawCircle(color, radius = r, center = center, style = Stroke(s))
        drawCircle(color, radius = 3.dp.toPx(), center = center)
        drawLine(color, Offset(center.x - outer, center.y), Offset(center.x - r * 0.6f, center.y), s, StrokeCap.Round)
        drawLine(color, Offset(center.x + r * 0.6f, center.y), Offset(center.x + outer, center.y), s, StrokeCap.Round)
        drawLine(color, Offset(center.x, center.y - outer), Offset(center.x, center.y - r * 0.6f), s, StrokeCap.Round)
        drawLine(color, Offset(center.x, center.y + r * 0.6f), Offset(center.x, center.y + outer), s, StrokeCap.Round)
    }
}

@Composable
internal fun SettingsLineIcon(color: Color, size: Dp) {
    Canvas(Modifier.size(size)) {
        val stroke = 1.5.dp.toPx()
        for ((fraction, position) in listOf(0.22f to 0.35f, 0.5f to 0.65f, 0.78f to 0.45f)) {
            val y = this.size.height * fraction
            val x = this.size.width * position
            drawLine(color, Offset(this.size.width * 0.1f, y), Offset(this.size.width * 0.9f, y), stroke)
            drawLine(color, Offset(x, y - this.size.height * 0.09f), Offset(x, y + this.size.height * 0.09f), stroke)
        }
    }
}

internal val TacticalActionShape = androidx.compose.foundation.shape.CutCornerShape(topEnd = 7.dp, bottomStart = 7.dp)
internal val TacticalHeadingFont = androidx.compose.ui.text.font.FontFamily(
    android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.NORMAL),
)
