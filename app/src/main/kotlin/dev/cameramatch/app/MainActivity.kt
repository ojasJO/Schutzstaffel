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
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.platform.LocalView
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    private var cameraPermission by mutableStateOf(CameraPermission.Request)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            val requestCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                getPreferences(MODE_PRIVATE).edit().putBoolean("camera_permission_answered", true).apply()
                refreshCameraPermission()
            }
            LaunchedEffect(Unit) { VisionRuntime.prewarm(this@MainActivity) }
            AltRealityTheme {
                GameShell(
                    activity = this,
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

    override fun onRestart() {
        super.onRestart()
        VisionRuntime.prewarm(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) VisionRuntime.release()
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

private enum class Route { Home, Local, Guide, Loadout, Range, Settings, CameraCheck, MockMatch }

internal enum class CameraPermission { Request, Retry, Settings, Granted, Unavailable }

@Composable
private fun GameShell(
    activity: ComponentActivity,
    cameraPermission: CameraPermission,
    requestCamera: () -> Unit,
    openSettings: () -> Unit,
) {
    val settings = gameSettings(activity)
    var route by rememberSaveable { mutableStateOf(Route.Home) }
    var roomMusic by rememberSaveable { mutableStateOf<MusicCue?>(MusicCue.LOBBY) }
    var settingsMusic by rememberSaveable { mutableStateOf<MusicCue?>(MusicCue.HOME) }
    val view = LocalView.current
    val navigate: (Route) -> Unit = { destination ->
        if (destination != route) {
            if (settings.haptics) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            if (destination == Route.Local) roomMusic = MusicCue.LOBBY
            if (destination == Route.Settings) settingsMusic = MusicCue.HOME
            route = destination
        }
    }
    val goHome = { navigate(Route.Home) }
    val goRange = { navigate(Route.Range) }
    BackHandler(enabled = route != Route.Home) { if (route == Route.CameraCheck) goRange() else goHome() }

    val stageVisible = route == Route.Home || route == Route.Loadout
    MenuSoundtrack(activity, when (route) {
        Route.Home, Route.Loadout, Route.Guide -> MusicCue.HOME
        Route.Settings -> settingsMusic
        Route.Local -> roomMusic
        else -> null
    }, settings.musicVolume)
    Box(Modifier.fillMaxSize()) {
        // The stage owns its TextureView for the lifetime of the shell.
        MenuStage(
            context = activity,
            settings = settings,
            visible = stageVisible,
            loadoutOpen = route == Route.Loadout,
            onLoadout = { navigate(Route.Loadout) },
            onHome = goHome,
            onPlay = { navigate(Route.Local) },
            onPractice = goRange,
            onGuide = { navigate(Route.Guide) },
            onSettings = { navigate(Route.Settings) },
        )

        if (route == Route.CameraCheck && cameraPermission == CameraPermission.Granted) {
            CameraDiagnostic(activity, goHome, goRange)
            return@Box
        }
        if (BuildConfig.DEBUG && route == Route.MockMatch) {
            MockMatchScreen(onExit = goHome)
            return@Box
        }
        if (route == Route.Local) {
            MatchScreen(
                activity = activity,
                online = false,
                permission = cameraPermission,
                requestCamera = requestCamera,
                openSettings = openSettings,
                goHome = goHome,
                onMusic = { roomMusic = it },
                onOpenMock = if (BuildConfig.DEBUG) ({ route = Route.MockMatch }) else null,
            )
            return@Box
        }

        if (route == Route.Range) {
            RangeScreen(activity, onBack = goHome, onCamera = { navigate(Route.CameraCheck) })
            return@Box
        }

        updateTransition(route, label = "route").AnimatedContent(
            transitionSpec = {
                val time = if (settings.reducedMotion) 0 else 220
                val shift = if (settings.reducedMotion) 0 else if (targetState == Route.Home) -1 else 1
                (fadeIn(tween(time)) + slideInHorizontally(tween(time)) { it * shift / 12 }) togetherWith
                    (fadeOut(tween(time)) + slideOutHorizontally(tween(time)) { -it * shift / 12 }) using SizeTransform(clip = false)
            },
            // Home and the loadout are one stage, so the gun glides between them instead of fading.
            contentKey = { if (it == Route.Loadout) Route.Home else it },
        ) { active ->
            if (active != Route.Home && active != Route.Loadout) MenuBackdrop {
                if (active == Route.Settings) {
                    SettingsScreen(activity, settings.reducedMotion, goHome, onMusic = { settingsMusic = it })
                } else Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                    when (active) {
                        Route.Guide -> HowToPlayScreen(onBack = goHome)
                        Route.CameraCheck -> SubScreenFrame(
                            title = stringResource(R.string.camera_check),
                            subtitle = "Test aiming and camera readiness before joining a match.",
                            onBack = goRange,
                        ) {
                            CameraPermissionCard(cameraPermission, requestCamera, openSettings)
                        }
                        else -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun AltPrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Button(
        onClick = onClick,
        colors = primaryPillColors(),
        shape = TacticalActionShape,
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
        modifier = modifier.heightIn(min = 50.dp),
    ) {
        Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun HowToPlayScreen(onBack: () -> Unit) {
    SubScreenFrame(
        title = stringResource(R.string.how_to_play),
        centered = true,
        onBack = onBack,
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            val wide = maxWidth >= 560.dp
            val imageHeight = if (wide) {
                (((maxWidth - 24.dp) / 3 - 20.dp) * 0.75f).coerceAtMost((maxHeight - 90.dp).coerceAtLeast(70.dp))
            } else ((maxWidth - 20.dp) * 0.75f).coerceAtMost(200.dp)
            val cards: @Composable (Modifier) -> Unit = { m ->
                GuideCard(
                    modifier = m,
                    title = "Aim",
                    body = "Line up the mark in the center. Tap the sight button to zoom in, up to 3x with a scope.",
                    imageHeight = imageHeight,
                    visual = {
                        Image(
                            painter = painterResource(R.drawable.art_aim),
                            contentDescription = "Holding a phone horizontally to aim",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    },
                )
            }
            val coverCard: @Composable (Modifier) -> Unit = { m ->
                GuideCard(
                    modifier = m,
                    title = "Take cover",
                    body = "Use furniture to break line of sight. Out of view means safe, also from grenades.",
                    imageHeight = imageHeight,
                    visual = {
                        Image(
                            painter = painterResource(R.drawable.art_cover),
                            contentDescription = "Crouching behind a sofa for cover",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    },
                )
            }
            val respawnCard: @Composable (Modifier) -> Unit = { m ->
                GuideCard(
                    modifier = m,
                    title = "Respawn",
                    body = "When you are out, wait for the timer, then get back in with a new grenade.",
                    imageHeight = imageHeight,
                    visual = {
                        Image(
                            painter = painterResource(R.drawable.art_respawn),
                            contentDescription = "Respawning inside a golden halo",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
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
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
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
                    .background(AltPalette.WarmElevated),
            ) {
                visual()
            }
            Text(
                title,
                style = MaterialTheme.typography.titleLarge.copy(fontSize = 17.sp, lineHeight = 20.sp),
                color = AltPalette.WarmOffWhite,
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
    centered: Boolean = false,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 24.dp, end = 24.dp, top = if (centered) 20.dp else 8.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            MenuScreenHeader(title, onBack, trailingAction = trailingAction, centered = centered)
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
    centered: Boolean = false,
) {
    val backLabel = stringResource(R.string.back)
    val back: @Composable (Modifier) -> Unit = { modifier ->
        IconButton(onClick = onBack, modifier = modifier.size(48.dp)
            .semantics { contentDescription = backLabel }) {
            BackChevronIcon(size = 20.dp)
        }
    }
    val titleText: @Composable (Modifier) -> Unit = { modifier ->
        Text(
            title,
            style = MaterialTheme.typography.headlineMedium,
            color = AltPalette.WarmOffWhite,
            textAlign = if (centered) androidx.compose.ui.text.style.TextAlign.Center else androidx.compose.ui.text.style.TextAlign.Start,
            modifier = modifier.semantics { heading() },
        )
    }
    if (centered) {
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            titleText(Modifier.align(Alignment.Center).padding(horizontal = if (trailingAction == null) 56.dp else 112.dp))
            back(Modifier.align(Alignment.CenterStart))
            if (trailingAction != null) Box(Modifier.align(Alignment.CenterEnd)) { trailingAction() }
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            back(Modifier)
            titleText(Modifier.weight(1f))
            trailingAction?.invoke()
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
            BackChevronIcon(color = AltPalette.WarmOffWhite)
            Text(
                text,
                style = MaterialTheme.typography.labelLarge,
                color = AltPalette.WarmOffWhite,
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
        border = BorderStroke(1.dp, if (isError) AltPalette.MutedRedDark.copy(alpha = 0.4f) else AltPalette.WarmBorder),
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
                color = if (isError) AltPalette.MutedRedDark else AltPalette.WarmOffWhite,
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
                    shape = TacticalActionShape,
                    border = BorderStroke(1.dp, AltPalette.WarmOffWhite),
                    modifier = Modifier.heightIn(min = if (compact) 40.dp else 44.dp),
                ) {
                    Text(stringResource(R.string.app_settings), color = AltPalette.WarmOffWhite)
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
