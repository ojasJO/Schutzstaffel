package dev.cameramatch.app

import dev.cameramatch.vision.SHOTGUN_VIEWPORT_RADIUS
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cameramatch.camera.CameraSession
import dev.cameramatch.presentation.AIM_MS
import dev.cameramatch.presentation.Sight

private val SightRed = Color(0xFFFF4B3A)
private val ScopeBlack = Color(0xFF060505)

/** Moves from 0 at the hip to 1 behind the sight, and takes the camera's zoom along. */
@Composable
internal fun aimProgress(aiming: Boolean, sight: Sight, camera: CameraSession?, reducedMotion: Boolean): State<Float> {
    val aim = animateFloatAsState(
        if (aiming) 1f else 0f, tween(if (reducedMotion) 0 else AIM_MS, easing = FastOutSlowInEasing), label = "aim",
    )
    LaunchedEffect(camera, sight) {
        snapshotFlow { 1f + (sight.zoom - 1f) * aim.value }.collect { camera?.zoomTo(it) }
    }
    return aim
}

@Composable
internal fun AimButton(sight: Sight, aiming: Boolean, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val ink = if (aiming) AltPalette.SoftBlack else AltPalette.WarmOffWhite.copy(alpha = if (enabled) 1f else 0.4f)
    val label = when {
        aiming -> "Stop aiming"
        sight == Sight.SCOPE -> "Use scope"
        else -> "Aim down sights"
    }
    Column(
        modifier = modifier
            .size(68.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(
                when {
                    aiming -> AltPalette.ChampagneGold
                    enabled -> AltPalette.HudSurfaceStrong
                    else -> AltPalette.HudSurface.copy(alpha = 0.42f)
                }
            )
            .border(1.4.dp, AltPalette.ChampagneGold.copy(alpha = if (enabled) 1f else 0.2f), RoundedCornerShape(9.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Canvas(Modifier.size(28.dp)) {
            val line = 1.8.dp.toPx()
            val radius = size.minDimension * 0.36f
            drawCircle(ink, radius, style = Stroke(line))
            for ((x, y) in Directions) {
                drawLine(ink, center + Offset(x, y) * (radius * 0.45f), center + Offset(x, y) * (radius * 1.38f), line, StrokeCap.Round)
            }
        }
        Text(
            if (sight.zoom % 1f == 0f) "${sight.zoom.toInt()}x" else "${sight.zoom}x",
            color = ink,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.sp),
        )
    }
}

/** The crosshair at the hip, or what the player sees through the fitted sight. [aim] is read while drawing. */
@Composable
internal fun AimPicture(
    sight: Sight, aim: State<Float>, spread: Boolean, onTarget: Boolean, protected: Boolean, confirmed: Boolean,
) {
    Canvas(Modifier.fillMaxSize()) {
        val aimed = aim.value
        val scoped = if (sight == Sight.SCOPE) ((aimed - 0.55f) / 0.45f).coerceIn(0f, 1f) else 0f
        if (scoped > 0f) scope(scoped, onTarget && !protected)
        val hip = if (sight == Sight.SCOPE) 1f - scoped else 1f - aimed
        val color = when {
            onTarget && protected -> AltPalette.WarmOffWhite.copy(alpha = 0.65f)
            onTarget -> AltPalette.ChampagneGold
            else -> AltPalette.WarmOffWhite
        }
        if (hip > 0f) {
            crosshair(color, hip, onTarget && !protected)
        }
        if (sight != Sight.SCOPE && aimed > 0f) {
            // The gun's own sight is at the centre. Only its aiming mark is drawn here.
            when (sight) {
                Sight.IRON -> drawCircle(color.copy(alpha = color.alpha * aimed), 1.8.dp.toPx())
                Sight.HOLO -> {
                    drawCircle(SightRed.copy(alpha = aimed), 13.dp.toPx(), style = Stroke(1.6.dp.toPx()))
                    drawCircle(SightRed.copy(alpha = aimed), 1.8.dp.toPx())
                }
                else -> {
                    drawCircle(SightRed.copy(alpha = 0.28f * aimed), 6.dp.toPx())
                    drawCircle(SightRed.copy(alpha = aimed), 2.8.dp.toPx())
                }
            }
            if (onTarget && !protected) brackets(AltPalette.ChampagneGold.copy(alpha = aimed), 24.dp.toPx())
        }
        if (spread && scoped < 1f) {
            drawCircle(color.copy(alpha = 0.45f * (1f - scoped)),
                size.minDimension * SHOTGUN_VIEWPORT_RADIUS.toFloat(), style = Stroke(1.4.dp.toPx()))
        }
        if (confirmed) for ((x, y) in Diagonals) {
            val from = center + Offset(x, y) * 5.dp.toPx()
            val to = center + Offset(x, y) * 12.dp.toPx()
            drawLine(Color.Black.copy(alpha = 0.75f), from, to, 4.dp.toPx(), StrokeCap.Round)
            drawLine(AltPalette.WarmOffWhite, from, to, 2.dp.toPx(), StrokeCap.Round)
        }
    }
}

private val Directions = listOf(1f to 0f, -1f to 0f, 0f to 1f, 0f to -1f)
private val Diagonals = listOf(1f to 1f, -1f to 1f, 1f to -1f, -1f to -1f)

private fun DrawScope.crosshair(color: Color, visible: Float, onTarget: Boolean) {
    val shown = color.copy(alpha = color.alpha * visible)
    for ((x, y) in Directions) {
        drawLine(shown, center + Offset(x, y) * 4.5.dp.toPx(), center + Offset(x, y) * 12.dp.toPx(), 1.8.dp.toPx(), StrokeCap.Round)
    }
    drawCircle(shown, 1.6.dp.toPx())
    brackets(AltPalette.ChampagneGold.copy(alpha = (if (onTarget) 1f else 0.48f) * visible), 22.dp.toPx())
}

private fun DrawScope.brackets(color: Color, half: Float) {
    val side = 7.dp.toPx()
    for ((x, y) in Diagonals) {
        val corner = center + Offset(x, y) * half
        drawLine(color, corner, corner - Offset(x * side, 0f), 1.3.dp.toPx(), StrokeCap.Round)
        drawLine(color, corner, corner - Offset(0f, y * side), 1.3.dp.toPx(), StrokeCap.Round)
    }
}

private fun DrawScope.scope(open: Float, onTarget: Boolean) {
    val radius = size.minDimension * (0.47f + 0.16f * (1f - open))
    val glass = Rect(center, radius)
    drawPath(
        Path().apply {
            fillType = PathFillType.EvenOdd
            addRect(Rect(Offset.Zero, size))
            addOval(glass)
        },
        ScopeBlack.copy(alpha = open),
    )
    // The picture darkens towards the edge of the glass, as in a real scope.
    drawCircle(
        Brush.radialGradient(
            0f to Color.Transparent, 0.80f to Color.Transparent, 0.95f to Color.Black.copy(alpha = 0.45f * open),
            1f to Color.Black.copy(alpha = 0.95f * open), center = center, radius = radius,
        ),
        radius,
    )
    drawCircle(Color(0xFF38342D).copy(alpha = open), radius, style = Stroke(2.dp.toPx()))
    val dark = Color.Black.copy(alpha = 0.88f * open)
    val halo = Color.White.copy(alpha = 0.20f * open)
    val mark = (if (onTarget) AltPalette.ChampagneGold else SightRed).copy(alpha = open)
    val gap = 9.dp.toPx()
    for ((x, y) in Directions) {
        val to = Offset(x, y)
        // Thin lines near the target and thick posts outside. A light edge keeps them readable on dark clothes.
        drawLine(halo, center + to * gap, center + to * radius, 2.6.dp.toPx())
        drawLine(dark, center + to * gap, center + to * radius, 1.dp.toPx())
        drawLine(dark, center + to * (radius * 0.62f), center + to * radius, 4.dp.toPx())
        for (step in 1..4) {
            val at = center + to * (radius * 0.12f * step + gap)
            val across = Offset(y, x) * 3.5.dp.toPx()
            drawLine(dark, at - across, at + across, 1.dp.toPx())
        }
    }
    drawCircle(mark, 2.dp.toPx())
    if (onTarget) brackets(mark, 24.dp.toPx())
}
