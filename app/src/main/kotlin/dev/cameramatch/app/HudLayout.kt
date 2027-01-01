package dev.cameramatch.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import dev.cameramatch.presentation.RangeScene
import dev.cameramatch.presentation.WeaponLayer
import dev.cameramatch.vision.ReticleResult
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
    TRAINING_BACK("Back", 0f, 0f),
    TRAINING_MENU("Menu", 1f, 0f),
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
        val occupied = HudPart.entries.filter { it != HudPart.GRENADE && it != HudPart.TRAINING_BACK && it != HudPart.TRAINING_MENU }.map { placement(it, mirrored) }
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

private val LocalHudScale = compositionLocalOf { 1f }
private val LocalHudEditorOverlay = compositionLocalOf<(@Composable BoxScope.(HudPart) -> Unit)?> { null }

@Composable
internal fun hudTouchSize(visualSize: Dp): Dp = maxOf(visualSize, 48.dp / LocalHudScale.current)

@Composable
internal fun BoxScope.HudPiece(layout: HudLayout, part: HudPart, mirrored: Boolean, content: @Composable () -> Unit) {
    val placement = layout.placement(part, mirrored)
    val density = LocalDensity.current
    val order = if (part == HudPart.GRENADE && part !in layout.parts) -1f else 0f
    val overlay = LocalHudEditorOverlay.current
    val edgeOffset = if (part == HudPart.TRAINING_BACK && placement.x == part.x && placement.y == part.y) {
        Modifier.offset(x = (-8).dp, y = (-8).dp)
    } else Modifier
    Box(Modifier.align(placement.alignment()).then(edgeOffset).zIndex(order)) {
        val visual = Modifier.alpha(placement.opacity)
        Box(if (overlay == null) visual else visual.clearAndSetSemantics {}) {
            CompositionLocalProvider(
                LocalDensity provides Density(density.density * placement.scale, density.fontScale),
                LocalHudScale provides placement.scale,
                content = content,
            )
        }
        overlay?.invoke(this, part)
    }
}

internal enum class HudPreviewMode { MATCH, RANGE, CAMERA }

@Composable
internal fun HudLayoutEditor(
    initial: HudLayout,
    settings: GameSettings,
    mode: HudPreviewMode,
    onClose: () -> Unit,
    onSave: (HudLayout) -> Unit,
) {
    val mirrored = settings.mirrored
    val loadout = settings.loadout
    var layout by remember { mutableStateOf(initial) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var showTools by remember { mutableStateOf(true) }
    val practiceHeader: @Composable BoxScope.() -> Unit = {
        TrainingHudHeader(
            settings.copy(hudLayout = layout), onBack = {}, onSwitchMode = {},
            cameraMode = mode == HudPreviewMode.CAMERA, choose = {}, onSettings = {},
            drills = if (mode == HudPreviewMode.RANGE) ({ DrillMenuButton(false, onClick = {}) }) else null,
        ) {
            if (mode == HudPreviewMode.CAMERA) {
                OutlinedHudText("Camera practice", style = MaterialTheme.typography.labelMedium)
            } else {
                TrainingReadout("Target 100 / 100")
            }
        }
    }
    var selected by remember { mutableStateOf<HudPart?>(null) }
    val bounds = remember { mutableStateMapOf<HudPart, Rect>() }
    val overlap by remember {
        derivedStateOf {
            val pieces = bounds.values.toList()
            pieces.indices.any { i -> (i + 1 until pieces.size).any { j -> pieces[i].overlaps(pieces[j]) } }
        }
    }
    val sliderColors = SliderDefaults.colors(
        thumbColor = AltPalette.ChampagneGold,
        activeTrackColor = AltPalette.ChampagneGold,
        inactiveTrackColor = Color(0xFF45484D),
    )
    fun update(part: HudPart, displayed: HudPlacement) {
        val stored = if (part.mirrored && mirrored) displayed.copy(x = 1 - displayed.x) else displayed
        layout = layout.copy(parts = layout.parts + (part to stored))
    }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val view = LocalView.current
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window
            if (window != null) {
                WindowCompat.getInsetsController(window, view).hide(WindowInsetsCompat.Type.statusBars())
            }
        }
        Box(Modifier.fillMaxSize().background(AltPalette.SoftBlack)) {
            WeaponLayer(
                modifier = Modifier.fillMaxSize(),
                loadout = loadout,
                mirrored = mirrored,
                reducedMotion = true,
                volume = 0f,
                haptics = false,
                shot = 0L,
                range = RangeScene(0f, 0f, false, -1_000L),
            )
            val overlay: @Composable BoxScope.(HudPart) -> Unit = { part ->
                Box(
                    Modifier.matchParentSize()
                        .onGloballyPositioned { bounds[part] = it.boundsInRoot() }
                        .then(if (showTools && selected == part) Modifier.border(1.dp, AltPalette.ChampagneGold) else Modifier)
                        .clickable(role = Role.Button) { selected = part; showTools = true }
                        .semantics { contentDescription = part.label }
                        .pointerInput(part, viewport, mirrored) {
                            detectDragGestures(onDragStart = { selected = part }) { change, delta ->
                                change.consume()
                                val live = layout.placement(part, mirrored)
                                update(part, live.copy(
                                    x = (live.x + delta.x / (viewport.width - size.width).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
                                    y = (live.y + delta.y / (viewport.height - size.height).coerceAtLeast(1).toFloat()).coerceIn(0f, 1f),
                                ))
                            }
                        },
                )
            }
            CompositionLocalProvider(LocalHudEditorOverlay provides overlay) {
                val idleAim = remember { mutableFloatStateOf(0f) }
                RoundHud(
                    health = 100, ammo = settings.gun.spec.magazine, magazine = settings.gun.spec.magazine, fireIntervalMs = 100L,
                    automatic = false, shotgunSpread = false, eliminations = 2, seconds = 75L,
                    status = null, reloading = false, reticle = ReticleResult.NO_TARGET,
                    protected = false, firingAllowed = true, hitEvent = 0L,
                    mirrored = mirrored, sight = loadout.sight, aim = idleAim, aiming = false,
                    canAim = true, onAim = {}, onFire = {}, onReload = {}, onMenu = {},
                    grenade = { GrenadeButton(settings.grenade, 1, enabled = true, onThrow = {}) },
                    hudLayout = layout, trainingHeader = if (mode == HudPreviewMode.MATCH) null else practiceHeader,
                    onViewportSizeChanged = { viewport = it },
                )
            }
            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
                if (showTools) {
                    selected?.let { part ->
                        val current = layout.placement(part, mirrored)
                        val label = when {
                            mode == HudPreviewMode.MATCH -> part.label
                            part == HudPart.HEALTH -> "Back"
                            part == HudPart.TIMER -> if (mode == HudPreviewMode.RANGE) "Drill" else "Mode"
                            else -> part.label
                        }
                        Surface(
                            Modifier.align(Alignment.TopCenter).padding(top = 52.dp)
                                .widthIn(max = 440.dp).fillMaxWidth(0.74f),
                            color = AltPalette.WarmCard,
                            shape = TacticalActionShape,
                        ) {
                            Column(Modifier.padding(horizontal = 12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                    TextButton(onClick = { selected = null }) { Text("Done") }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                    Column(Modifier.weight(1f)) {
                                        Text("Size ${(current.scale * 100).roundToInt()}%")
                                        Slider(current.scale, { update(part, current.copy(scale = it)) },
                                            modifier = Modifier.semantics { contentDescription = "Size" },
                                            valueRange = 0.75f..1.35f, colors = sliderColors)
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text("Opacity ${(current.opacity * 100).roundToInt()}%")
                                        Slider(current.opacity, { update(part, current.copy(opacity = it)) },
                                            modifier = Modifier.semantics { contentDescription = "Opacity" },
                                            valueRange = 0.4f..1f, colors = sliderColors)
                                    }
                                }
                            }
                        }
                    }
                    Surface(
                        Modifier.align(Alignment.BottomCenter),
                        color = AltPalette.WarmCard,
                        shape = TacticalActionShape,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            if (overlap) Text("HUD elements overlap", color = AltPalette.ChampagneGold,
                                style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
                            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = onClose) { Text("Cancel") }
                                TextButton(onClick = { layout = HudLayout(); selected = null }) { Text("Reset") }
                                TextButton(onClick = { showTools = false }) { Text("Preview") }
                                Button(onClick = { onSave(layout) }, shape = TacticalActionShape, colors = primaryPillColors()) {
                                    Text("Save")
                                }
                            }
                        }
                    }
                } else {
                    OutlinedButton(
                        onClick = { showTools = true },
                        modifier = Modifier.align(Alignment.BottomCenter),
                        shape = TacticalActionShape,
                        colors = ButtonDefaults.outlinedButtonColors(containerColor = AltPalette.WarmCard),
                    ) { Text("Edit HUD") }
                }
            }
        }
    }
}
