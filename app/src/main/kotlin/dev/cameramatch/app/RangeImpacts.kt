package dev.cameramatch.app

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import dev.cameramatch.presentation.RangeScene
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

internal const val MAX_RANGE_IMPACTS = 6
private const val HIT_IMPACT_MS = 220L
private const val MISS_IMPACT_MS = 280L
private const val REDUCED_IMPACT_MS = 180L

internal data class RangeImpact(val x: Double, val y: Double, val depth: Double, val at: Long, val hit: Boolean)

internal fun appendRangeImpact(pool: List<RangeImpact>, next: RangeImpact): List<RangeImpact> =
    (pool + next).takeLast(MAX_RANGE_IMPACTS)

internal fun rangeImpact(yaw: Float, pitch: Float, targetX: Float, hit: Boolean, at: Long): RangeImpact? {
    val horizontal = Math.toRadians(yaw.toDouble())
    val vertical = Math.toRadians(pitch.toDouble())
    val dx = tan(horizontal)
    val dy = tan(vertical) / cos(horizontal)
    if (hit) {
        val depth = RangeScene.TARGET_DISTANCE.toDouble()
        val x = dx * depth - targetX
        val y = dy * depth
        // A spread hit may land off the reticle. Anchor the spark within the target silhouette.
        val fraction = (0.36 / hypot(x, y)).coerceAtMost(1.0)
        return RangeImpact(targetX + x * fraction, y * fraction, depth, at, true)
    }
    if (dy >= 0) return null
    // shortcut: use the central floor tiles only, until the room has a collision mesh.
    val depth = -1.37 / dy
    val x = dx * depth
    return if (depth in 2.0..8.0 && x in -2.4..2.4) RangeImpact(x, -1.37, depth, at, false) else null
}

@Composable
internal fun RangeImpacts(impacts: List<RangeImpact>, yaw: Float, pitch: Float, zoom: Float, reducedMotion: Boolean) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val latest = impacts.lastOrNull()
    val maxLife = if (reducedMotion) REDUCED_IMPACT_MS else MISS_IMPACT_MS
    LaunchedEffect(latest?.at, reducedMotion) {
        val end = (latest?.at ?: return@LaunchedEffect) + maxLife
        do withFrameNanos { now = SystemClock.elapsedRealtime() } while (now < end)
    }
    Canvas(Modifier.fillMaxSize()) {
        val h = Math.toRadians(yaw.toDouble())
        val v = Math.toRadians(pitch.toDouble())
        val focal = size.height * zoom / (2 * tan(Math.toRadians(RangeScene.VERTICAL_FOV / 2)))
        for (impact in impacts) {
            val life = when {
                reducedMotion -> REDUCED_IMPACT_MS
                impact.hit -> HIT_IMPACT_MS
                else -> MISS_IMPACT_MS
            }
            val age = now - impact.at
            if (age !in 0 until life) continue
            val x = impact.x * cos(h) - impact.depth * sin(h)
            val forward = impact.x * sin(h) + impact.depth * cos(h)
            val y = impact.y * cos(v) - forward * sin(v)
            val depth = impact.y * sin(v) + forward * cos(v)
            if (depth <= 0.05) continue
            val at = center + Offset((x * focal / depth).toFloat(), (-y * focal / depth).toFloat())
            val progress = age / life.toFloat()
            val fade = (1f - progress) * (1f - progress * 0.4f)
            val hue = if (impact.hit) AltPalette.ChampagneGold else Color(0xFFB3A28A)
            val ink = hue.copy(alpha = (if (impact.hit) 0.92f else 0.72f) * fade)
            val coreRadius = when {
                reducedMotion -> 3.dp.toPx()
                impact.hit -> (3.4f - 1.2f * progress).dp.toPx()
                else -> (2.4f + 2.2f * progress).dp.toPx()
            }
            drawCircle(ink, coreRadius, at)
            if (reducedMotion) {
                drawCircle(
                    hue.copy(alpha = 0.45f * fade),
                    (if (impact.hit) 6f else 4.5f).dp.toPx(),
                    at,
                    style = Stroke(width = 1.dp.toPx()),
                )
            } else if (impact.hit) {
                val ringRadius = (4f + 11f * progress).dp.toPx()
                drawCircle(
                    hue.copy(alpha = 0.55f * (1f - progress)),
                    ringRadius,
                    at,
                    style = Stroke(width = 1.2.dp.toPx()),
                )
                val seed = ((impact.at xor (impact.at ushr 16)) and 0xFFL).toFloat() * 0.024f
                for (i in 0..5) {
                    val angle = seed + i * 1.047f + (if (i % 2 == 0) 0.14f else -0.11f)
                    val direction = Offset(cos(angle), sin(angle))
                    val reach = (3.5f + 10.5f * progress).dp.toPx()
                    val tail = (2.6f - 1.2f * progress).dp.toPx()
                    drawLine(ink, at + direction * reach, at + direction * (reach + tail), 1.1.dp.toPx())
                }
            } else {
                val puffRadius = (4f + 8f * progress).dp.toPx()
                drawCircle(
                    hue.copy(alpha = 0.28f * (1f - progress)),
                    puffRadius,
                    at,
                )
                val seed = ((impact.at xor (impact.at ushr 16)) and 0xFFL).toFloat() * 0.024f
                for (i in 0..3) {
                    val angle = seed + i * 1.57f - 0.35f
                    val direction = Offset(cos(angle), sin(angle))
                    val reach = (2.5f + 6.5f * progress).dp.toPx()
                    drawLine(ink, at + direction * reach, at + direction * (reach + 1.8.dp.toPx()), 0.9.dp.toPx())
                }
            }
        }
    }
}
