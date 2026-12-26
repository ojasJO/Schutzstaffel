package dev.cameramatch.app

import android.content.Context
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.cameramatch.core.WeaponEffect
import dev.cameramatch.core.WeaponSpec
import dev.cameramatch.presentation.Gun
import dev.cameramatch.presentation.RangeScene
import dev.cameramatch.presentation.WeaponLayer
import dev.cameramatch.vision.ReticleResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.tan

/** Offline training. The world, animated drone and gun share the same Filament scene. */
@Composable
internal fun GunPanel(context: Context, onBack: () -> Unit, onCamera: () -> Unit) {
    val settings = gameSettings(context)
    RangeSession(settings, onBack, onCamera, rememberChooseTrainingGun(context, settings))
}

@Composable
internal fun rememberChooseTrainingGun(context: Context, settings: GameSettings): (Gun) -> Unit {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    return choose@{ gun ->
        if (gun == settings.gun) return@choose
        if (settings.haptics) view.performHapticFeedback(
            if (settings.strongHaptics) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.VIRTUAL_KEY
        )
        scope.launch { saveGun(context, gun) }
    }
}

@Composable
private fun RangeSession(
    settings: GameSettings,
    onBack: () -> Unit,
    onCamera: () -> Unit,
    onGun: (Gun) -> Unit,
) {
    val gun = settings.gun
    val spec = WeaponSpec.valueOf(gun.name)
    var ammo by remember(gun) { mutableIntStateOf(spec.magazine) }
    var nextFireAt by remember(gun) { mutableLongStateOf(0L) }
    var reloadEnd by remember(gun) { mutableLongStateOf(0L) }
    var shot by remember { mutableLongStateOf(0L) }
    var hit by remember { mutableLongStateOf(0L) }
    var yaw by remember { mutableFloatStateOf(0f) }
    var pitch by remember { mutableFloatStateOf(0f) }
    var targetHp by remember { mutableIntStateOf(100) }
    var hitAt by remember { mutableLongStateOf(-1_000L) }
    var totalShots by remember { mutableIntStateOf(0) }
    var totalHits by remember { mutableIntStateOf(0) }
    var firstHitAt by remember { mutableLongStateOf(0L) }
    var lastClearMs by remember { mutableStateOf<Long?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(gun, nextFireAt) {
        if (nextFireAt == 0L) return@LaunchedEffect
        delay((nextFireAt - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        nextFireAt = 0
    }
    LaunchedEffect(gun, reloadEnd) {
        if (reloadEnd == 0L) return@LaunchedEffect
        delay((reloadEnd - SystemClock.elapsedRealtime()).coerceAtLeast(0))
        ammo = spec.magazine
        reloadEnd = 0
    }
    LaunchedEffect(targetHp == 0) {
        if (targetHp == 0) {
            delay(950)
            targetHp = 100
            firstHitAt = 0
        }
    }
    LaunchedEffect(shot) {
        if (feedback != null) {
            delay(650)
            feedback = null
        }
    }

    AltRealityHudTheme {
        Box(Modifier.fillMaxSize().background(AltPalette.SoftBlack)) {
            WeaponLayer(
                modifier = Modifier.fillMaxSize(),
                gun = gun,
                mirrored = settings.mirrored,
                reducedMotion = settings.reducedMotion,
                volume = settings.volume,
                haptics = settings.haptics,
                strongHaptics = settings.strongHaptics,
                shot = shot,
                hit = hit,
                reloadEnd = reloadEnd,
                range = RangeScene(yaw, pitch, targetHp == 0, hitAt),
                reloadDurationMs = spec.reloadMs,
            )
            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                detectDragGestures { change, drag ->
                    change.consume()
                    val degreesPerPixel = 50f / size.height.coerceAtLeast(1)
                    yaw = (yaw + drag.x * degreesPerPixel).coerceIn(-27f, 27f)
                    pitch = (pitch - drag.y * degreesPerPixel).coerceIn(-15f, 16f)
                }
            })
            val hasTarget = targetHp > 0 && aimHits(yaw, pitch)
            RoundHud(
                health = 100,
                ammo = ammo,
                magazine = spec.magazine,
                fireIntervalMs = spec.fireIntervalMs,
                shotgunSpread = gun == Gun.SHOTGUN,
                eliminations = 0,
                seconds = 0,
                status = feedback ?: if (shot == 0L && yaw == 0f && pitch == 0f) "Drag to aim" else null,
                reloading = reloadEnd > 0,
                reticle = if (hasTarget) ReticleResult.VISIBLE_PERSON else ReticleResult.NO_TARGET,
                protected = false,
                firingAllowed = reloadEnd == 0L && ammo > 0,
                hitEvent = hit,
                mirrored = settings.mirrored,
                onFire = fire@{
                    val now = SystemClock.elapsedRealtime()
                    if (reloadEnd > 0 || now < nextFireAt || ammo == 0) return@fire
                    shot++
                    totalShots++
                    ammo--
                    nextFireAt = now + spec.fireIntervalMs
                    if (ammo == 0) reloadEnd = now + spec.reloadMs
                    if (!hasTarget) {
                        feedback = "Miss"
                        return@fire
                    }
                    hit++
                    totalHits++
                    hitAt = now
                    if (firstHitAt == 0L) firstHitAt = now
                    val damage = minOf(targetHp, spec.damage)
                    targetHp -= damage
                    feedback = when {
                        targetHp == 0 -> "Target down · −$damage"
                        spec.effect == WeaponEffect.CONCUSS -> "Concussed · −$damage"
                        spec.effect == WeaponEffect.JAM -> "Jammed · −$damage"
                        spec.effect == WeaponEffect.FLINCH -> "Flinch · −$damage"
                        else -> "−$damage"
                    }
                    if (targetHp == 0) lastClearMs = now - firstHitAt
                },
                onReload = {
                    if (reloadEnd == 0L && ammo < spec.magazine) {
                        reloadEnd = SystemClock.elapsedRealtime() + spec.reloadMs
                    }
                },
                onMenu = onBack,
                reloadDeadlineMs = reloadEnd,
                reloadDurationMs = spec.reloadMs,
                hudLayout = settings.hudLayout,
                reloadEnabled = reloadEnd == 0L && ammo < spec.magazine,
                trainingHeader = {
                    TrainingHudHeader(settings, onBack, onCamera, cameraMode = false, choose = onGun) {
                        HudPill(padding = PaddingValues(horizontal = 12.dp, vertical = 7.dp)) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("Target $targetHp / 100", color = AltPalette.WarmOffWhite,
                                    style = MaterialTheme.typography.labelLarge)
                                val accuracy = if (totalShots == 0) "-" else "${totalHits * 100 / totalShots}%"
                                Text("Accuracy $accuracy" + (lastClearMs?.let { " / ${it / 1000.0}s" } ?: ""),
                                    color = AltPalette.WarmOffWhite, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                },
            )
        }
    }
}

private fun aimHits(yaw: Float, pitch: Float): Boolean {
    val horizontal = Math.toRadians(yaw.toDouble())
    val vertical = Math.toRadians(pitch.toDouble())
    val x = RangeScene.TARGET_DISTANCE * tan(horizontal)
    val y = RangeScene.TARGET_DISTANCE * tan(vertical) / cos(horizontal)
    return x * x + y * y <= RangeScene.TARGET_RADIUS * RangeScene.TARGET_RADIUS
}

@Composable
internal fun BoxScope.TrainingHudHeader(
    settings: GameSettings,
    onBack: () -> Unit,
    onSwitchMode: () -> Unit,
    cameraMode: Boolean,
    choose: (Gun) -> Unit,
    readout: @Composable () -> Unit,
) {
    val backLabel = stringResource(R.string.back)
    val modeLabel = stringResource(if (cameraMode) R.string.range else R.string.camera_check)
    HudPiece(settings.hudLayout, HudPart.HEALTH, settings.mirrored) {
        HudPill(strong = true, padding = PaddingValues(0.dp)) {
            IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = backLabel }) {
                BackChevronIcon(color = AltPalette.WarmOffWhite, size = 18.dp)
            }
        }
    }
    HudPiece(settings.hudLayout, HudPart.TIMER, settings.mirrored, content = readout)
    HudPiece(settings.hudLayout, HudPart.MENU, settings.mirrored) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            RangePicker(settings.gun, choose)
            HudPill(strong = true, padding = PaddingValues(0.dp)) {
                IconButton(onClick = onSwitchMode, modifier = Modifier.semantics { contentDescription = modeLabel }) {
                    if (cameraMode) FireReticleIcon(color = AltPalette.WarmOffWhite, size = 21.dp)
                    else AimStepIcon(color = AltPalette.WarmOffWhite, size = 21.dp)
                }
            }
        }
    }
}

@Composable
private fun RangePicker(selected: Gun, choose: (Gun) -> Unit) {
    var open by remember { mutableStateOf(false) }
    HudPill(strong = true, accentBorder = true, padding = PaddingValues(0.dp)) {
        IconButton(
            onClick = { open = true },
            modifier = Modifier.semantics { contentDescription = "Weapon: ${selected.title}" },
        ) {
            LoadoutIcon(selected, AltPalette.ChampagneGold)
        }
    }
    if (!open) return

    var preview by remember { mutableStateOf(selected) }
    val spec = WeaponSpec.valueOf(preview.name)
    val ink = AltPalette.WarmOffWhite
    val accent = AltPalette.ChampagneGold
    Dialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).widthIn(max = 570.dp).fillMaxWidth(),
            color = Color(0xFF171819),
            contentColor = ink,
            shape = TacticalActionShape,
            border = BorderStroke(1.dp, ink.copy(alpha = 0.24f)),
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("LOADOUT", fontFamily = TacticalHeadingFont, fontWeight = FontWeight.Bold,
                        fontSize = 23.sp, letterSpacing = 1.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { open = false }) { Text("Close", color = ink) }
                }
                HorizontalDivider(color = ink.copy(alpha = 0.16f))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    Column(
                        Modifier.weight(1.25f).heightIn(max = 232.dp).verticalScroll(rememberScrollState()).selectableGroup(),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        for (gun in Gun.entries) {
                            val highlighted = gun == preview
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp).clip(TacticalActionShape)
                                    .background(if (highlighted) accent.copy(alpha = 0.2f) else Color.Transparent)
                                    .selectable(selected = highlighted, role = Role.RadioButton, onClick = { preview = gun })
                                    .padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                LoadoutIcon(gun, if (highlighted) accent else ink)
                                Text(gun.title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                                if (gun == selected) Text("Equipped", color = accent, fontSize = 10.sp)
                            }
                        }
                    }
                    Column(
                        Modifier.weight(1f).heightIn(max = 232.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LoadoutIcon(preview, accent, Modifier.size(width = 92.dp, height = 36.dp))
                        Text(preview.title, fontFamily = TacticalHeadingFont, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        for ((label, value) in listOf("Damage" to spec.damage, "RPM" to (60_000 / spec.fireIntervalMs).toInt(), "Magazine" to spec.magazine)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(label, style = MaterialTheme.typography.labelMedium)
                                Text(value.toString(), style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"))
                            }
                        }
                        Button(
                            onClick = { choose(preview); open = false },
                            enabled = preview != selected,
                            modifier = Modifier.fillMaxWidth(),
                            shape = TacticalActionShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = accent, contentColor = AltPalette.SoftBlack,
                                disabledContainerColor = ink.copy(alpha = 0.10f), disabledContentColor = ink.copy(alpha = 0.70f),
                            ),
                        ) { Text(if (preview == selected) "Equipped" else "Equip") }
                    }
                }
            }
        }
    }
}

@Composable
private fun LoadoutIcon(gun: Gun, ink: Color, modifier: Modifier = Modifier.size(width = 28.dp, height = 18.dp)) {
    val sidearm = gun == Gun.PISTOL || gun == Gun.REVOLVER
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val receiverStart = if (sidearm) 0.18f else 0.28f
        val receiverEnd = if (sidearm) 0.81f else 0.68f
        drawRect(ink, Offset(w * receiverStart, h * 0.25f), Size(w * (receiverEnd - receiverStart), h * 0.27f))
        if (!sidearm) {
            drawRect(ink, Offset(w * 0.05f, h * 0.32f), Size(w * 0.25f, h * 0.19f))
            val muzzle = if (gun == Gun.SMG || gun == Gun.PROJECTOR) 0.86f else 0.98f
            drawRect(ink, Offset(w * 0.66f, h * 0.33f), Size(w * (muzzle - 0.66f), h * 0.10f))
        }
        drawPath(Path().apply {
            moveTo(w * receiverStart, h * 0.46f)
            lineTo(w * (receiverStart + 0.18f), h * 0.46f)
            lineTo(w * (receiverStart + 0.11f), h * 0.84f)
            lineTo(w * (receiverStart - 0.02f), h * 0.84f)
            close()
        }, ink)
        if (gun == Gun.SNIPER || gun == Gun.REVOLVER || gun == Gun.PROJECTOR) {
            drawRect(ink, Offset(w * 0.42f, h * 0.10f), Size(w * 0.19f, h * 0.10f))
        }
    }
}
