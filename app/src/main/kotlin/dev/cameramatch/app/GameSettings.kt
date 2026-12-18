package dev.cameramatch.app

import android.content.Context
import android.os.PowerManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.IOException

private val Context.gameSettings by preferencesDataStore("game_settings")
private val mirroredKey = booleanPreferencesKey("mirrored")
private val motionKey = booleanPreferencesKey("reduced_motion")
private val hapticKey = booleanPreferencesKey("haptic")
private val volumeKey = floatPreferencesKey("volume")

internal data class GameSettings(val mirrored: Boolean = false, val reducedMotion: Boolean = false,
    val haptics: Boolean = false, val volume: Float = 0.65f)

@Composable
internal fun gameSettings(context: Context): GameSettings {
    val flow = remember(context) {
        context.gameSettings.data.map {
            GameSettings(it[mirroredKey] ?: false, it[motionKey] ?: false, it[hapticKey] ?: false,
                (it[volumeKey] ?: 0.65f).coerceIn(0f, 1f))
        }.catch { if (it is IOException) emit(GameSettings()) else throw it }
    }
    return flow.collectAsState(initial = GameSettings()).value
}

@Composable
internal fun GameSettingsPanel(context: Context) {
    val settings = gameSettings(context)
    val scope = rememberCoroutineScope()
    Toggle("Mirror controls", settings.mirrored) { scope.launch { context.gameSettings.edit { p -> p[mirroredKey] = it } } }
    Toggle("Reduced motion", settings.reducedMotion) { scope.launch { context.gameSettings.edit { p -> p[motionKey] = it } } }
    Toggle("Haptics", settings.haptics) { scope.launch { context.gameSettings.edit { p -> p[hapticKey] = it } } }
    var dragging by remember { mutableStateOf(false) }
    var volume by remember(settings.volume) { mutableFloatStateOf(settings.volume) }
    Text("Game volume")
    Slider(value = if (dragging) volume else settings.volume, onValueChange = { dragging = true; volume = it },
        onValueChangeFinished = {
            val result = volume
            dragging = false
            scope.launch { context.gameSettings.edit { p -> p[volumeKey] = result } }
        })
}

@Composable
private fun Toggle(label: String, checked: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = set)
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
