package dev.cameramatch.app

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.cameramatch.core.GrenadeSpec
import dev.cameramatch.presentation.Finish
import dev.cameramatch.presentation.Gun
import dev.cameramatch.presentation.Loadout
import dev.cameramatch.presentation.Sight
import dev.cameramatch.presentation.availableMuzzles
import dev.cameramatch.presentation.availableSights
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class Part(val title: String) { GUN("Gun"), FINISH("Skin"), MUZZLE("Muzzle"), SIGHT("Sight"), GRENADE("Grenade") }

private class Option(
    val title: String, val picture: String?, val chosen: Boolean, val note: String? = null, val choose: () -> Unit,
)

/** Choose a gun, its skin, muzzle and sight, and the grenade. The gun itself is drawn by [MenuStage] behind these controls. */
@Composable
internal fun LoadoutControls(
    settings: GameSettings,
    busy: Boolean,
    onChange: (Loadout) -> Unit,
    onGrenade: (GrenadeSpec) -> Unit,
    onShot: () -> Unit,
    onReload: () -> Unit,
    onBack: () -> Unit,
) {
    val loadout = settings.loadout
    var chosenPart by rememberSaveable { mutableStateOf(Part.GUN) }
    val part = chosenPart
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().safeDrawingPadding().padding(start = 12.dp, end = 20.dp, top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val back = stringResource(R.string.back)
            IconButton(onBack, Modifier.size(48.dp).semantics { contentDescription = back }) {
                BackChevronIcon(color = AltPalette.WarmOffWhite, size = 22.dp)
            }
            Column(Modifier.weight(1f)) {
                Text(
                    loadout.gun.title,
                    style = MaterialTheme.typography.headlineMedium,
                    color = AltPalette.WarmOffWhite,
                    modifier = Modifier.semantics { heading() },
                )
                val spec = loadout.gun.spec
                Text(
                    "${spec.damage} damage, ${spec.magazine} rounds, ${spec.roundsPerMinute} a minute, " +
                        (if (spec.loadsSingleRounds) "${spec.reloadStepMs / 1_000f} s per shell" else "${spec.reloadMs / 1_000f} s reload") +
                            if (spec.automatic) " / Hold to fire" else " / Tap to fire",
                    style = MaterialTheme.typography.bodyMedium,
                    color = StageMuted,
                )
            }
        }
        Spacer(Modifier.weight(1f))
        Row(
            Modifier.align(Alignment.End).padding(end = 24.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PreviewAction("Try shot", !busy, onShot) { HudCartridgeIcon(it, 26.dp) }
            PreviewAction("Try reload", !busy, onReload) { HudMagazineIcon(it, 24.dp) }
        }
        Column(
            Modifier.fillMaxWidth()
                .background(Brush.verticalGradient(0f to Color.Transparent, 0.35f to StageBlack.copy(alpha = 0.92f), 1f to StageBlack)),
        ) {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (entry in Part.entries) {
                    PartTab(entry.title, entry == part) { chosenPart = entry }
                }
            }
            AnimatedContent(
                part, transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(90)) }, label = "part",
            ) { shown -> OptionRow(options(shown, settings, onChange, onGrenade)) }
        }
    }
}

private fun options(
    part: Part, settings: GameSettings, onChange: (Loadout) -> Unit, onGrenade: (GrenadeSpec) -> Unit,
): List<Option> {
    val current = settings.loadout
    fun zoom(sight: Sight) = (if (sight.zoom % 1f == 0f) "${sight.zoom.toInt()}" else "${sight.zoom}") + "x zoom"
    return when (part) {
        Part.GUN -> Gun.entries.map {
            Option(it.title, it.picture, it == current.gun, "${it.spec.damage} damage") { onChange(settings.loadouts.getValue(it)) }
        }
        Part.FINISH -> Finish.entries.map {
            Option(it.title, it.picture ?: current.gun.picture, it == current.finish) { onChange(current.copy(finish = it)) }
        }
        Part.MUZZLE -> current.gun.availableMuzzles.map {
            val note = "Fixed muzzle".takeIf { current.gun.availableMuzzles.size == 1 }
            Option(it.title, it.picture, it == current.muzzle, note) { onChange(current.copy(muzzle = it)) }
        }
        Part.SIGHT -> current.gun.availableSights.map {
            val note = if (current.gun.availableSights.size == 1) "Fixed sight" else zoom(it)
            Option(it.title, it.picture, it == current.sight, note) { onChange(current.copy(sight = it)) }
        }
        Part.GRENADE -> GrenadeSpec.entries.map {
            Option(it.title, it.picture, it == settings.grenade, it.note) { onGrenade(it) }
        }
    }
}

@Composable
private fun PreviewAction(label: String, enabled: Boolean, onClick: () -> Unit, icon: @Composable (Color) -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val ink = if (enabled) AltPalette.ChampagneGold else StageMuted.copy(alpha = 0.40f)
    Box(
        Modifier.size(48.dp).clip(TacticalActionShape)
            .background(if (pressed) ink.copy(alpha = 0.20f) else StageBlack.copy(alpha = 0.78f))
            .border(1.dp, ink.copy(alpha = 0.34f), TacticalActionShape)
            .semantics { contentDescription = label }
            .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        icon(ink)
    }
}

@Composable
private fun PartTab(text: String, chosen: Boolean, onClick: () -> Unit) {
    val ink by animateColorAsState(if (chosen) AltPalette.WarmOffWhite else StageMuted.copy(alpha = 0.72f), label = "tab")
    val line by animateDpAsState(if (chosen) 28.dp else 0.dp, label = "line")
    Column(
        Modifier.heightIn(min = 48.dp).clip(TacticalActionShape).selectable(chosen, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = ink)
        Box(Modifier.offset(y = 4.dp).width(line).height(2.5.dp).clip(RoundedCornerShape(2.dp)).background(AltPalette.ChampagneGold))
    }
}

@Composable
private fun OptionRow(options: List<Option>) {
    val list = rememberLazyListState((options.indexOfFirst { it.chosen } - 1).coerceAtLeast(0))
    LazyRow(
        Modifier.fillMaxWidth().selectableGroup(),
        state = list,
        contentPadding = PaddingValues(start = 28.dp, end = 28.dp, top = 6.dp, bottom = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) { items(options, key = { it.title }) { OptionCard(it) { if (!it.chosen) it.choose() } } }
}

@Composable
private fun OptionCard(option: Option, onClick: () -> Unit) {
    val shape = TacticalActionShape
    val edge by animateColorAsState(if (option.chosen) AltPalette.ChampagneGold else Color(0xFF35312B), label = "edge")
    val pattern = option.picture?.startsWith("skins/") == true
    Column(
        Modifier.width(138.dp).clip(shape).background(Color(0xFF1C1A17))
            .border(if (option.chosen) 2.dp else 1.dp, edge, shape)
            .selectable(option.chosen, role = Role.RadioButton, onClick = onClick),
    ) {
        Box(Modifier.fillMaxWidth().height(58.dp), contentAlignment = Alignment.Center) {
            assetPicture(option.picture)?.let {
                Image(
                    it, null,
                    Modifier.fillMaxSize().padding(if (pattern) 0.dp else 7.dp),
                    contentScale = if (pattern) ContentScale.Crop else ContentScale.Fit,
                )
            } ?: if (option.picture == null) {
                Box(Modifier.width(22.dp).height(2.dp).background(StageMuted.copy(alpha = 0.5f)))
            } else Unit
        }
        Column(Modifier.padding(horizontal = 11.dp, vertical = 7.dp)) {
            Text(
                option.title, style = MaterialTheme.typography.labelLarge, color = AltPalette.WarmOffWhite,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            option.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = StageMuted, maxLines = 1) }
        }
    }
}

/** A small picture from the app's assets, decoded away from the screen's thread. */
@Composable
internal fun assetPicture(path: String?): ImageBitmap? {
    val assets = LocalContext.current.assets
    val image by produceState<ImageBitmap?>(null, path) {
        value = path?.let {
            withContext(Dispatchers.IO) { assets.open(it).use(BitmapFactory::decodeStream)?.asImageBitmap() }
        }
    }
    return image
}
