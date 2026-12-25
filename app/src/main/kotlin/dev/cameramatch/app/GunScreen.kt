package dev.cameramatch.app

import android.content.Context
import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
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
            Row(
                modifier = Modifier.fillMaxSize().padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GunPreview(
                    settings = settings,
                    modifier = Modifier.weight(1.35f).fillMaxHeight(),
                )
                GunSelector(
                    context = context,
                    selected = settings.gun,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
        } else {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                GunPreview(settings, Modifier.fillMaxWidth().aspectRatio(1.6f))
                GunSelector(context, settings.gun, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun GunPreview(settings: GameSettings, modifier: Modifier) {
    var shot by remember { mutableLongStateOf(0L) }
    var reloadEnd by remember(settings.gun) { mutableLongStateOf(0L) }
    var reloadProgress by remember(settings.gun) { mutableFloatStateOf(0f) }

    LaunchedEffect(reloadEnd) {
        if (reloadEnd > 0L) {
            val total = 2_000f
            while (true) {
                val left = reloadEnd - SystemClock.elapsedRealtime()
                if (left <= 0L) break
                reloadProgress = (1f - left / total).coerceIn(0f, 1f)
                delay(16)
            }
            reloadEnd = 0L
            reloadProgress = 0f
        } else {
            reloadProgress = 0f
        }
    }

    val animatedProgress by animateFloatAsState(
        targetValue = reloadProgress,
        animationSpec = tween(durationMillis = if (settings.reducedMotion) 0 else 60),
        label = "gunReloadProgress",
    )

    val stageShape = RoundedCornerShape(22.dp)
    val stageBg = Brush.radialGradient(
        colors = listOf(Color(0xFF221F1A), AltPalette.SoftBlack),
    )

    Surface(
        modifier = modifier,
        shape = stageShape,
        color = AltPalette.SoftBlack,
        border = BorderStroke(1.dp, AltPalette.ChampagneGold.copy(alpha = 0.28f)),
    ) {
        Box(Modifier.fillMaxSize().background(stageBg)) {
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

            // Selected gun nameplate — top corner opposite the weapon silhouette
            Column(
                modifier = Modifier
                    .align(if (settings.mirrored) Alignment.TopEnd else Alignment.TopStart)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalAlignment = if (settings.mirrored) Alignment.End else Alignment.Start,
            ) {
                Text(
                    text = settings.gun.title,
                    style = MaterialTheme.typography.headlineSmall,
                    color = AltPalette.WarmOffWhite,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (reloadEnd > 0L) "Reloading…" else "Cosmetic finish · same stats",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (reloadEnd > 0L) AltPalette.ChampagneGold else AltPalette.WarmOffWhite.copy(alpha = 0.6f),
                    maxLines = 1,
                )
            }

            // Compact preview controls anchored cleanly at the bottom
            Row(
                modifier = Modifier
                    .align(if (settings.mirrored) Alignment.BottomEnd else Alignment.BottomStart)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StageActionButton(
                    text = "Fire",
                    primary = true,
                    enabled = reloadEnd == 0L,
                ) { shot++ }
                StageActionButton(
                    text = "Reload",
                    primary = false,
                    enabled = reloadEnd == 0L,
                ) { reloadEnd = SystemClock.elapsedRealtime() + 2_000L }
            }

            // Hairline reload progress bar along the bottom edge
            if (reloadEnd > 0L) {
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(AltPalette.WarmOffWhite.copy(alpha = 0.14f)),
                ) {
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(animatedProgress)
                            .background(AltPalette.ChampagneGold),
                    )
                }
            }
        }
    }
}

@Composable
private fun StageActionButton(
    text: String,
    primary: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(999.dp),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 0.dp),
        colors = if (primary) {
            ButtonDefaults.buttonColors(
                containerColor = AltPalette.WarmOffWhite,
                contentColor = AltPalette.SoftBlack,
                disabledContainerColor = AltPalette.WarmOffWhite.copy(alpha = 0.25f),
                disabledContentColor = AltPalette.SoftBlack.copy(alpha = 0.45f),
            )
        } else {
            ButtonDefaults.buttonColors(
                containerColor = AltPalette.HudSurfaceStrong,
                contentColor = AltPalette.WarmOffWhite,
                disabledContainerColor = AltPalette.HudSurface.copy(alpha = 0.4f),
                disabledContentColor = AltPalette.WarmOffWhite.copy(alpha = 0.35f),
            )
        },
        border = if (primary) null else BorderStroke(1.dp, AltPalette.ChampagneGold.copy(alpha = 0.45f)),
        modifier = Modifier.heightIn(min = 44.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
private fun GunSelector(context: Context, selected: Gun, modifier: Modifier) {
    val scope = rememberCoroutineScope()
    val pairs = Gun.entries.chunked(2)

    Column(
        modifier = modifier.selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        for (pair in pairs) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (gun in pair) {
                    val chosen = gun == selected
                    GunOptionCard(
                        title = gun.title,
                        selected = chosen,
                        modifier = Modifier.weight(1f),
                        onClick = { scope.launch { saveGun(context, gun) } },
                    )
                }
            }
        }
        Spacer(Modifier.height(0.dp))
    }
}

@Composable
private fun GunOptionCard(
    title: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        shape = shape,
        color = if (selected) AltPalette.SoftBlack else AltPalette.WarmCard,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) AltPalette.ChampagneGold else AltPalette.WarmBorder,
        ),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = if (selected) AltPalette.WarmOffWhite else AltPalette.SoftBlack,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(
                        if (selected) AltPalette.ChampagneGold else AltPalette.WarmBorder.copy(alpha = 0.8f),
                    ),
            )
        }
    }
}
