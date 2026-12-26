package dev.cameramatch.app

import android.content.Context
import android.os.PowerManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.cameramatch.presentation.Gun
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.IOException

private val Context.gameSettings by preferencesDataStore("game_settings")
private val mirroredKey = booleanPreferencesKey("mirrored")
private val motionKey = booleanPreferencesKey("reduced_motion")
private val strongerHapticKey = booleanPreferencesKey("strong_haptics")
private val hapticKey = booleanPreferencesKey("haptic")
private val volumeKey = floatPreferencesKey("volume")
private val hudLayoutKey = stringPreferencesKey("hud_layout")
private val gunKey = stringPreferencesKey("gun")

internal data class GameSettings(
    val mirrored: Boolean = false,
    val reducedMotion: Boolean = false,
    val haptics: Boolean = false,
    val volume: Float = 0.65f,
    val gun: Gun = Gun.RIFLE,
    val hudLayout: HudLayout = HudLayout(),
    val strongHaptics: Boolean = false,
)

internal suspend fun saveGun(context: Context, gun: Gun) {
    context.gameSettings.edit { it[gunKey] = gun.name }
}

@Composable
internal fun gameSettings(context: Context): GameSettings {
    val flow = remember(context) {
        context.gameSettings.data.map {
            GameSettings(
                it[mirroredKey] ?: false,
                it[motionKey] ?: false,
                it[hapticKey] ?: false,
                (it[volumeKey] ?: 0.65f).coerceIn(0f, 1f),
                Gun.saved(it[gunKey]),
                HudLayout.decode(it[hudLayoutKey]),
                it[strongerHapticKey] ?: false,
            )
        }.catch { if (it is IOException) emit(GameSettings()) else throw it }
    }
    return flow.collectAsState(initial = GameSettings()).value
}

@Composable
internal fun GameSettingsPanel(context: Context) {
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

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                color = AltPalette.SoftBlack,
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
                                thumbColor = AltPalette.SoftBlack,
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
                    color = AltPalette.SoftBlack,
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
                    checkedThumbColor = AltPalette.WarmOffWhite,
                    checkedTrackColor = AltPalette.SoftBlack,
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
