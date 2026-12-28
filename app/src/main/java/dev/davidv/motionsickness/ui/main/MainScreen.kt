// SPDX-FileCopyrightText: 2026 David Ventura
// SPDX-License-Identifier: GPL-3.0-only

package dev.davidv.motionsickness.ui.main

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.navigation3.runtime.NavKey
import dev.davidv.motionsickness.R
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import dev.davidv.motionsickness.motion.CuesState
import dev.davidv.motionsickness.motion.MotionCuesService
import dev.davidv.motionsickness.motion.MotionSensorKind
import dev.davidv.motionsickness.motion.SensorLookup
import dev.davidv.motionsickness.motion.findMotionSensors
import dev.davidv.motionsickness.settings.CueMode
import dev.davidv.motionsickness.settings.CueSettings
import dev.davidv.motionsickness.settings.DotColor
import dev.davidv.motionsickness.theme.MyApplicationTheme

@Composable
fun MainScreen(
    viewModel: MainScreenViewModel,
    onItemClick: (NavKey) -> Unit,
    modifier: Modifier = Modifier,
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    MainScreenContent(settings = settings, onUpdateSettings = viewModel::update, modifier = modifier)
}

@Composable
private fun MainScreenContent(
    settings: CueSettings?,
    onUpdateSettings: ((CueSettings) -> CueSettings) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var overlayGranted by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var notifGranted by remember { mutableStateOf(hasNotificationPermission(context)) }
    val cuesState by MotionCuesService.state.collectAsStateWithLifecycle()
    val sensorLookup = remember { findMotionSensors(context.getSystemService(SensorManager::class.java)) }
    val playServicesAvailability = remember(context) {
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context)
    }

    // Restore opt-in auto monitoring when the app is reopened after Android has stopped the
    // process. Explicitly stopped monitoring clears the saved preference in the service.
    LaunchedEffect(settings?.autoDetection, cuesState) {
        if (settings?.autoDetection == true &&
            cuesState == CuesState.Stopped &&
            hasAutoDetectionPermission(context)
        ) {
            MotionCuesService.enableAutoDetection(context)
        }
    }

    // Permissions can change while we're backgrounded (user toggled them in Settings).
    // Re-query on resume so the UI stays honest.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlayGranted = Settings.canDrawOverlays(context)
                notifGranted = hasNotificationPermission(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val overlayLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        overlayGranted = Settings.canDrawOverlays(context)
    }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> notifGranted = granted }

    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { permissions ->
        val granted = permissions[Manifest.permission.ACTIVITY_RECOGNITION] == true ||
            permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            onUpdateSettings { it.copy(autoDetection = true) }
            MotionCuesService.enableAutoDetection(context)
        }
    }

    Column(
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.main_title), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.main_subtitle), style = MaterialTheme.typography.bodyMedium)

        Spacer(Modifier.height(8.dp))

        if (sensorLookup is SensorLookup.Missing) {
            Text(
                stringResource(R.string.main_missing_sensors, sensorLookup.kinds.joinToString { sensorName(it) }),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        if (!overlayGranted) {
            Button(
                onClick = {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}"),
                    )
                    overlayLauncher.launch(intent)
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.main_grant_overlay)) }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !notifGranted) {
            Button(
                onClick = { notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.outlinedButtonColors(),
            ) { Text("Allow notifications") }
        }

        Spacer(Modifier.height(8.dp))

        when (cuesState) {
            CuesState.Stopped -> Button(
                onClick = { MotionCuesService.start(context) },
                enabled = overlayGranted && sensorLookup is SensorLookup.Available,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.main_start)) }
            CuesState.Monitoring -> {
                Text(
                    stringResource(R.string.main_auto_monitoring),
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedButton(
                    onClick = {
                        onUpdateSettings { it.copy(autoDetection = false) }
                        MotionCuesService.stop(context)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.main_stop)) }
            }
            CuesState.Running, CuesState.Paused -> {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (cuesState == CuesState.Running) {
                        OutlinedButton(
                            onClick = { MotionCuesService.pause(context) },
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.main_pause)) }
                    } else {
                        OutlinedButton(
                            onClick = { MotionCuesService.start(context) },
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.main_resume)) }
                    }
                    Button(
                        onClick = { MotionCuesService.stop(context) },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.main_stop)) }
                }
            }
        }

        if (settings != null) {
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.settings_auto_detection), style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(
                    checked = settings.autoDetection,
                    onCheckedChange = { enabled ->
                        if (enabled) {
                            if (hasAutoDetectionPermission(context)) {
                                onUpdateSettings { it.copy(autoDetection = true) }
                                MotionCuesService.enableAutoDetection(context)
                            } else {
                                val permissions = buildList {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                        add(Manifest.permission.ACTIVITY_RECOGNITION)
                                    }
                                    add(Manifest.permission.ACCESS_FINE_LOCATION)
                                    add(Manifest.permission.ACCESS_COARSE_LOCATION)
                                }.toTypedArray()
                                locationLauncher.launch(permissions)
                            }
                        } else {
                            onUpdateSettings { it.copy(autoDetection = false) }
                            MotionCuesService.disableAutoDetection(context)
                        }
                    },
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_auto_detection_description))
                    if (settings.autoDetection && !hasAutoDetectionPermission(context)) {
                        Text(
                            stringResource(R.string.main_location_permission_required),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (settings.autoDetection && playServicesAvailability != ConnectionResult.SUCCESS) {
                        val statusText = when (playServicesAvailability) {
                            ConnectionResult.SERVICE_INVALID ->
                                "Google Play Services is marked SERVICE_INVALID on this device. Google vehicle detection cannot run; location fallback will be used when available. Signing in will not fix this."
                            ConnectionResult.SERVICE_MISSING ->
                                "Google Play Services is not installed. Location fallback will be used when available."
                            ConnectionResult.SERVICE_DISABLED ->
                                "Google Play Services is disabled. Location fallback will be used when available."
                            else ->
                                "Google Play Services is unavailable (status $playServicesAvailability). Location fallback will be used when available."
                        }
                        Text(
                            statusText,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (settings.autoDetection &&
                        playServicesAvailability != ConnectionResult.SUCCESS &&
                        !hasLocationPermission(context)
                    ) {
                        Text(
                            "The location fallback is also unavailable until location permission is allowed.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.settings_dot_color), style = MaterialTheme.typography.titleSmall)
            ChoiceRow(
                options = DotColor.entries,
                selected = settings.dotColor,
                label = { stringResource(dotColorLabel(it)) },
                onSelect = { color -> onUpdateSettings { it.copy(dotColor = color) } },
            )
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.settings_mode), style = MaterialTheme.typography.titleSmall)
            ChoiceRow(
                options = listOf(CueMode.Focus, CueMode.Edges, CueMode.Uniform),
                selected = settings.mode,
                label = { stringResource(modeLabel(it)) },
                onSelect = { mode -> onUpdateSettings { it.copy(mode = mode) } },
            )
        }
    }
}

@Composable
private fun <T> ChoiceRow(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
            ) { Text(label(option)) }
        }
    }
}

private fun modeLabel(mode: CueMode): Int = when (mode) {
    CueMode.Focus -> R.string.mode_focus
    CueMode.Edges -> R.string.mode_edges
    CueMode.Uniform -> R.string.mode_uniform
}

private fun dotColorLabel(color: DotColor): Int = when (color) {
    DotColor.White -> R.string.dot_color_white
    DotColor.Black -> R.string.dot_color_black
    DotColor.Both -> R.string.dot_color_both
}

private fun sensorName(kind: MotionSensorKind): String = when (kind) {
    MotionSensorKind.LinearAcceleration -> "linear acceleration"
    MotionSensorKind.GameRotationVector -> "game rotation vector"
    MotionSensorKind.Gyroscope -> "gyroscope"
}

private fun hasAutoDetectionPermission(context: android.content.Context): Boolean {
    val activityPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) ==
            PackageManager.PERMISSION_GRANTED
    } else {
        ContextCompat.checkSelfPermission(
            context,
            "com.google.android.gms.permission.ACTIVITY_RECOGNITION",
        ) == PackageManager.PERMISSION_GRANTED
    }
    return activityPermission || hasLocationPermission(context)
}

private fun hasLocationPermission(context: android.content.Context): Boolean {
    val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    return fine || coarse
}

private fun hasNotificationPermission(context: android.content.Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
    return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
}

@Preview(showBackground = true)
@Composable
fun MainScreenPreview() {
    MyApplicationTheme { MainScreenContent(settings = CueSettings.DEFAULT, onUpdateSettings = {}) }
}
