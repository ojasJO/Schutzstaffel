package dev.cameramatch.app

import dev.cameramatch.vision.BLAST_VIEWPORT_RADIUS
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
import dev.cameramatch.core.GrenadeSpec
import dev.cameramatch.core.WeaponEffect
import dev.cameramatch.presentation.Gun
import dev.cameramatch.presentation.RangeScene
import dev.cameramatch.presentation.WeaponLayer
import dev.cameramatch.vision.ReticleResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.hypot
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
    var quickSettings by remember { mutableStateOf(false) }
    var showDrills by remember { mutableStateOf(false) }
    if (quickSettings) QuickGameplaySettings(context, HudPreviewMode.RANGE) { quickSettings = false }
    val reduceEffects = settings.reducedMotion || thermalQuality(context)
    val onGun = rememberChooseTrainingGun(context, settings)
    val gun = rememberPracticeGun(settings.gun)
    val spec = gun.spec
    var shot by remember { mutableLongStateOf(0L) }
    var impacts by remember { mutableStateOf(emptyList<RangeImpact>()) }
    var hitDamage by remember { mutableIntStateOf(0) }
    var eliminated by remember { mutableStateOf(false) }
    var hit by remember { mutableLongStateOf(0L) }
    var sessionShots by remember { mutableLongStateOf(0L) }
    var sessionHits by remember { mutableLongStateOf(0L) }
    var yaw by remember { mutableFloatStateOf(0f) }
    var pitch by remember { mutableFloatStateOf(0f) }
    var targetHp by remember { mutableIntStateOf(100) }
    var hitAt by remember { mutableLongStateOf(-1_000L) }
    var downAt by remember { mutableLongStateOf(-1_000L) }
    var respawnAt by remember { mutableLongStateOf(-1_000L) }
    var firstHitAt by remember { mutableLongStateOf(0L) }
    var lastClearMs by remember { mutableStateOf<Long?>(null) }
    var showLookHint by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(4_000L)
        showLookHint = false
    }
    var feedback by remember { mutableStateOf<String?>(null) }
    val records = remember(context) { context.getSharedPreferences("range_drills", Context.MODE_PRIVATE) }
    var best by remember { mutableIntStateOf(records.getInt("best", 0)) }
    var drillEnd by remember { mutableLongStateOf(0L) }
    var drillSeconds by remember { mutableIntStateOf(0) }
    var drillScore by remember { mutableIntStateOf(0) }
    var drillFinished by remember { mutableStateOf(false) }
    LaunchedEffect(drillEnd) {
        while (drillEnd > 0) {
            val remaining = drillEnd - SystemClock.elapsedRealtime()
            if (remaining <= 0) {
                drillEnd = 0
                drillSeconds = 0
                drillFinished = true
                if (drillScore > best) {
                    best = drillScore
                    records.edit().putInt("best", best).apply()
                }
                break
            }
            drillSeconds = ((remaining + 999) / 1000).toInt()
            delay(100)
        }
    }
    var movingTarget by remember { mutableStateOf(false) }
    var targetX by remember { mutableFloatStateOf(0f) }
    var blindUntil by remember { mutableLongStateOf(0L) }
    LaunchedEffect(movingTarget, targetHp == 0) {
        if (!movingTarget) targetX = 0f
        if (movingTarget && targetHp > 0) {
            var last = SystemClock.elapsedRealtime()
            var flown = 0L
            while (true) {
                withFrameNanos {
                    val frame = SystemClock.elapsedRealtime()
                    // A blinded drone stops where it is.
                    if (frame >= blindUntil) flown += frame - last
                    last = frame
                    targetX = 1.45f * sin(flown * 2.0 * Math.PI / 3600).toFloat()
                }
            }
        }
    }
    var grenades by remember { mutableIntStateOf(GrenadeSpec.PER_LIFE) }
    var smokeUntil by remember { mutableLongStateOf(0L) }
    var resets by remember { mutableIntStateOf(0) }
    val stage = remember { GrenadeStage() }
    val sounds = rememberGrenadeSounds(context, settings)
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
            respawnAt = SystemClock.elapsedRealtime()
        }
    }
    LaunchedEffect(shot, stage.blast) {
        if (feedback != null) {
            delay(650)
            feedback = null
        }
    }

    fun damageTarget(amount: Int): Int {
        val now = SystemClock.elapsedRealtime()
        hitAt = now
        if (firstHitAt == 0L) firstHitAt = now
        val damage = minOf(targetHp, amount)
        targetHp -= damage
        eliminated = targetHp == 0
        if (eliminated) {
            downAt = now
            if (drillEnd > 0 && now < drillEnd) drillScore++
            lastClearMs = now - firstHitAt
        }
        hitDamage = damage
        return damage
    }
    LaunchedEffect(stage.thrownAt, resets) {
        val grenade = stage.thrown ?: return@LaunchedEffect
        delay(stage.thrownAt + GrenadeSpec.FUSE_MS - SystemClock.elapsedRealtime())
        val now = SystemClock.elapsedRealtime()
        val zoom = 1f + (sight.zoom - 1f) * aim.value
        val caught = targetHp > 0 && GrenadeSpec.smokeDensity(smokeUntil, now) < 1f && blastHits(yaw, pitch, zoom, targetX)
        when (grenade) {
            GrenadeSpec.SMOKE -> smokeUntil = now + grenade.effectMs
            GrenadeSpec.FLASH -> {
                if (caught) blindUntil = now + grenade.effectMs
                feedback = if (caught) "Drone blinded" else "Miss"
            }
            GrenadeSpec.FRAG -> feedback = if (caught) {
                damageTarget(grenade.damage)
                hit++
                null
            } else "Miss"
        }
        stage.explode(grenade, own = true)
        delay(PRACTICE_REFILL_MS)
        grenades = GrenadeSpec.PER_LIFE
    }
    var smokeClock by remember { mutableLongStateOf(0L) }
    LaunchedEffect(smokeUntil) {
        do withFrameNanos { smokeClock = SystemClock.elapsedRealtime() } while (smokeClock < smokeUntil)
    }
    val smoke = GrenadeSpec.smokeDensity(smokeUntil, smokeClock)
    GrenadeCues(stage, sounds, settings.haptics, incoming = false, flashed = false)

    AltRealityTheme {
        Box(Modifier.fillMaxSize().background(AltPalette.SoftBlack)) {
            if (settings.loaded) WeaponLayer(
                modifier = Modifier.fillMaxSize(),
                loadout = settings.loadout,
                mirrored = settings.mirrored,
                reducedMotion = reduceEffects,
                volume = settings.volume,
                haptics = settings.haptics,
                strongHaptics = settings.strongHaptics,
                shot = shot,
                hit = hit,
                hitSound = settings.hitSound,
                reloadEnd = gun.reloadEnd,
                reloadDurationMs = spec.reloadStepMs,
                aiming = aiming,
                range = RangeScene(yaw, pitch, targetHp == 0, hitAt, targetX, downAt, respawnAt),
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
            val hasTarget = targetHp > 0 && smoke < 1f && aimHits(yaw, pitch, spread, targetX)
            RangeImpacts(impacts, yaw, pitch, zoom, reduceEffects)
            RoundHud(
                health = 100,
                ammo = gun.ammo,
                magazine = spec.magazine,
                fireIntervalMs = spec.fireIntervalMs,
                automatic = spec.automatic,
                shotgunSpread = spec.effect == WeaponEffect.SPREAD,
                eliminations = 0,
                seconds = 0,
                status = feedback ?: if (showLookHint && sessionShots == 0L && stage.thrownAt == 0L && yaw == 0f && pitch == 0f) "Drag to look around" else null,
                reloading = gun.reloading,
                reticle = if (hasTarget) ReticleResult.VISIBLE_PERSON else ReticleResult.NO_TARGET,
                protected = false,
                firingAllowed = !quickSettings && !showDrills && gun.canFire,
                hitEvent = hit,
                hitDamage = hitDamage,
                eliminated = eliminated,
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
                    val now = SystemClock.elapsedRealtime()
                    rangeImpact(yaw, pitch, targetX, hasTarget, now)?.let {
                        impacts = appendRangeImpact(impacts, it)
                    }
                    if (!hasTarget) {
                        feedback = if (smoke == 1f) "Nobody can hit through the smoke" else "Miss"
                        return@fire
                    }
                    hit++
                    sessionHits++
                    damageTarget(spec.damage)
                },
                onReload = gun::reload,
                onMenu = onBack,
                reloadDeadlineMs = gun.reloadEnd,
                reloadDurationMs = spec.reloadStepMs,
                hudLayout = settings.hudLayout,
                reloadEnabled = gun.canReload,
                grenade = {
                    GrenadeButton(settings.grenade, grenades, enabled = !quickSettings && !showDrills) {
                        if (grenades > 0) {
                            grenades--
                            stage.toss(settings.grenade)
                        }
                    }
                },
                overlay = { GrenadeLayer(stage, smoke, 0f, settings.mirrored, settings.reducedMotion) },
                trainingHeader = {
                    TrainingHudHeader(
                        settings, onBack, onCamera, cameraMode = false, choose = onGun,
                        onSettings = { quickSettings = true },
                        drills = {
                            DrillMenu(
                                expanded = showDrills,
                                onExpandedChange = { showDrills = it },
                                running = drillEnd > 0,
                                finished = drillFinished,
                                movingTarget = movingTarget,
                                best = best,
                                accuracy = if (sessionShots > 0) sessionHits * 100 / sessionShots else null,
                                lastClearMs = lastClearMs,
                                onStart = {
                                    drillScore = 0
                                    drillFinished = false
                                    drillSeconds = 30
                                    drillEnd = SystemClock.elapsedRealtime() + 30_000L
                                    movingTarget = true
                                    targetHp = 100
                                    firstHitAt = 0
                                    sessionShots = 0
                                    sessionHits = 0
                                    gun.reset()
                                },
                                onToggleTarget = { movingTarget = !movingTarget },
                                onReset = {
                                    drillEnd = 0
                                    drillFinished = false
                                    targetHp = 100
                                    firstHitAt = 0
                                    lastClearMs = null
                                    feedback = null
                                    yaw = 0f
                                    pitch = 0f
                                    sessionShots = 0
                                    sessionHits = 0
                                    hitAt = -1_000L
                                    downAt = -1_000L
                                    respawnAt = -1_000L
                                    gun.reset()
                                    stage.clear()
                                    grenades = GrenadeSpec.PER_LIFE
                                    smokeUntil = 0
                                    blindUntil = 0
                                    resets++
                                    impacts = emptyList()
                                    eliminated = false
                                },
                            )
                        },
                    ) {
                        val score = if (drillEnd > 0 || drillFinished) {
                            "${drillSeconds}s  ·  $drillScore / $best best"
                        } else "Target $targetHp / 100"
                        TrainingReadout(score)
                    }
                },
            )
        }
    }
}

private const val PRACTICE_REFILL_MS = 3_000L

/** Where the crosshair points beside the target, in metres at its distance. */
private fun aimOffset(yaw: Float, pitch: Float, targetX: Float): Pair<Double, Double> {
    val horizontal = Math.toRadians(yaw.toDouble())
    val vertical = Math.toRadians(pitch.toDouble())
    return Pair(
        RangeScene.TARGET_DISTANCE * tan(horizontal) - targetX,
        RangeScene.TARGET_DISTANCE * tan(vertical) / cos(horizontal),
    )
}

private fun blastHits(yaw: Float, pitch: Float, zoom: Float, targetX: Float): Boolean {
    val (x, y) = aimOffset(yaw, pitch, targetX)
    return hypot(x, y) <= RangeScene.targetPlaneOffset(BLAST_VIEWPORT_RADIUS, zoom)
}

private fun aimHits(yaw: Float, pitch: Float, spread: Double, targetX: Float): Boolean {
    val (x, y) = aimOffset(yaw, pitch, targetX)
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
    onSettings: () -> Unit,
    drills: (@Composable () -> Unit)? = null,
    readout: @Composable () -> Unit,
) {
    val backLabel = stringResource(R.string.back)
    val modeLabel = stringResource(if (cameraMode) R.string.range else R.string.camera_check)
    val trainingLayout = settings.hudLayout
    HudPiece(trainingLayout, HudPart.TRAINING_BACK, settings.mirrored) {
        IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = backLabel }) {
            BackChevronIcon(color = AltPalette.WarmOffWhite, size = 18.dp)
        }
    }
    HudPiece(trainingLayout, HudPart.TIMER, settings.mirrored, content = readout)
    HudPiece(trainingLayout, HudPart.TRAINING_MENU, settings.mirrored) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            drills?.invoke()
            RangePicker(settings.gun, choose)
            IconButton(onClick = onSwitchMode, modifier = Modifier.semantics { contentDescription = modeLabel }) {
                if (cameraMode) FireReticleIcon(color = AltPalette.WarmOffWhite, size = 21.dp)
                else AimStepIcon(color = AltPalette.WarmOffWhite, size = 21.dp)
            }
            IconButton(onClick = onSettings, modifier = Modifier.semantics { contentDescription = "Game settings" }) {
                SettingsLineIcon(AltPalette.WarmOffWhite, 22.dp)
            }
        }
    }
}

@Composable
internal fun TrainingReadout(text: String) {
    Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        OutlinedHudText(text, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun DrillMenuButton(expanded: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.semantics { contentDescription = "Range drills" }) {
        androidx.compose.foundation.Canvas(Modifier.size(22.dp)) {
            val ink = if (expanded) AltPalette.ChampagneGold else AltPalette.WarmOffWhite
            val stroke = 1.5.dp.toPx()
            val dial = center.copy(y = size.height * 0.58f)
            drawCircle(ink, radius = size.width * 0.32f, center = dial,
                style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
            drawLine(ink, dial, dial.copy(y = size.height * 0.40f), stroke)
            drawLine(ink, center.copy(x = size.width * 0.38f, y = size.height * 0.10f),
                center.copy(x = size.width * 0.62f, y = size.height * 0.10f), stroke)
            drawLine(ink, center.copy(y = size.height * 0.10f), center.copy(y = size.height * 0.26f), stroke)
        }
    }
}

@Composable
private fun DrillMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    running: Boolean,
    finished: Boolean,
    movingTarget: Boolean,
    best: Int,
    accuracy: Long?,
    lastClearMs: Long?,
    onStart: () -> Unit,
    onToggleTarget: () -> Unit,
    onReset: () -> Unit,
) {
    Box {
        DrillMenuButton(expanded, onClick = { onExpandedChange(!expanded) })
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            modifier = Modifier.widthIn(min = 204.dp),
            shape = TacticalActionShape,
            containerColor = StagePanel,
        ) {
            Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 6.dp)) {
                Text("Range drills", color = AltPalette.WarmOffWhite, style = MaterialTheme.typography.titleSmall)
                val stats = listOfNotNull("Best $best", accuracy?.let { "Accuracy $it%" },
                    lastClearMs?.let { "Clear ${it / 1000.0}s" })
                Text(stats.joinToString("  ·  "), color = AltPalette.SoftInkMuted, style = MaterialTheme.typography.labelSmall)
            }
            HorizontalDivider(color = AltPalette.WarmBorder)
            DropdownMenuItem(
                text = {
                    Text(if (running) "Restart 30s drill" else if (finished) "Retry 30s drill" else "Start 30s drill",
                        color = AltPalette.ChampagneGold)
                },
                onClick = { onExpandedChange(false); onStart() },
            )
            DropdownMenuItem(
                text = { Text("Target motion") },
                trailingIcon = { Text(if (movingTarget) "Moving" else "Stationary", color = AltPalette.SoftInkMuted) },
                onClick = { onToggleTarget() },
            )
            DropdownMenuItem(
                text = { Text("Reset range") },
                onClick = { onExpandedChange(false); onReset() },
            )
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
