package com.novogence.novoring

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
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
import androidx.compose.material.icons.filled.TouchApp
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
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.novogence.novoring.actions.NovoRingAccessibilityService
import com.novogence.novoring.service.RingController
import com.novogence.novoring.ui.screens.GesturesScreen
import com.novogence.novoring.ui.screens.RingConnectScreen
import com.novogence.novoring.ui.theme.NovoRingTheme

private enum class NovoRingTab(val label: String, val icon: ImageVector) {
    GESTURES("Gestures", Icons.Default.TouchApp),
    RING("Ring", Icons.Default.Bluetooth),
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

@Composable
private fun NovoRingApp(controller: RingController) {
    val context = LocalContext.current
    val bleState by controller.bleClient.state.collectAsState()
    val uiState by controller.uiState.collectAsState()
    val accessibilityConnected by NovoRingAccessibilityService.connected.collectAsState()

    var currentTab by rememberSaveable { mutableStateOf(NovoRingTab.GESTURES) }
    var hasBlePermissions by remember { mutableStateOf(controller.bleClient.hasPermissions()) }

    LifecycleResumeEffect(Unit) {
        hasBlePermissions = controller.bleClient.hasPermissions()
        onPauseOrDispose { }
    }

    val blePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        hasBlePermissions = controller.bleClient.hasPermissions()
    }

    val requestBlePermissions = {
        val perms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        blePermissionLauncher.launch(perms)
    }

    val openAccessibility = {
        context.startActivity(
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NovoRingTab.entries.forEach { tab ->
                    NavigationBarItem(
                        selected = currentTab == tab,
                        onClick = { currentTab = tab },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label, maxLines = 1, softWrap = false) },
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (currentTab) {
                NovoRingTab.GESTURES -> GesturesScreen(
                    bleState = bleState,
                    uiState = uiState,
                    accessibilityEnabled = accessibilityConnected,
                    onOpenRingTab = { currentTab = NovoRingTab.RING },
                    onOpenAccessibilitySettings = openAccessibility,
                    onStartRecording = { controller.startFiveRepRecording() },
                    onCancelRecording = { controller.cancelRecording() },
                    onSaveGesture = { name, action -> controller.saveRecordedGesture(name, action) },
                    onUpdateGestureAction = { id, action -> controller.updateGestureAction(id, action) },
                    onSetGestureEnabled = { id, enabled -> controller.setGestureEnabled(id, enabled) },
                    onDeleteGesture = { id -> controller.deleteGesture(id) },
                    onToggleTriggers = { enabled -> controller.setTriggersEnabled(enabled) },
                    onSetRecordingReps = { reps -> controller.setRecordingReps(reps) },
                    onSetMatchThreshold = { threshold -> controller.setMatchThreshold(threshold) },
                    onTestAction = { controller.testAction(it) },
                )

                NovoRingTab.RING -> RingConnectScreen(
                    bleState = bleState,
                    uiState = uiState,
                    hasBlePermissions = hasBlePermissions,
                    accessibilityEnabled = accessibilityConnected,
                    onRequestBlePermissions = requestBlePermissions,
                    onOpenAccessibilitySettings = openAccessibility,
                    onStartScan = { controller.startScan() },
                    onStopScan = { controller.stopScan() },
                    onConnect = { address, name -> controller.connect(address, name) },
                    onReconnectLast = { controller.reconnectLast() },
                    onDisconnect = { controller.disconnect() },
                    onTogglePhoneSensor = { controller.setPhoneSensorRunning(it) },
                    onClearPacketLog = { controller.clearPacketLog() },
                )
            }
        }
    }
}
