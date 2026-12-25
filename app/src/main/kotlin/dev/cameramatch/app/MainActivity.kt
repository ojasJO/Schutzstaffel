package dev.cameramatch.app

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    private var cameraPermission by mutableStateOf(CameraPermission.Request)
    private var introCompleted by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        introCompleted = getPreferences(MODE_PRIVATE).getBoolean("intro_seen", false)
        setContent {
            val requestCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                getPreferences(MODE_PRIVATE).edit().putBoolean("camera_permission_answered", true).apply()
                refreshCameraPermission()
            }
            LaunchedEffect(Unit) {
                VisionRuntime.prewarm(this@MainActivity)
            }
            AltRealityMenuTheme {
                GameShell(
                    activity = this,
                    showIntro = !introCompleted,
                    onFinishIntro = {
                        getPreferences(MODE_PRIVATE).edit().putBoolean("intro_seen", true).apply()
                        introCompleted = true
                    },
                    cameraPermission = cameraPermission,
                    requestCamera = { requestCamera.launch(Manifest.permission.CAMERA) },
                    openSettings = ::openAppSettings,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshCameraPermission()
        hideStatusBar()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            VisionRuntime.release()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideStatusBar()
    }

    private fun hideStatusBar() {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.statusBars())
    }

    private fun refreshCameraPermission() {
        val permission = Manifest.permission.CAMERA
        cameraPermission = when {
            !packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA) -> CameraPermission.Unavailable
            checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED -> CameraPermission.Granted
            shouldShowRequestPermissionRationale(permission) -> CameraPermission.Retry
            getPreferences(MODE_PRIVATE).getBoolean("camera_permission_answered", false) -> CameraPermission.Settings
            else -> CameraPermission.Request
        }
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
    }
}

private enum class Route(val label: Int) {
    Home(R.string.app_name),
    Local(R.string.play_together),
    Guide(R.string.how_to_play),
    Guns(R.string.guns),
    Settings(R.string.settings),
    CameraCheck(R.string.camera_check),
    MockMatch(R.string.app_name),
}

internal enum class CameraPermission { Request, Retry, Settings, Granted, Unavailable }

@Composable
private fun GameShell(
    activity: ComponentActivity,
    showIntro: Boolean,
    onFinishIntro: () -> Unit,
    cameraPermission: CameraPermission,
    requestCamera: () -> Unit,
    openSettings: () -> Unit,
) {
    val settings = gameSettings(activity)
    var route by rememberSaveable { mutableStateOf(Route.Home) }
    val goHome = { route = Route.Home }
    BackHandler(enabled = !showIntro && route != Route.Home, onBack = goHome)

    if (showIntro) {
        FirstLaunchIntro(onComplete = onFinishIntro)
        return
    }

    if (route == Route.CameraCheck && cameraPermission == CameraPermission.Granted) {
        CameraDiagnostic(activity, goHome)
        return
    }
    if (BuildConfig.DEBUG && route == Route.MockMatch) {
        MockMatchScreen(onExit = goHome)
        return
    }
    if (route == Route.Local) {
        MatchScreen(
            activity = activity,
            online = false,
            permission = cameraPermission,
            requestCamera = requestCamera,
            openSettings = openSettings,
            goHome = goHome,
            onOpenMock = if (BuildConfig.DEBUG) ({ route = Route.MockMatch }) else null,
        )
        return
    }

    val animMs = if (settings.reducedMotion) 0 else 220
    Crossfade(targetState = route, animationSpec = tween(animMs), label = "route") { active ->
        MenuBackdrop(showArchitecturalArt = active == Route.Home) {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
                val wide = maxWidth >= 640.dp
                when (active) {
                    Route.Home -> HomeScreen(
                        wide = wide,
                        open = { route = it },
                    )
                    Route.Guide -> HowToPlayScreen(
                        onBack = goHome,
                        onPlay = { route = Route.Local },
                    )
                    Route.Guns -> SubScreenFrame(
                        title = stringResource(R.string.gun_collection),
                        subtitle = stringResource(R.string.gun_collection_note),
                        onBack = goHome,
                    ) {
                        GunPanel(activity)
                    }
                    Route.Settings -> SubScreenFrame(
                        title = stringResource(R.string.settings),
                        subtitle = "Tune controls, motion, and sound for your device.",
                        onBack = goHome,
                    ) {
                        GameSettingsPanel(activity)
                    }
                    Route.CameraCheck -> SubScreenFrame(
                        title = stringResource(R.string.camera_check),
                        subtitle = "Test aiming and camera readiness before joining a match.",
                        onBack = goHome,
                    ) {
                        CameraPermissionCard(cameraPermission, requestCamera, openSettings)
                    }
                    Route.Local, Route.MockMatch -> Unit
                }
            }
        }
    }
}

@Composable
private fun FirstLaunchIntro(onComplete: () -> Unit) {
    MenuBackdrop(showArchitecturalArt = true) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val wide = maxWidth >= 640.dp
            Box(Modifier.fillMaxSize().padding(horizontal = 32.dp, vertical = 14.dp)) {
                TextButton(
                    onClick = onComplete,
                    modifier = Modifier.align(Alignment.TopEnd).heightIn(min = 44.dp),
                ) {
                    Text(stringResource(R.string.skip), color = AltPalette.SoftInkMuted)
                }
                Column(
                    modifier = Modifier
                        .align(if (wide) Alignment.CenterStart else Alignment.Center)
                        .widthIn(max = if (wide) 380.dp else 460.dp)
                        .fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        stringResource(R.string.intro_eyebrow),
                        style = MaterialTheme.typography.labelMedium,
                        color = AltPalette.SoftInkMuted,
                        letterSpacing = 1.6.sp,
                    )
                    Text(
                        stringResource(R.string.app_name),
                        style = MaterialTheme.typography.displayMedium.copy(fontSize = 40.sp, lineHeight = 42.sp),
                        color = AltPalette.SoftBlack,
                        modifier = Modifier.semantics { heading() },
                    )
                    Box(
                        Modifier
                            .width(44.dp)
                            .height(1.5.dp)
                            .background(AltPalette.ChampagneGold)
                    )
                    Text(
                        stringResource(R.string.intro_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = AltPalette.SoftInkMuted,
                    )
                    AltPrimaryButton(
                        text = stringResource(R.string.get_started),
                        onClick = onComplete,
                        modifier = Modifier.fillMaxWidth(if (wide) 0.72f else 1f),
                    )
                }
            }
        }
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun HomeScreen(wide: Boolean, open: (Route) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val useEdgeControls = wide && maxWidth >= 700.dp && maxHeight >= 260.dp && LocalDensity.current.fontScale <= 1.25f
        Column(
            modifier = Modifier
                .align(if (useEdgeControls) Alignment.CenterStart else Alignment.TopCenter)
                .widthIn(max = if (useEdgeControls) minOf(450.dp, maxWidth - 300.dp) else 460.dp)
                .fillMaxWidth()
                .then(if (useEdgeControls) Modifier else Modifier.verticalScroll(rememberScrollState()))
                .padding(
                    start = if (wide) 32.dp else 20.dp,
                    end = if (wide) 28.dp else 20.dp,
                    top = if (useEdgeControls) 16.dp else 16.dp,
                    bottom = if (useEdgeControls) 78.dp else 16.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(if (useEdgeControls) 20.dp else 12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                Text(
                    stringResource(R.string.app_name),
                    style = if (wide) {
                        MaterialTheme.typography.displayMedium.copy(fontSize = 40.sp, lineHeight = 38.sp)
                    } else {
                        MaterialTheme.typography.headlineLarge
                    },
                    color = AltPalette.SoftBlack,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    stringResource(R.string.game_tagline),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.5.sp, lineHeight = 18.sp),
                    color = AltPalette.SoftInkMuted,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                HomeStepRow(icon = { RoomStepIcon(size = 15.dp) }, text = stringResource(R.string.step_gather))
                HomeStepRow(icon = { AimStepIcon(size = 15.dp) }, text = stringResource(R.string.step_aim))
                HomeStepRow(icon = { SightStepIcon(size = 15.dp) }, text = stringResource(R.string.step_hit))
            }

            if (!useEdgeControls) {
                AltPrimaryButton(stringResource(R.string.play_together), { open(Route.Local) }, Modifier.fillMaxWidth())
                FlowRow {
                    SecondaryHomeLink(stringResource(R.string.menu_practice)) { open(Route.CameraCheck) }
                    SecondaryHomeLink(stringResource(R.string.how_to_play)) { open(Route.Guide) }
                    SecondaryHomeLink(stringResource(R.string.guns)) { open(Route.Guns) }
                    SecondaryHomeLink(stringResource(R.string.settings)) { open(Route.Settings) }
                }
            }
        }
        if (useEdgeControls) {
            Row(
                modifier = Modifier.align(Alignment.BottomStart).padding(start = 32.dp, bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LeanHomeButton(stringResource(R.string.how_to_play)) { open(Route.Guide) }
                LeanHomeButton(stringResource(R.string.guns)) { open(Route.Guns) }
                LeanHomeButton(stringResource(R.string.settings)) { open(Route.Settings) }
            }
            Surface(
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 22.dp, bottom = 14.dp),
                color = AltPalette.WarmOffWhite.copy(alpha = 0.88f),
                shape = RoundedCornerShape(22.dp),
            ) {
                Row(
                    modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SecondaryHomeLink(stringResource(R.string.menu_practice)) { open(Route.CameraCheck) }
                    AltPrimaryButton(stringResource(R.string.play_together), { open(Route.Local) },
                        Modifier.widthIn(max = 176.dp))
                }
            }
        }
    }
}

@Composable
private fun HomeStepRow(icon: @Composable () -> Unit, text: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = RoundedCornerShape(7.dp),
            color = AltPalette.WarmCard,
            border = BorderStroke(1.dp, AltPalette.ChampagneGold.copy(alpha = 0.45f)),
            modifier = Modifier.size(25.dp),
        ) {
            Box(contentAlignment = Alignment.Center) { icon() }
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 18.sp),
            color = AltPalette.SoftBlack,
        )
    }
}

@Composable
private fun LeanHomeButton(text: String, onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, AltPalette.WarmBorder),
        colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
            containerColor = AltPalette.WarmCard.copy(alpha = 0.85f),
            contentColor = AltPalette.SoftInkMuted,
        ),
        modifier = Modifier.heightIn(min = 36.dp),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp),
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SecondaryHomeLink(text: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 38.dp),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.5.sp),
            fontWeight = FontWeight.Medium,
            color = AltPalette.SoftInkMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AltPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(modifier) {
        // Subtle champagne-gold edge underneath the primary pill button.
        if (enabled) {
            Box(
                Modifier
                    .matchParentSize()
                    .padding(top = 3.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(AltPalette.ChampagneGold.copy(alpha = 0.85f))
            )
        }
        Button(
            onClick = onClick,
            enabled = enabled,
            colors = primaryPillColors(),
            shape = RoundedCornerShape(999.dp),
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = if (enabled) 2.dp else 0.dp)
                .heightIn(min = 44.dp),
        ) {
            Text(
                text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
private fun HowToPlayScreen(onBack: () -> Unit, onPlay: () -> Unit) {
    SubScreenFrame(
        title = stringResource(R.string.how_to_play),
        onBack = onBack,
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            val wide = maxWidth >= 560.dp
            val imageHeight = if (wide) 88.dp else 120.dp
            val cards: @Composable (Modifier) -> Unit = { m ->
                GuideCard(
                    modifier = m,
                    title = "Aim",
                    body = "Hold your phone horizontally and line up the center reticle.",
                    imageHeight = imageHeight,
                    visual = {
                        Image(
                            painter = painterResource(R.drawable.art_aim),
                            contentDescription = "Holding a phone horizontally to aim",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)),
                        )
                    },
                )
            }
            val coverCard: @Composable (Modifier) -> Unit = { m ->
                GuideCard(
                    modifier = m,
                    title = "Take cover",
                    body = "Use furniture to break line of sight. Out of view means safe.",
                    imageHeight = imageHeight,
                    visual = {
                        Image(
                            painter = painterResource(R.drawable.art_cover),
                            contentDescription = "Crouching behind a sofa for cover",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)),
                        )
                    },
                )
            }
            val respawnCard: @Composable (Modifier) -> Unit = { m ->
                GuideCard(
                    modifier = m,
                    title = "Respawn",
                    body = "Pause for the brief halo timer after a hit, then re-enter.",
                    imageHeight = imageHeight,
                    visual = {
                        Image(
                            painter = painterResource(R.drawable.art_respawn),
                            contentDescription = "Respawning inside a golden halo",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp)),
                        )
                    },
                )
            }

            if (wide) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    cards(Modifier.weight(1f))
                    coverCard(Modifier.weight(1f))
                    respawnCard(Modifier.weight(1f))
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    cards(Modifier.fillMaxWidth())
                    coverCard(Modifier.fillMaxWidth())
                    respawnCard(Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun GuideCard(
    modifier: Modifier = Modifier,
    title: String,
    body: String,
    imageHeight: androidx.compose.ui.unit.Dp = 128.dp,
    visual: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = AltPalette.WarmCard,
        border = BorderStroke(1.dp, AltPalette.WarmBorder),
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(imageHeight)
                    .clip(RoundedCornerShape(12.dp))
                    .background(AltPalette.WarmOffWhite),
            ) {
                visual()
            }
            Text(
                title,
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 17.sp, lineHeight = 20.sp),
                color = AltPalette.SoftBlack,
            )
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                color = AltPalette.SoftInkMuted,
            )
        }
    }
}

@Composable
internal fun SubScreenFrame(
    title: String,
    subtitle: String? = null,
    onBack: () -> Unit,
    trailingAction: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            MenuScreenHeader(title, onBack, trailingAction = trailingAction)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = AltPalette.SoftInkMuted)
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
            content()
        }
    }
}

@Composable
internal fun MenuScreenHeader(
    title: String,
    onBack: () -> Unit,
    trailingAction: (@Composable () -> Unit)? = null,
) {
    val backLabel = stringResource(R.string.back)
    Box(Modifier.fillMaxWidth().heightIn(min = 42.dp)) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.align(Alignment.CenterStart).offset(x = (-12).dp).size(42.dp)
                .semantics { contentDescription = backLabel },
        ) {
            BackChevronIcon(size = 20.dp)
        }
        Text(
            title,
            style = MaterialTheme.typography.headlineMedium,
            color = AltPalette.SoftBlack,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 56.dp).semantics { heading() },
        )
        if (trailingAction != null) {
            Box(Modifier.align(Alignment.CenterEnd)) { trailingAction() }
        }
    }
}

@Composable
internal fun BackLinkButton(
    text: String = stringResource(R.string.back),
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BackChevronIcon(color = AltPalette.SoftBlack)
            Text(
                text,
                style = MaterialTheme.typography.labelLarge,
                color = AltPalette.SoftBlack,
            )
        }
    }
}

@Composable
internal fun CameraPermissionCard(
    permission: CameraPermission,
    requestCamera: () -> Unit,
    openSettings: () -> Unit,
    compact: Boolean = false,
) {
    val isError = permission == CameraPermission.Retry || permission == CameraPermission.Settings || permission == CameraPermission.Unavailable
    Surface(
        modifier = Modifier.fillMaxWidth().widthIn(max = 520.dp),
        shape = RoundedCornerShape(if (compact) 16.dp else 20.dp),
        color = AltPalette.WarmCard,
        border = BorderStroke(1.dp, if (isError) AltPalette.MutedRedLight.copy(alpha = 0.4f) else AltPalette.WarmBorder),
    ) {
        Column(
            modifier = Modifier.padding(if (compact) 12.dp else 18.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 10.dp),
        ) {
            Text(
                when (permission) {
                    CameraPermission.Request -> "Camera access needed"
                    CameraPermission.Retry -> "Camera access declined"
                    CameraPermission.Settings -> "Enable Camera in Settings"
                    CameraPermission.Granted -> "Camera ready"
                    CameraPermission.Unavailable -> "Rear camera unavailable"
                },
                style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                color = if (isError) AltPalette.MutedRedLight else AltPalette.SoftBlack,
            )
            Text(
                when (permission) {
                    CameraPermission.Request -> stringResource(R.string.camera_needed)
                    CameraPermission.Retry -> stringResource(R.string.camera_denied)
                    CameraPermission.Settings -> stringResource(R.string.camera_settings_needed)
                    CameraPermission.Granted -> stringResource(R.string.camera_preview_unavailable)
                    CameraPermission.Unavailable -> stringResource(R.string.camera_unavailable)
                },
                style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                color = AltPalette.SoftInkMuted,
            )
            when (permission) {
                CameraPermission.Request -> AltPrimaryButton(
                    text = stringResource(R.string.camera_access),
                    onClick = requestCamera,
                    modifier = Modifier.widthIn(max = 260.dp),
                )
                CameraPermission.Retry -> AltPrimaryButton(
                    text = stringResource(R.string.camera_retry),
                    onClick = requestCamera,
                    modifier = Modifier.widthIn(max = 220.dp),
                )
                CameraPermission.Settings -> OutlinedButton(
                    onClick = openSettings,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, AltPalette.SoftBlack),
                    modifier = Modifier.heightIn(min = if (compact) 40.dp else 44.dp),
                ) {
                    Text(stringResource(R.string.app_settings), color = AltPalette.SoftBlack)
                }
                CameraPermission.Granted, CameraPermission.Unavailable -> Unit
            }
        }
    }
}

@Composable
internal fun CameraCheck(
    permission: CameraPermission,
    requestCamera: () -> Unit,
    openSettings: () -> Unit,
) {
    CameraPermissionCard(permission, requestCamera, openSettings)
}
