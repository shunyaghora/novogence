package com.novogence.novoring

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.novogence.novoring.actions.NovoRingAccessibilityService
import com.novogence.novoring.ui.screens.DashboardScreen
import com.novogence.novoring.ui.screens.GesturesScreen
import com.novogence.novoring.ui.screens.RingScanScreen
import com.novogence.novoring.ui.screens.SettingsScreen
import com.novogence.novoring.ui.theme.NovoRingTheme

private enum class NovoRingTab(val label: String, val icon: ImageVector) {
    DASHBOARD("Dashboard", Icons.Default.Home),
    RING("Ring", Icons.Default.Bluetooth),
    GESTURES("Gestures", Icons.Default.TouchApp),
    SETTINGS("Settings", Icons.Default.Tune),
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val controller = (application as NovoRingApplication).controller
        setContent {
            NovoRingTheme {
                NovoRingApp(controller = controller)
            }
        }
    }
}

@SuppressLint("BatteryLife")
@Composable
private fun NovoRingApp(controller: com.novogence.novoring.service.RingController) {
    val context = LocalContext.current
    val bleState by controller.bleClient.state.collectAsState()
    val appSettings by controller.appSettings.collectAsState()
    val telemetry by controller.telemetry.collectAsState()
    val trainingState by controller.trainingState.collectAsState()
    val accessibilityConnected by NovoRingAccessibilityService.connected.collectAsState()

    var currentTab by rememberSaveable { mutableStateOf(NovoRingTab.DASHBOARD) }
    var hasBlePermissions by remember { mutableStateOf(controller.bleClient.hasPermissions()) }
    var notificationsGranted by remember { mutableStateOf(isNotificationsGranted(context)) }
    var ignoringBatteryOpt by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }

    LifecycleResumeEffect(Unit) {
        hasBlePermissions = controller.bleClient.hasPermissions()
        notificationsGranted = isNotificationsGranted(context)
        ignoringBatteryOpt = isIgnoringBatteryOptimizations(context)
        onPauseOrDispose { }
    }

    val blePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        hasBlePermissions = controller.bleClient.hasPermissions()
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) {
        notificationsGranted = isNotificationsGranted(context)
    }

    val requestBlePermissions = {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        blePermissionLauncher.launch(perms)
    }

    val requestNotifications = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val openAccessibility = {
        context.startActivity(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    val requestBatteryExemption: () -> Unit = {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
        }
        runCatching { context.startActivity(intent) }
        Unit
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NovoRingTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) },
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (currentTab) {
                NovoRingTab.DASHBOARD -> DashboardScreen(
                    bleState = bleState,
                    appSettings = appSettings,
                    telemetry = telemetry,
                    lastTrainedDetection = trainingState.lastTriggered,
                    accessibilityEnabled = accessibilityConnected,
                    onOpenRingTab = { currentTab = NovoRingTab.RING },
                    onOpenAccessibilitySettings = openAccessibility,
                    onToggleArmed = { controller.setArmed(it) },
                    onToggleSimulator = { controller.setSimulatorRunning(it) },
                    onManualGesture = { controller.triggerManualGesture(it) },
                    onReconnect = { controller.reconnectLast() },
                    onDisconnect = { controller.disconnect() },
                )

                NovoRingTab.RING -> RingScanScreen(
                    bleState = bleState,
                    bleConfig = appSettings.bleConfig,
                    simulatorRunning = telemetry.simulatorRunning,
                    simulatorAvailable = telemetry.simulatorAvailable,
                    hasBlePermissions = hasBlePermissions,
                    onRequestBlePermissions = requestBlePermissions,
                    onStartScan = { controller.startScan() },
                    onStopScan = { controller.stopScan() },
                    onConnect = { addr, family, name -> controller.connect(addr, family, name) },
                    onDisconnect = { controller.disconnect() },
                    onStartStream = { controller.startStream() },
                    onStopStream = { controller.stopStream() },
                    onToggleJringCamera = { controller.toggleJringCameraMode(it) },
                    onUpdateBleConfig = { controller.updateBleConfig(it) },
                    onToggleSimulator = { controller.setSimulatorRunning(it) },
                    onClearPacketLog = { controller.clearPacketLog() },
                )

                NovoRingTab.GESTURES -> GesturesScreen(
                    bleState = bleState,
                    appSettings = appSettings,
                    telemetry = telemetry,
                    trainingState = trainingState,
                    accessibilityEnabled = accessibilityConnected,
                    onOpenRingTab = { currentTab = NovoRingTab.RING },
                    onStartRawDataMode = { controller.startRawDataMode() },
                    onStopRawDataMode = { controller.stopRawDataMode() },
                    onStartRecording = { controller.startGestureRecording() },
                    onStopRecording = { controller.stopGestureRecording() },
                    onDiscardRecording = { controller.discardPendingRecording() },
                    onSaveTrainedGesture = { name -> controller.saveTrainedGesture(name) },
                    onRenameTrainedGesture = { id, newName -> controller.renameTrainedGesture(id, newName) },
                    onDeleteTrainedGesture = { id -> controller.deleteTrainedGesture(id) },
                    onSetTrainedGestureEnabled = { id, enabled -> controller.setTrainedGestureEnabled(id, enabled) },
                    onAddActionToTrainedGesture = { id, binding -> controller.addActionToTrainedGesture(id, binding) },
                    onRemoveActionFromTrainedGesture = { id, index -> controller.removeActionFromTrainedGesture(id, index) },
                    onToggleActionTriggers = { enabled -> controller.setTrainedActionTriggersEnabled(enabled) },
                    onArmGlobal = { controller.setArmed(true) },
                    onUpdateMapping = { gesture, binding -> controller.updateMapping(gesture, binding) },
                    onResetDefaults = { controller.resetMappings() },
                    onTestAction = { controller.testAction(it) },
                )

                NovoRingTab.SETTINGS -> SettingsScreen(
                    appSettings = appSettings,
                    telemetry = telemetry,
                    hasBlePermissions = hasBlePermissions,
                    accessibilityEnabled = accessibilityConnected,
                    notificationsEnabled = notificationsGranted,
                    ignoringBatteryOptimizations = ignoringBatteryOpt,
                    onApplyPreset = { controller.applySensitivityPreset(it) },
                    onUpdateGestureConfig = { controller.updateGestureConfig(it) },
                    onStartCalibration = { controller.startRestCalibration() },
                    onResetCalibration = { controller.resetCalibrationBias() },
                    onSetHaptics = { controller.setHapticsEnabled(it) },
                    onSetForegroundService = { controller.setForegroundServiceEnabled(it) },
                    onRequestBlePermissions = requestBlePermissions,
                    onRequestNotificationPermission = requestNotifications,
                    onOpenAccessibilitySettings = openAccessibility,
                    onRequestBatteryExemption = requestBatteryExemption,
                    onClearActionLog = { controller.clearActionLog() },
                )
            }
        }
    }
}

private fun isNotificationsGranted(context: android.content.Context): Boolean =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    } else {
        true
    }

private fun isIgnoringBatteryOptimizations(context: android.content.Context): Boolean {
    val pm = context.getSystemService(PowerManager::class.java) ?: return true
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}
