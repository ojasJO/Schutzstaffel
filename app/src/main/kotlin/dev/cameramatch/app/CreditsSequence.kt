package dev.cameramatch.app

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

@Composable
internal fun CreditsSequence(
    context: Context,
    modifier: Modifier,
    onFinished: () -> Unit,
    onMusic: (MusicCue?) -> Unit,
    music: Boolean,
    onToggleMusic: () -> Unit,
) {
    val reducedMotion = gameSettings(context).reducedMotion
    var playbackOverride by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val playing = playbackOverride ?: !reducedMotion
    var showNotices by rememberSaveable { mutableStateOf(false) }
    val roll = rememberScrollState()
    val notices = rememberScrollState()
    val speed = with(LocalDensity.current) { 23.dp.toPx() }
    val finished = roll.maxValue in 1 until Int.MAX_VALUE && !roll.canScrollForward && !roll.isScrollInProgress
    val finish by rememberUpdatedState(onFinished)
    LaunchedEffect(finished, showNotices) {
        if (finished && !showNotices) {
            delay(250)
            finish()
        }
    }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val foreground = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    SideEffect { onMusic(if (music && !showNotices) MusicCue.CREDITS else null) }

    BackHandler(showNotices) { showNotices = false }
    LaunchedEffect(playing, showNotices, speed, foreground) {
        if (!playing || showNotices || !foreground) return@LaunchedEffect
        snapshotFlow { roll.maxValue }.first { it < Int.MAX_VALUE }
        var previous = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val elapsed = (now - previous).coerceAtMost(40_000_000L)
            previous = now
            if (!roll.isScrollInProgress && roll.canScrollForward) {
                roll.scrollBy(speed * elapsed / 1_000_000_000f)
            }
        }
    }

    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (showNotices) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(onClick = { showNotices = false }, shape = TacticalActionShape) {
                    Text("Back to credits")
                }
                CreditHeading("Acknowledgements & licences")
            }
            SettingsCredits(Modifier.weight(1f).verticalScroll(notices))
        } else {
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                val split = maxWidth >= 560.dp
                Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                    if (split) {
                        Box(Modifier.fillMaxHeight().weight(0.95f), contentAlignment = Alignment.Center) {
                            CreditsContours(!reducedMotion && playing && foreground, Modifier.fillMaxSize())
                            CreditsWordmark()
                        }
                        Canvas(Modifier.fillMaxHeight(0.84f).width(1.dp)) {
                            drawLine(Color(0x526F634B), Offset.Zero, Offset(0f, size.height))
                            drawLine(AltPalette.ChampagneGold, Offset(0f, size.height * 0.44f),
                                Offset(0f, size.height * 0.56f))
                        }
                    }
                    val fade = if (reducedMotion) Modifier else Modifier
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            drawRect(
                                Brush.verticalGradient(
                                    0f to Color.Transparent, 0.09f to Color.Black,
                                    0.88f to Color.Black, 1f to Color.Transparent,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                        }
                    Column(
                        Modifier.weight(1.05f).fillMaxHeight().then(fade).verticalScroll(roll)
                            .padding(horizontal = 18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(22.dp),
                    ) {
                        Spacer(Modifier.height(22.dp))
                        if (!split) CreditsWordmark()
                        CreditHeading("Game engineering")
                        CreditName("Nitansh Shankar")
                        CreditName("Ojas Joshi")
                        Spacer(Modifier.height(28.dp))
                        CreditHeading("Computer vision")
                        CreditName("OpenMMLab", "RTMDet model")
                        CreditName("Tencent", "NCNN inference")
                        Spacer(Modifier.height(28.dp))
                        CreditHeading("Art & assets")
                        CreditName("Quaternius", "Training Bay and Eye Drone")
                        CreditName("zees-games", "Weapon parts and source assets")
                        Spacer(Modifier.height(28.dp))
                        CreditHeading("Sound")
                        CreditName("Free Firearm Sound Library", "Weapon recordings")
                        Spacer(Modifier.height(38.dp))
                    }
                }
            }
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth()) {
                HorizontalDivider(color = AltPalette.WarmBorder)
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CreditsAction(
                        label = if (playing) "Pause" else "Play",
                        selected = playing,
                        enabled = !finished,
                        onClick = { playbackOverride = !playing },
                    )
                    CreditsAction(if (music) "Music on" else "Music off", music, onClick = onToggleMusic)
                    Spacer(Modifier.weight(1f))
                    CreditsAction("Acknowledgements & licences", onClick = { showNotices = true })
                    }
                }
        }
    }
}

@Composable
private fun CreditsAction(
    label: String,
    selected: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        shape = TacticalActionShape,
        border = BorderStroke(1.dp, if (selected) AltPalette.HudBorder else AltPalette.WarmBorder),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (selected) AltPalette.ChampagneGold.copy(alpha = 0.08f) else Color.Transparent,
            contentColor = if (selected) AltPalette.ChampagneGold else AltPalette.WarmOffWhite,
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Text(label, textAlign = TextAlign.Center, fontSize = 12.sp)
    }
}

@Composable
internal fun CreditsFinale(onDismiss: () -> Unit) {
    Box(
        Modifier.fillMaxSize().background(Color(0xFF080807))
            .clickable(interactionSource = null, indication = null, onClickLabel = "Return to credits", onClick = onDismiss)
            .safeDrawingPadding().padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CreditsWordmark(64, 12)
            Spacer(Modifier.height(28.dp))
            Text("Thank you for playing.", color = AltPalette.SoftInkMuted, fontSize = 16.sp,
                textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun CreditsWordmark(titleSize: Int = 43, taglineSize: Int = 9) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("ALT REALITY", color = AltPalette.WarmOffWhite, fontFamily = TacticalHeadingFont,
            fontSize = titleSize.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() })
        Text("TOUCH GRASS WITHOUT GOING AFK", color = AltPalette.SoftInkMuted,
            fontSize = taglineSize.sp, letterSpacing = 1.4.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun CreditHeading(label: String) {
    Text(label.uppercase(), modifier = Modifier.semantics { heading() }, color = AltPalette.ChampagneGold,
        fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
}

@Composable
private fun CreditName(name: String, role: String? = null) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(name, color = AltPalette.WarmOffWhite, fontSize = 25.sp, fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center)
        if (role != null) Text(role, color = AltPalette.SoftInkMuted, fontSize = 12.sp,
            textAlign = TextAlign.Center)
    }
}

@Composable
private fun CreditsContours(animate: Boolean, modifier: Modifier) {
    var rotation by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(animate) {
        if (animate) {
            val start = withFrameNanos { it }
            while (true) withFrameNanos { rotation = ((it - start) % 60_000_000_000L) / 60_000_000_000f * 360f }
        }
    }
    Canvas(modifier) {
        val color = AltPalette.ChampagneGold.copy(alpha = 0.14f)
        val radius = size.minDimension * 0.41f
        for (index in 0..2) {
            val r = radius * (1f - index * 0.12f)
            drawArc(color, rotation + index * 51f, 110f, false, center - Offset(r, r),
                Size(r * 2f, r * 2f), style = Stroke(1.dp.toPx()))
            drawArc(color, rotation + 179f + index * 51f, 110f, false, center - Offset(r, r),
                Size(r * 2f, r * 2f), style = Stroke(1.dp.toPx()))
        }
    }
}
