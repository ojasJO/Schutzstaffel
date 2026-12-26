package dev.cameramatch.app

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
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
    val scope = rememberCoroutineScope()
    RangeSession(settings, onBack, onCamera) { gun ->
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
                reloadEnabled = reloadEnd == 0L && ammo < spec.magazine,
                trainingHeader = {
                    val backLabel = stringResource(R.string.back)
                    val cameraLabel = stringResource(R.string.camera_check)
                    Row(
                        Modifier.align(Alignment.TopCenter).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Top,
                    ) {
                        HudPill(strong = true, padding = PaddingValues(0.dp)) {
                            IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = backLabel }) {
                                BackChevronIcon(color = AltPalette.WarmOffWhite, size = 18.dp)
                            }
                        }
                        HudPill(padding = PaddingValues(horizontal = 12.dp, vertical = 7.dp)) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text("Target $targetHp / 100", color = AltPalette.WarmOffWhite,
                                    style = MaterialTheme.typography.labelLarge)
                                val accuracy = if (totalShots == 0) "—" else "${totalHits * 100 / totalShots}%"
                                Text("Accuracy $accuracy" + (lastClearMs?.let { " · ${it / 1000.0}s" } ?: ""),
                                    color = AltPalette.WarmOffWhite, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            RangePicker(gun, onGun)
                            HudPill(strong = true, padding = PaddingValues(0.dp)) {
                                IconButton(onClick = onCamera,
                                    modifier = Modifier.semantics { contentDescription = cameraLabel }) {
                                    AimStepIcon(color = AltPalette.WarmOffWhite, size = 21.dp)
                                }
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
private fun RangePicker(selected: Gun, choose: (Gun) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        HudPill(strong = true, accentBorder = true, padding = PaddingValues(0.dp)) {
            IconButton(onClick = { open = true },
                modifier = Modifier.semantics { contentDescription = "Weapon: ${selected.title}" }) {
                FireReticleIcon(color = AltPalette.ChampagneGold, size = 23.dp)
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.widthIn(min = 198.dp)) {
            for (option in Gun.entries) {
                val spec = WeaponSpec.valueOf(option.name)
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(option.title, style = MaterialTheme.typography.titleSmall)
                            Text("${spec.damage} DMG · ${60_000 / spec.fireIntervalMs} RPM · ${spec.magazine} rounds",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    trailingIcon = if (option == selected) {
                        { Text("Equipped", color = AltPalette.ChampagneGold, style = MaterialTheme.typography.labelSmall) }
                    } else null,
                    onClick = {
                        open = false
                        choose(option)
                    },
                )
            }
        }
    }
}
