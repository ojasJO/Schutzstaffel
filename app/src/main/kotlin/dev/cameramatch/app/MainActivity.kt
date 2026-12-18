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
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
    Internet(R.string.internet_play),
    Settings(R.string.settings),
    CameraCheck(R.string.camera_check),
}

internal enum class CameraPermission { Request, Retry, Settings, Granted, Unavailable }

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
    if (route == Route.Local || route == Route.Internet) {
        MatchScreen(activity, online = route == Route.Internet, cameraPermission, requestCamera, openSettings, goHome)
        return
    }

    Surface(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier.fillMaxSize().safeDrawingPadding(),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (route != Route.Home) {
                    TextButton(onClick = goHome) { Text(stringResource(R.string.back)) }
                }
                Text(
                    text = stringResource(route.label),
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics { heading() },
                )
                when (route) {
                    Route.Home -> {
                        for (destination in listOf(Route.Local, Route.Internet, Route.CameraCheck, Route.Settings)) {
                            OutlinedButton(
                                onClick = { route = destination },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(stringResource(destination.label))
                            }
                        }
                    }
                    Route.Local -> Text(stringResource(R.string.local_unavailable))
                    Route.Internet -> Text(stringResource(R.string.internet_unavailable))
                    Route.Settings -> {
                        GameSettingsPanel(activity)
                    }
                    Route.CameraCheck -> CameraCheck(cameraPermission, requestCamera, openSettings)
                }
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
