package dev.cameramatch.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    private var cameraPermission by mutableStateOf(CameraPermission.Request)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val requestCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
                getPreferences(MODE_PRIVATE).edit().putBoolean("camera_permission_answered", true).apply()
                refreshCameraPermission()
            }
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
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
    Local(R.string.local_play),
    Settings(R.string.settings),
    CameraCheck(R.string.camera_check),
}

internal enum class CameraPermission { Request, Retry, Settings, Granted, Unavailable }

internal val AltRealityColors = darkColorScheme(
    primary = Color(0xFFDBFE52), onPrimary = Color(0xFF141905),
    surface = Color(0xFF111510), onSurface = Color(0xFFF7F8F4),
    onSurfaceVariant = Color(0xFFBDC6B6),
)

@Composable
private fun GameShell(
    activity: ComponentActivity,
    cameraPermission: CameraPermission,
    requestCamera: () -> Unit,
    openSettings: () -> Unit,
) {
    var route by rememberSaveable { mutableStateOf(Route.Home) }
    val goHome = { route = Route.Home }
    BackHandler(enabled = route != Route.Home, onBack = goHome)

    if (route == Route.CameraCheck && cameraPermission == CameraPermission.Granted) {
        CameraDiagnostic(activity, goHome)
        return
    }
    if (route == Route.Local) {
        MatchScreen(activity, online = false, cameraPermission, requestCamera, openSettings, goHome)
        return
    }

    MaterialTheme(colorScheme = AltRealityColors) {
        MenuBackdrop {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
                val wide = maxWidth >= 640.dp
                Column(
                    modifier = Modifier.align(if (wide) Alignment.CenterStart else Alignment.Center)
                        .widthIn(max = 390.dp).fillMaxWidth()
                        .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (route == Route.Home) {
                        HomeMenu { route = it }
                    } else {
                        TextButton(onClick = goHome) { Text(stringResource(R.string.back)) }
                        Text(stringResource(route.label), style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
                        when (route) {
                            Route.Settings -> GameSettingsPanel(activity)
                            Route.CameraCheck -> CameraCheck(cameraPermission, requestCamera, openSettings)
                            Route.Home, Route.Local -> Unit
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuBackdrop(content: @Composable () -> Unit) {
    Surface(modifier = Modifier.fillMaxSize()) {
        Box {
            AltRealityArtwork()
            content()
        }
    }
}

@Composable
internal fun AltRealityArtwork() {
    val lime = AltRealityColors.primary
    Canvas(Modifier.fillMaxSize().background(Color(0xFF090C09))) {
        val wide = size.width > size.height * 1.25f
        val mark = if (wide) Offset(size.width * 0.75f, center.y)
        else Offset(size.width * 0.76f, size.height * 0.24f)
        val reach = size.minDimension * if (wide) 0.35f else 0.28f
        val strength = if (wide) 1f else 0.40f
        drawCircle(
            brush = Brush.radialGradient(listOf(Color(0xFF273513), Color(0xFF090C09)), mark, reach * 1.45f),
            radius = reach * 1.45f,
            center = mark,
            alpha = strength,
        )
        for (index in 1..3) {
            drawCircle(lime.copy(alpha = 0.08f * strength), reach * index / 3f, mark,
                style = Stroke(1.dp.toPx()))
        }
        drawLine(lime.copy(alpha = 0.10f * strength), mark - Offset(reach * 1.22f, 0f),
            mark + Offset(reach * 1.22f, 0f), 1.dp.toPx())
        drawLine(lime.copy(alpha = 0.10f * strength), mark - Offset(0f, reach * 1.22f),
            mark + Offset(0f, reach * 1.22f), 1.dp.toPx())
        val ring = reach * 0.62f
        val diameter = androidx.compose.ui.geometry.Size(ring * 2, ring * 2)
        for (angle in listOf(24f, 114f, 204f, 294f)) {
            drawArc(lime.copy(alpha = 0.9f * strength), angle, 42f, useCenter = false,
                topLeft = mark - Offset(ring, ring), size = diameter, style = Stroke(3.dp.toPx()))
        }
        drawCircle(lime.copy(alpha = strength), radius = 3.dp.toPx(), center = mark)
    }
}

@Composable
private fun HomeMenu(open: (Route) -> Unit) {
    Text(
        stringResource(R.string.app_name),
        style = MaterialTheme.typography.displayMedium,
        fontWeight = FontWeight.Black,
        modifier = Modifier.semantics { heading() },
    )
    Text(stringResource(R.string.game_slogan), color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    Text(stringResource(R.string.game_tagline), color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(bottom = 8.dp))
    Button(
        onClick = { open(Route.Local) },
        modifier = Modifier.width(144.dp).heightIn(min = 48.dp),
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(stringResource(R.string.local_play), fontWeight = FontWeight.Bold)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton(onClick = { open(Route.CameraCheck) }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.menu_practice), color = MaterialTheme.colorScheme.onSurface)
        }
        TextButton(onClick = { open(Route.Settings) }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.settings), color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
internal fun CameraCheck(
    permission: CameraPermission,
    requestCamera: () -> Unit,
    openSettings: () -> Unit,
) {
    when (permission) {
        CameraPermission.Request -> {
            Text(stringResource(R.string.camera_needed))
            Button(onClick = requestCamera) { Text(stringResource(R.string.camera_access)) }
        }
        CameraPermission.Retry -> {
            Text(stringResource(R.string.camera_denied))
            Button(onClick = requestCamera) { Text(stringResource(R.string.camera_retry)) }
        }
        CameraPermission.Settings -> {
            Text(stringResource(R.string.camera_settings_needed))
            Button(onClick = openSettings) { Text(stringResource(R.string.app_settings)) }
        }
        CameraPermission.Granted -> Text(stringResource(R.string.camera_preview_unavailable))
        CameraPermission.Unavailable -> Text(stringResource(R.string.camera_unavailable))
    }
}
