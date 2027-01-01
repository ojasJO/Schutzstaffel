package dev.cameramatch.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.zIndex
import kotlin.math.abs

internal enum class HudPart(val label: String, val x: Float, val y: Float, val mirrored: Boolean = false) {
    HEALTH("Health", 0f, 0f),
    TIMER("Timer", 0.5f, 0f),
    MENU("Menu", 1f, 0f),
    AMMO("Ammo", 0f, 1f, true),
    RELOAD("Reload", 0.77f, 1f, true),
    FIRE("Fire", 1f, 1f, true),
    // Opposite Fire, so that one thumb aims while the other fires.
    AIM("Aim", 0f, 0.7f, true),
    GRENADE("Grenade", 1f, 0.5f, true),
}

internal data class HudPlacement(val x: Float, val y: Float, val scale: Float = 1f, val opacity: Float = 1f) {
    fun alignment() = BiasAlignment(x * 2 - 1, y * 2 - 1)
}

internal data class HudLayout(val parts: Map<HudPart, HudPlacement> = emptyMap()) {
    fun placement(part: HudPart, mirrored: Boolean): HudPlacement {
        val value = parts[part] ?: if (part == HudPart.GRENADE) {
            grenadeDefault(mirrored)
        } else HudPlacement(part.x, part.y)
        return if (part.mirrored && mirrored) value.copy(x = 1 - value.x) else value
    }

    private fun grenadeDefault(mirrored: Boolean): HudPlacement {
        val occupied = HudPart.entries.filter { it != HudPart.GRENADE }.map { placement(it, mirrored) }
        val edge = if (mirrored) 0f else 1f
        val candidates = listOf(
            edge to 0.5f, edge to 0.28f, edge to 0.72f,
            (1f - edge) to 0.40f, (1f - edge) to 0.18f,
            0.25f to 1f, 0.5f to 1f, 0.75f to 1f,
        )
        fun clearance(candidate: Pair<Float, Float>) = occupied.minOf { other ->
            maxOf(abs(candidate.first - other.x) * 2f, abs(candidate.second - other.y)) /
                maxOf(1f, other.scale)
        }
        val (x, y) = candidates.firstOrNull { clearance(it) >= 0.30f }
            ?: candidates.maxBy(::clearance)
        return HudPlacement(if (mirrored) 1f - x else x, y)
    }

    fun encode() = parts.entries.joinToString(";") { (part, p) ->
        listOf(part.name, p.x, p.y, p.scale, p.opacity).joinToString(",")
    }

    companion object {
        fun decode(value: String?) = HudLayout(value.orEmpty().split(';').mapNotNull { row ->
            val fields = row.split(',')
            if (fields.size != 5) return@mapNotNull null
            val part = HudPart.entries.find { it.name == fields[0] } ?: return@mapNotNull null
            val numbers = fields.drop(1).map { it.toFloatOrNull()?.takeIf(Float::isFinite) ?: return@mapNotNull null }
            part to HudPlacement(numbers[0].coerceIn(0f, 1f), numbers[1].coerceIn(0f, 1f),
                numbers[2].coerceIn(0.75f, 1.35f), numbers[3].coerceIn(0.4f, 1f))
        }.toMap())
    }
}

@Composable
internal fun BoxScope.HudPiece(layout: HudLayout, part: HudPart, mirrored: Boolean, content: @Composable () -> Unit) {
    val placement = layout.placement(part, mirrored)
    val density = LocalDensity.current
    val order = if (part == HudPart.GRENADE && part !in layout.parts) -1f else 0f
    Box(Modifier.align(placement.alignment()).alpha(placement.opacity).zIndex(order)) {
        CompositionLocalProvider(LocalDensity provides Density(density.density * placement.scale, density.fontScale), content = content)
    }
}

@Composable
internal fun HudLayoutEditor(initial: HudLayout, mirrored: Boolean, onClose: () -> Unit, onSave: (HudLayout) -> Unit) {
    var layout by remember { mutableStateOf(initial) }
    var selected by remember { mutableStateOf(HudPart.FIRE) }
    val current = layout.placement(selected, mirrored)
    val sliderColors = SliderDefaults.colors(
        thumbColor = AltPalette.ChampagneGold,
        activeTrackColor = AltPalette.ChampagneGold,
        inactiveTrackColor = Color(0xFF45484D),
    )
    fun update(part: HudPart, displayed: HudPlacement) {
        val stored = if (part.mirrored && mirrored) displayed.copy(x = 1 - displayed.x) else displayed
        layout = layout.copy(parts = layout.parts + (part to stored))
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF15171A)) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onClose) { Text("Cancel", color = AltPalette.WarmOffWhite) }
                    Text("HUD layout", color = Color.White, modifier = Modifier.weight(1f))
                    TextButton(onClick = { layout = HudLayout() }) { Text("Reset", color = AltPalette.WarmOffWhite) }
                    Button(onClick = { onSave(layout) }, shape = RoundedCornerShape(4.dp), colors = ButtonDefaults.buttonColors(containerColor = AltPalette.ChampagneGold, contentColor = AltPalette.SoftBlack)) { Text("Save") }
                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF272B30)).padding(6.dp)) {
                    val width = constraints.maxWidth.toFloat().coerceAtLeast(1f)
                    val height = constraints.maxHeight.toFloat().coerceAtLeast(1f)
                    for (part in HudPart.entries) {
                        HudPiece(layout, part, mirrored) {
                            Box(Modifier.border(1.dp, if (selected == part) Color.White else Color.Gray)
                                .pointerInput(part, width, height) {
                                    detectDragGestures(onDragStart = { selected = part }) { change, delta ->
                                        change.consume()
                                        val live = layout.placement(part, mirrored)
                                        update(part, live.copy(x = (live.x + delta.x / width).coerceIn(0f, 1f),
                                            y = (live.y + delta.y / height).coerceIn(0f, 1f)))
                                    }
                                }) {
                                TextButton(onClick = { selected = part }) { Text(part.label, color = Color.White) }
                            }
                        }
                    }
                }
                Text(selected.label, color = Color.White)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text("Size", color = Color.White)
                        Slider(current.scale, { update(selected, current.copy(scale = it)) }, valueRange = 0.75f..1.35f, colors = sliderColors)
                    }
                    Column(Modifier.weight(1f)) {
                        Text("Opacity", color = Color.White)
                        Slider(current.opacity, { update(selected, current.copy(opacity = it)) }, valueRange = 0.4f..1f, colors = sliderColors)
                    }
                }
            }
        }
    }
}
