package dev.cameramatch.app

import android.content.Context
import android.os.PowerManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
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

private val Context.gameSettings by preferencesDataStore("game_settings")
private val mirroredKey = booleanPreferencesKey("mirrored")
private val motionKey = booleanPreferencesKey("reduced_motion")
private val strongerHapticKey = booleanPreferencesKey("strong_haptics")
private val hapticKey = booleanPreferencesKey("haptic")
private val volumeKey = floatPreferencesKey("volume")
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
    val settingsScroll = rememberScrollState()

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
            GameplaySettings(context, Modifier.weight(1f).verticalScroll(settingsScroll))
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
private fun GameplaySettings(context: Context, modifier: Modifier) {
    val settings = gameSettings(context)
    val scope = rememberCoroutineScope()
    var editHud by remember { mutableStateOf(false) }
    if (editHud) HudLayoutEditor(settings.hudLayout, settings.mirrored, { editHud = false }) { layout ->
        scope.launch { context.gameSettings.edit { it[hudLayoutKey] = layout.encode() } }
        editHud = false
    }

    var dragging by remember { mutableStateOf(false) }
    var volume by remember(settings.volume) { mutableFloatStateOf(settings.volume) }
    val displayVolume = if (dragging) volume else settings.volume
    var musicVolume by remember(settings.musicVolume) { mutableFloatStateOf(settings.musicVolume) }

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.material3.Button(
                onClick = { editHud = true },
                shape = TacticalActionShape,
                colors = primaryPillColors(),
            ) { Text("Customize HUD") }
            val view = androidx.compose.ui.platform.LocalView.current
            androidx.compose.material3.OutlinedButton(
                enabled = settings.haptics,
                shape = TacticalActionShape,
                onClick = {
                    val strong = !settings.strongHaptics
                    view.performHapticFeedback(if (strong) android.view.HapticFeedbackConstants.LONG_PRESS
                        else android.view.HapticFeedbackConstants.CLOCK_TICK)
                    scope.launch { context.gameSettings.edit { it[strongerHapticKey] = strong } }
                },
            ) { Text(if (settings.strongHaptics) "Intensity: Strong" else "Intensity: Light") }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val twoColumns = maxWidth >= 560.dp
            val mirrorCard: @Composable (Modifier) -> Unit = { m ->
                SettingToggleCard(
                    modifier = m,
                    title = "Mirror controls",
                    subtitle = "Place Fire and Reload on the left side.",
                    checked = settings.mirrored,
                    onCheckedChange = { scope.launch { context.gameSettings.edit { p -> p[mirroredKey] = it } } },
                )
            }
            val motionCard: @Composable (Modifier) -> Unit = { m ->
                SettingToggleCard(
                    modifier = m,
                    title = "Reduced motion",
                    subtitle = "Soften recoil and screen transitions.",
                    checked = settings.reducedMotion,
                    onCheckedChange = { scope.launch { context.gameSettings.edit { p -> p[motionKey] = it } } },
                )
            }
            val hapticsCard: @Composable (Modifier) -> Unit = { m ->
                SettingToggleCard(
                    modifier = m,
                    title = "Haptics",
                    subtitle = "Feedback for controls and combat.",
                    checked = settings.haptics,
                    onCheckedChange = { scope.launch { context.gameSettings.edit { p -> p[hapticKey] = it } } },
                )
            }
            val volumeCard: @Composable (Modifier) -> Unit = { m ->
                Surface(
                    modifier = m.height(88.dp),
                    shape = TacticalActionShape,
                    color = AltPalette.WarmCard,
                    border = BorderStroke(1.dp, AltPalette.WarmBorder),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.Top,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "Game volume",
                                style = MaterialTheme.typography.titleMedium,
                                color = AltPalette.WarmOffWhite,
                            )
                            Text(
                                "${(displayVolume * 100).toInt()}%",
                                style = MaterialTheme.typography.labelLarge,
                                color = AltPalette.SoftInkMuted,
                            )
                        }
                        Slider(
                            value = displayVolume,
                            onValueChange = {
                                dragging = true
                                volume = it
                            },
                            onValueChangeFinished = {
                                val result = volume
                                dragging = false
                                scope.launch { context.gameSettings.edit { p -> p[volumeKey] = result } }
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = AltPalette.ChampagneGold,
                                activeTrackColor = AltPalette.ChampagneGold,
                                inactiveTrackColor = AltPalette.WarmBorder,
                            ),
                        )
                    }
                }
            }

            if (twoColumns) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        mirrorCard(Modifier.weight(1f))
                        hapticsCard(Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        motionCard(Modifier.weight(1f))
                        volumeCard(Modifier.weight(1f))
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    mirrorCard(Modifier.fillMaxWidth())
                    motionCard(Modifier.fillMaxWidth())
                    hapticsCard(Modifier.fillMaxWidth())
                    volumeCard(Modifier.fillMaxWidth())
                }
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth().height(88.dp),
            shape = TacticalActionShape,
            color = AltPalette.WarmCard,
            border = BorderStroke(1.dp, AltPalette.WarmBorder),
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Music volume", style = MaterialTheme.typography.titleMedium, color = AltPalette.WarmOffWhite)
                    Text("${(musicVolume * 100).toInt()}%", style = MaterialTheme.typography.labelLarge,
                        color = AltPalette.SoftInkMuted)
                }
                Slider(
                    value = musicVolume,
                    onValueChange = { musicVolume = it },
                    onValueChangeFinished = {
                        val result = musicVolume
                        scope.launch { context.gameSettings.edit { it[musicVolumeKey] = result } }
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = AltPalette.ChampagneGold, activeTrackColor = AltPalette.ChampagneGold,
                        inactiveTrackColor = AltPalette.WarmBorder,
                    ),
                )
            }
        }

    }
}

@Composable
private fun SettingToggleCard(
    modifier: Modifier = Modifier,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Surface(
        modifier = modifier.height(88.dp),
        shape = TacticalActionShape,
        color = AltPalette.WarmCard,
        border = BorderStroke(1.dp, AltPalette.WarmBorder),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 58.dp)
                .semantics(mergeDescendants = true) {}
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = AltPalette.WarmOffWhite,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = AltPalette.SoftInkMuted,
                )
            }
            Switch(
                modifier = Modifier.align(Alignment.CenterVertically),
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
