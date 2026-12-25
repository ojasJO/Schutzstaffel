package dev.cameramatch.app

import android.content.Context
import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.cameramatch.presentation.Gun
import dev.cameramatch.presentation.WeaponLayer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Choose a gun and try its shot and reload. The choice changes looks and sound only. */
@Composable
internal fun GunPanel(context: Context) {
    val settings = gameSettings(context)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth >= 560.dp) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                GunPreview(settings, Modifier.weight(1.25f).fillMaxHeight())
                GunList(context, settings.gun, Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()))
            }
        } else {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                GunPreview(settings, Modifier.fillMaxWidth().aspectRatio(1.6f))
                GunList(context, settings.gun, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun GunPreview(settings: GameSettings, modifier: Modifier) {
    var shot by remember { mutableLongStateOf(0L) }
    var reloadEnd by remember(settings.gun) { mutableLongStateOf(0L) }
    LaunchedEffect(reloadEnd) {
        if (reloadEnd > 0) {
            delay(reloadEnd - SystemClock.elapsedRealtime())
            reloadEnd = 0
        }
    }
    Box(modifier.clip(RoundedCornerShape(18.dp)).background(AltPalette.SoftInkMuted)) {
        WeaponLayer(
            modifier = Modifier.fillMaxSize(),
            gun = settings.gun,
            mirrored = settings.mirrored,
            reducedMotion = settings.reducedMotion,
            volume = settings.volume,
            haptics = settings.haptics,
            shot = shot,
            reloadEnd = reloadEnd,
        )
        Row(
            Modifier.align(if (settings.mirrored) Alignment.TopEnd else Alignment.TopStart).padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PreviewButton("Try shot", reloadEnd == 0L) { shot++ }
            PreviewButton("Try reload", reloadEnd == 0L) { reloadEnd = SystemClock.elapsedRealtime() + 2_000 }
        }
    }
}

@Composable
private fun PreviewButton(text: String, enabled: Boolean, onClick: () -> Unit) {
    HudPill {
        TextButton(onClick, Modifier.heightIn(min = 48.dp), enabled) {
            Text(
                text,
                color = AltPalette.WarmOffWhite.copy(alpha = if (enabled) 1f else 0.45f),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Composable
private fun GunList(context: Context, selected: Gun, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    Column(modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (pair in Gun.entries.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (gun in pair) {
                val chosen = gun == selected
                Surface(
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp))
                        .selectable(chosen, role = Role.RadioButton) { scope.launch { saveGun(context, gun) } },
                    shape = RoundedCornerShape(14.dp),
                    color = if (chosen) AltPalette.SoftBlack else AltPalette.WarmCard,
                    border = BorderStroke(1.dp, if (chosen) AltPalette.ChampagneGold else AltPalette.WarmBorder),
                ) {
                    Box(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
                        Text(
                            gun.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (chosen) AltPalette.WarmOffWhite else AltPalette.SoftBlack,
                        )
                    }
                }
            }
            if (pair.size == 1) Box(Modifier.weight(1f))
        }
    }
}
