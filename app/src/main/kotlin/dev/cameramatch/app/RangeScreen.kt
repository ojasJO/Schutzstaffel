package dev.cameramatch.app

import dev.cameramatch.vision.SHOTGUN_VIEWPORT_RADIUS
import dev.cameramatch.vision.shotgunSpreadHits
import android.content.Context
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.cameramatch.core.WeaponEffect
import dev.cameramatch.presentation.Gun
import dev.cameramatch.presentation.RangeScene
import dev.cameramatch.presentation.WeaponLayer
import dev.cameramatch.vision.ReticleResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.tan
import kotlin.math.sin

@Composable
internal fun rememberChooseTrainingGun(context: Context, settings: GameSettings): (Gun) -> Unit {
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    return choose@{ gun ->
        if (gun == settings.gun) return@choose
        if (settings.haptics) view.performHapticFeedback(
            if (settings.strongHaptics) HapticFeedbackConstants.LONG_PRESS else HapticFeedbackConstants.VIRTUAL_KEY
        )
        scope.launch { saveLoadout(context, settings.loadouts.getValue(gun)) }
    }
}

/** Offline training in a virtual room. The room, its drone and the gun are drawn together. */
@Composable
internal fun RangeScreen(context: Context, onBack: () -> Unit, onCamera: () -> Unit) {
    val settings = gameSettings(context)
    val onGun = rememberChooseTrainingGun(context, settings)
    val gun = rememberPracticeGun(settings.gun)
    val spec = gun.spec
    var shot by remember { mutableLongStateOf(0L) }
    var hit by remember { mutableLongStateOf(0L) }
    var sessionShots by remember { mutableLongStateOf(0L) }
    var sessionHits by remember { mutableLongStateOf(0L) }
    var yaw by remember { mutableFloatStateOf(0f) }
    var pitch by remember { mutableFloatStateOf(0f) }
    var targetHp by remember { mutableIntStateOf(100) }
    var hitAt by remember { mutableLongStateOf(-1_000L) }
    var firstHitAt by remember { mutableLongStateOf(0L) }
    var lastClearMs by remember { mutableStateOf<Long?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var movingTarget by remember { mutableStateOf(false) }
    var targetX by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(movingTarget, targetHp == 0) {
        if (!movingTarget) targetX = 0f
        if (movingTarget && targetHp > 0) {
            val start = SystemClock.elapsedRealtime()
            while (true) {
                withFrameNanos {
                    targetX = 1.45f * sin((SystemClock.elapsedRealtime() - start) * 2.0 * Math.PI / 3600).toFloat()
                }
            }
        }
    }
    var wantsAim by remember { mutableStateOf(false) }
    // Reloading lowers the gun. The player aims again when ready.
    LaunchedEffect(gun.reloading) { if (gun.reloading) wantsAim = false }
    val aiming = wantsAim && !gun.reloading
    val sight = settings.loadout.sight
    val aim = aimProgress(aiming, sight, null, settings.reducedMotion)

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

    AltRealityTheme {
        Box(Modifier.fillMaxSize().background(AltPalette.SoftBlack)) {
            if (settings.loaded) WeaponLayer(
                modifier = Modifier.fillMaxSize(),
                loadout = settings.loadout,
                mirrored = settings.mirrored,
                reducedMotion = settings.reducedMotion,
                volume = settings.volume,
                haptics = settings.haptics,
                strongHaptics = settings.strongHaptics,
                shot = shot,
                hit = hit,
                reloadEnd = gun.reloadEnd,
                reloadDurationMs = spec.reloadStepMs,
                aiming = aiming,
                range = RangeScene(yaw, pitch, targetHp == 0, hitAt, targetX),
            )
            Box(Modifier.fillMaxSize().pointerInput(sight) {
                detectDragGestures { change, drag ->
                    change.consume()
                    // The picture follows the finger, so a zoomed view turns more slowly.
                    val degreesPerPixel = 50f / size.height.coerceAtLeast(1) / (1f + (sight.zoom - 1f) * aim.value)
                    yaw = (yaw + drag.x * degreesPerPixel).coerceIn(-27f, 27f)
                    pitch = (pitch - drag.y * degreesPerPixel).coerceIn(-15f, 16f)
                }
            })
            val zoom = 1f + (sight.zoom - 1f) * aim.value
            val spread = if (spec.effect == WeaponEffect.SPREAD) {
                RangeScene.targetPlaneOffset(SHOTGUN_VIEWPORT_RADIUS, zoom)
            } else 0.0
            val hasTarget = targetHp > 0 && aimHits(yaw, pitch, spread, targetX)
            RoundHud(
                health = 100,
                ammo = gun.ammo,
                magazine = spec.magazine,
                fireIntervalMs = spec.fireIntervalMs,
                automatic = spec.automatic,
                shotgunSpread = spec.effect == WeaponEffect.SPREAD,
                eliminations = 0,
                seconds = 0,
                status = feedback ?: if (sessionShots == 0L && yaw == 0f && pitch == 0f) "Drag to look around" else null,
                reloading = gun.reloading,
                reticle = if (hasTarget) ReticleResult.VISIBLE_PERSON else ReticleResult.NO_TARGET,
                protected = false,
                firingAllowed = gun.canFire,
                hitEvent = hit,
                mirrored = settings.mirrored,
                sight = sight,
                aim = aim,
                aiming = aiming,
                canAim = !gun.reloading,
                onAim = { wantsAim = !wantsAim },
                onFire = fire@{
                    if (!gun.fire()) return@fire
                    shot++
                    sessionShots++
                    if (!hasTarget) {
                        feedback = "Miss"
                        return@fire
                    }
                    val now = SystemClock.elapsedRealtime()
                    hit++
                    sessionHits++
                    hitAt = now
                    if (firstHitAt == 0L) firstHitAt = now
                    val damage = minOf(targetHp, spec.damage)
                    targetHp -= damage
                    feedback = when {
                        targetHp == 0 -> "Target down  −$damage"
                        spec.effect == WeaponEffect.CONCUSS -> "Concussed  −$damage"
                        spec.effect == WeaponEffect.FLINCH -> "Flinch  −$damage"
                        else -> "−$damage"
                    }
                    if (targetHp == 0) lastClearMs = now - firstHitAt
                },
                onReload = gun::reload,
                onMenu = onBack,
                reloadDeadlineMs = gun.reloadEnd,
                reloadDurationMs = spec.reloadStepMs,
                hudLayout = settings.hudLayout,
                reloadEnabled = gun.canReload,
                trainingHeader = {
                    TrainingHudHeader(settings, onBack, onCamera, cameraMode = false, choose = onGun) {
                        HudPill(padding = PaddingValues(horizontal = 12.dp, vertical = 7.dp)) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("Target $targetHp / 100", color = AltPalette.WarmOffWhite,
                                    style = MaterialTheme.typography.labelLarge)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { movingTarget = !movingTarget }) {
                                        Text(if (movingTarget) "Moving" else "Stationary")
                                    }
                                    TextButton(onClick = {
                                        targetHp = 100
                                        firstHitAt = 0
                                        lastClearMs = null
                                        feedback = null
                                        yaw = 0f
                                        pitch = 0f
                                        sessionShots = 0
                                        sessionHits = 0
                                        hitAt = -1_000L
                                        gun.reset()
                                    }) { Text("Reset") }
                                }
                                val accuracy = if (sessionShots == 0L) "–" else "${sessionHits * 100 / sessionShots}%"
                                Text(
                                    "Accuracy $accuracy" + (lastClearMs?.let { "  Last ${"%.1f".format(it / 1000.0)} s" } ?: ""),
                                    color = AltPalette.WarmOffWhite, style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                },
            )
        }
    }
}

private fun aimHits(yaw: Float, pitch: Float, spread: Double, targetX: Float): Boolean {
    val horizontal = Math.toRadians(yaw.toDouble())
    val vertical = Math.toRadians(pitch.toDouble())
    val x = RangeScene.TARGET_DISTANCE * tan(horizontal) - targetX
    val y = RangeScene.TARGET_DISTANCE * tan(vertical) / cos(horizontal)
    fun onTarget(dx: Double, dy: Double): Boolean =
        (x + dx) * (x + dx) + (y + dy) * (y + dy) <= RangeScene.TARGET_RADIUS * RangeScene.TARGET_RADIUS
    return if (spread > 0) shotgunSpreadHits(spread, ::onTarget) else onTarget(0.0, 0.0)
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
            GunPicture(selected, Modifier.size(width = 42.dp, height = 28.dp))
        }
    }
    if (!open) return

    var preview by remember { mutableStateOf(selected) }
    val spec = preview.spec
    val ink = AltPalette.WarmOffWhite
    val accent = AltPalette.ChampagneGold
    Dialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).widthIn(max = 570.dp).fillMaxWidth(),
            color = StagePanel,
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
                    LazyColumn(
                        Modifier.weight(1.25f).heightIn(max = 232.dp).selectableGroup(),
                        state = rememberLazyListState((selected.ordinal - 2).coerceAtLeast(0)),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        items(Gun.entries) { gun ->
                            val highlighted = gun == preview
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp).clip(TacticalActionShape)
                                    .background(if (highlighted) accent.copy(alpha = 0.2f) else Color.Transparent)
                                    .selectable(selected = highlighted, role = Role.RadioButton, onClick = { preview = gun })
                                    .padding(horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                GunPicture(gun, Modifier.size(width = 52.dp, height = 24.dp))
                                Text(gun.title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                                if (gun == selected) Text("Equipped", color = accent, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    Column(
                        Modifier.weight(1f).heightIn(max = 232.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        GunPicture(preview, Modifier.fillMaxWidth().height(48.dp))
                        Text(preview.title, fontFamily = TacticalHeadingFont, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        for ((label, value) in listOf("Damage" to spec.damage, "Rounds a minute" to spec.roundsPerMinute, "Magazine" to spec.magazine)) {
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
private fun GunPicture(gun: Gun, modifier: Modifier) {
    val picture = assetPicture(gun.picture)
    Box(modifier) { if (picture != null) Image(picture, null, Modifier.fillMaxSize()) }
}
