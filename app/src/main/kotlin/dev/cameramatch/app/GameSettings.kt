package dev.cameramatch.app

import android.content.Context
import android.os.PowerManager
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.cameramatch.core.GrenadeSpec
import dev.cameramatch.presentation.Gun
import dev.cameramatch.presentation.Loadout
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.Locale

private val Context.gameSettings by preferencesDataStore("game_settings")
private val mirroredKey = booleanPreferencesKey("mirrored")
private val motionKey = booleanPreferencesKey("reduced_motion")
private val strongerHapticKey = booleanPreferencesKey("strong_haptics")
private val hapticKey = booleanPreferencesKey("haptic")
private val volumeKey = floatPreferencesKey("volume")
private val hitSoundKey = booleanPreferencesKey("hit_sound")
private val musicVolumeKey = floatPreferencesKey("music_volume")
private val hudLayoutKey = stringPreferencesKey("hud_layout")
private val gunKey = stringPreferencesKey("gun")
private val grenadeKey = stringPreferencesKey("grenade")
private val loadoutKeys = Gun.entries.associateWith { stringPreferencesKey("loadout_${it.name}") }

// The last known settings, so that a new screen does not first draw the defaults.
private var latest = GameSettings()

internal data class GameSettings(
    val mirrored: Boolean = false,
    val reducedMotion: Boolean = false,
    val haptics: Boolean = false,
    val volume: Float = 0.65f,
    val loadouts: Map<Gun, Loadout> = Gun.entries.associateWith(::Loadout),
    val gun: Gun = Gun.RIFLE,
    val hudLayout: HudLayout = HudLayout(),
    val strongHaptics: Boolean = false,
    val loaded: Boolean = false,
    val hitSound: Boolean = true,
    val musicVolume: Float = 0.30f,
    val grenade: GrenadeSpec = GrenadeSpec.FRAG,
) {
    val loadout get() = loadouts.getValue(gun)
}

/** Saves how a gun is set up and makes it the gun to play with. */
internal suspend fun saveLoadout(context: Context, loadout: Loadout) {
    context.gameSettings.edit {
        it[gunKey] = loadout.gun.name
        it[loadoutKeys.getValue(loadout.gun)] = loadout.withSupportedParts().saved()
    }
}

internal suspend fun saveGrenade(context: Context, grenade: GrenadeSpec) {
    context.gameSettings.edit { it[grenadeKey] = grenade.name }
}

@Composable
internal fun gameSettings(context: Context): GameSettings {
    val flow = remember(context) {
        context.gameSettings.data.map { saved ->
            GameSettings(
                mirrored = saved[mirroredKey] ?: false,
                reducedMotion = saved[motionKey] ?: false,
                haptics = saved[hapticKey] ?: false,
                volume = (saved[volumeKey] ?: 0.65f).coerceIn(0f, 1f),
                loadouts = loadoutKeys.mapValues { (gun, key) -> Loadout.restore(gun, saved[key]) },
                gun = Gun.saved(saved[gunKey]),
                hudLayout = HudLayout.decode(saved[hudLayoutKey]),
                strongHaptics = saved[strongerHapticKey] ?: false,
                loaded = true,
                hitSound = saved[hitSoundKey] ?: true,
                musicVolume = (saved[musicVolumeKey] ?: 0.30f).coerceIn(0f, 1f),
                grenade = GrenadeSpec.entries.firstOrNull { it.name == saved[grenadeKey] } ?: GrenadeSpec.FRAG,
            )
        }.catch { if (it is IOException) emit(latest.takeIf { it.loaded } ?: GameSettings(loaded = true)) else throw it }.onEach { latest = it }
    }
    return flow.collectAsState(initial = latest).value
}

@Composable
internal fun SettingsScreen(
    context: Context,
    reducedMotion: Boolean,
    onBack: () -> Unit,
    onMusic: (MusicCue?) -> Unit,
) {
    var finale by rememberSaveable { mutableStateOf(false) }
    var rollVersion by rememberSaveable { mutableIntStateOf(0) }
    val dismissFinale = {
        rollVersion++
        finale = false
    }
    BackHandler(finale, onBack = dismissFinale)
    val fadeMs = if (reducedMotion) 0 else 650
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().safeDrawingPadding()
                .semantics { if (finale) hideFromAccessibility() },
        ) {
            SubScreenFrame(
                title = stringResource(R.string.settings),
                centered = true,
                onBack = onBack,
            ) {
                GameSettingsPanel(context, rollVersion, onMusic) { finale = true }
            }
        }
        AnimatedVisibility(finale, enter = fadeIn(tween(fadeMs)), exit = fadeOut(tween(fadeMs))) {
            CreditsFinale(dismissFinale)
        }
    }
}

@Composable
private fun GameSettingsPanel(
    context: Context,
    rollVersion: Int,
    onMusic: (MusicCue?) -> Unit,
    onCreditsFinished: () -> Unit,
) {
    var showCredits by rememberSaveable { mutableStateOf(false) }
    var creditsMusic by rememberSaveable { mutableStateOf(true) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.align(Alignment.CenterHorizontally).selectableGroup()) {
            SettingsTab(stringResource(R.string.settings_gameplay), !showCredits) { showCredits = false }
            SettingsTab(stringResource(R.string.credits_title), showCredits) { showCredits = true }
        }
        if (showCredits) {
            key(rollVersion) {
                CreditsSequence(
                    context, Modifier.weight(1f), onCreditsFinished, onMusic,
                    music = creditsMusic, onToggleMusic = { creditsMusic = !creditsMusic },
                )
            }
        } else {
            SideEffect { onMusic(MusicCue.HOME) }
            GameplaySettings(context, Modifier.weight(1f))
        }
    }
}

@Composable
private fun SettingsTab(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier.heightIn(min = 48.dp)
            .selectable(selected, interactionSource = null, indication = null, role = Role.Tab, onClick = onClick)
            .drawBehind {
                if (selected) {
                    val stroke = 2.dp.toPx()
                    val y = size.height - stroke / 2
                    drawLine(AltPalette.ChampagneGold, Offset(0f, y), Offset(size.width, y), stroke)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            modifier = Modifier.padding(horizontal = 22.dp, vertical = 12.dp),
            color = if (selected) AltPalette.ChampagneGold else AltPalette.SoftInkMuted,
            style = MaterialTheme.typography.titleSmall,
        )
    }
}

@Composable
internal fun QuickGameplaySettings(context: Context, mode: HudPreviewMode = HudPreviewMode.MATCH, onClose: () -> Unit) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = AltPalette.SoftBlack) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 16.dp, vertical = 4.dp)) {
                MenuScreenHeader("Game settings", onBack = onClose, centered = true)
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    GameplaySettings(context, Modifier, mode)
                }
            }
        }
    }
}

@Composable
private fun GameplaySettings(context: Context, modifier: Modifier, mode: HudPreviewMode = HudPreviewMode.MATCH) {
    val settings = gameSettings(context)
    val scope = rememberCoroutineScope()
    var editHud by remember { mutableStateOf(false) }
    if (editHud) HudLayoutEditor(settings.hudLayout, settings, mode, { editHud = false }) { layout ->
        scope.launch { context.gameSettings.edit { it[hudLayoutKey] = layout.encode() } }
        editHud = false
    }

    val view = LocalView.current
    val customize: @Composable () -> Unit = {
        Button(
            onClick = { editHud = true },
            modifier = Modifier.semantics { contentDescription = "Customize HUD" },
            shape = TacticalActionShape,
            colors = primaryPillColors(),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
        ) { Text("Customize HUD", style = MaterialTheme.typography.labelMedium) }
    }
    val controls: @Composable (Modifier, Boolean) -> Unit = { panel, heading ->
        GameplaySection("Controls", panel, heading, action = customize) {
            GameplayToggle("Mirror controls", settings.mirrored) {
                scope.launch { context.gameSettings.edit { p -> p[mirroredKey] = it } }
            }
            GameplayDivider()
            GameplayToggle("Reduced motion", settings.reducedMotion) {
                scope.launch { context.gameSettings.edit { p -> p[motionKey] = it } }
            }
            GameplayDivider()
            GameplayRow("Haptics") {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        enabled = settings.haptics,
                        shape = TacticalActionShape,
                        modifier = Modifier.semantics { contentDescription = "Haptic intensity" },
                        onClick = {
                            val strong = !settings.strongHaptics
                            view.performHapticFeedback(if (strong) HapticFeedbackConstants.LONG_PRESS
                                else HapticFeedbackConstants.CLOCK_TICK)
                            scope.launch { context.gameSettings.edit { it[strongerHapticKey] = strong } }
                        },
                    ) { Text(if (settings.strongHaptics) "Strong" else "Light") }
                    GameplaySwitch("Haptics", settings.haptics) {
                        scope.launch { context.gameSettings.edit { p -> p[hapticKey] = it } }
                    }
                }
            }
        }
    }
    val audio: @Composable (Modifier, Boolean) -> Unit = { panel, heading ->
        GameplaySection("Audio", panel, heading) {
            GameplayVolume("Game volume", settings.volume) { value ->
                scope.launch { context.gameSettings.edit { it[volumeKey] = value } }
            }
            GameplayDivider()
            GameplayVolume("Music volume", settings.musicVolume) { value ->
                scope.launch { context.gameSettings.edit { it[musicVolumeKey] = value } }
            }
            GameplayDivider()
            GameplayToggle("Hit confirmation sound", settings.hitSound) {
                scope.launch { context.gameSettings.edit { p -> p[hitSoundKey] = it } }
            }
        }
    }

    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        val panelWidth = Modifier.widthIn(max = 1000.dp).fillMaxWidth()
        if (maxWidth >= 600.dp) {
            Row(panelWidth, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                controls(Modifier.weight(1f), true)
                audio(Modifier.weight(1f), true)
            }
        } else {
            var section by rememberSaveable { mutableIntStateOf(0) }
            val tabs: @Composable () -> Unit = {
                SettingsTab("Controls", section == 0) { section = 0 }
                SettingsTab("Audio", section == 1) { section = 1 }
            }
            val page: @Composable (Modifier) -> Unit = { panel ->
                if (section == 0) controls(panel, false) else audio(panel, false)
            }
            if (maxHeight < 224.dp && maxWidth >= 440.dp) {
                Row(panelWidth, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.selectableGroup()) { tabs() }
                    page(Modifier.weight(1f))
                }
            } else {
                Column(panelWidth, horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.selectableGroup()) { tabs() }
                    page(Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun GameplaySection(
    title: String,
    modifier: Modifier,
    showHeading: Boolean,
    action: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(modifier) {
        if (showHeading || action != null) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showHeading) {
                    Text(
                        title.uppercase(Locale.ROOT),
                        modifier = Modifier.semantics { heading() },
                        color = AltPalette.ChampagneGold,
                        style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 1.6.sp),
                    )
                }
                action?.invoke()
            }
        }
        Surface(
            shape = TacticalActionShape,
            color = AltPalette.WarmCard,
            border = BorderStroke(1.dp, AltPalette.WarmBorder),
        ) {
            Column(Modifier.padding(horizontal = 14.dp)) { content() }
        }
    }
}

@Composable
private fun GameplayDivider() {
    HorizontalDivider(color = AltPalette.WarmBorder)
}

@Composable
private fun GameplayRow(title: String, control: @Composable () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = AltPalette.WarmOffWhite)
        control()
    }
}

@Composable
private fun GameplayToggle(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    GameplayRow(title) { GameplaySwitch(title, checked, onCheckedChange) }
}

@Composable
private fun GameplaySwitch(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Switch(
        modifier = Modifier.semantics { contentDescription = title },
        checked = checked,
        onCheckedChange = onCheckedChange,
        colors = SwitchDefaults.colors(
            checkedThumbColor = AltPalette.SoftBlack,
            checkedTrackColor = AltPalette.ChampagneGold,
            checkedBorderColor = AltPalette.ChampagneGold,
            uncheckedThumbColor = AltPalette.SoftInkMuted,
            uncheckedTrackColor = AltPalette.WarmElevated,
            uncheckedBorderColor = AltPalette.WarmBorder,
        ),
    )
}

@Composable
private fun GameplayVolume(title: String, saved: Float, onSave: (Float) -> Unit) {
    var value by remember(saved) { mutableFloatStateOf(saved) }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1.1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = AltPalette.WarmOffWhite)
            Text(
                "${(value * 100).toInt()}%",
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                color = AltPalette.SoftInkMuted,
            )
        }
        Slider(
            modifier = Modifier.weight(1f).semantics { contentDescription = title },
            value = value,
            onValueChange = { value = it },
            onValueChangeFinished = { onSave(value) },
            colors = SliderDefaults.colors(
                thumbColor = AltPalette.ChampagneGold,
                activeTrackColor = AltPalette.ChampagneGold,
                inactiveTrackColor = AltPalette.WarmBorder,
            ),
        )
    }
}

@Composable
internal fun thermalQuality(context: Context): Boolean {
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    var status by remember(power) { mutableIntStateOf(power?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE) }
    var reduced by remember { mutableStateOf(false) }
    DisposableEffect(power) {
        val listener = PowerManager.OnThermalStatusChangedListener { status = it }
        power?.addThermalStatusListener(context.mainExecutor, listener)
        onDispose { power?.removeThermalStatusListener(listener) }
    }
    LaunchedEffect(status) {
        if (status >= PowerManager.THERMAL_STATUS_MODERATE) reduced = true
        else if (reduced && status <= PowerManager.THERMAL_STATUS_LIGHT) {
            delay(30_000)
            reduced = false
        }
    }
    return reduced
}
