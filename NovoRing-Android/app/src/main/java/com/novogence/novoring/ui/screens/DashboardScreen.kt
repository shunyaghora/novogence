package com.novogence.novoring.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.novogence.novoring.ble.RingBleClient
import com.novogence.novoring.ble.RingConnectionState
import com.novogence.novoring.gesture.RingGesture
import com.novogence.novoring.gesture.TrainedGestureDetection
import com.novogence.novoring.service.RingController
import com.novogence.novoring.ui.components.AccelWaveformChart
import com.novogence.novoring.ui.theme.NovoAmber
import com.novogence.novoring.ui.theme.NovoGreen
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(
    bleState: RingBleClient.BleUiState,
    appSettings: RingController.AppSettingsState,
    telemetry: RingController.TelemetryState,
    lastTrainedDetection: TrainedGestureDetection? = null,
    accessibilityEnabled: Boolean,
    onOpenRingTab: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onToggleArmed: (Boolean) -> Unit,
    onToggleSimulator: (Boolean) -> Unit,
    onManualGesture: (RingGesture) -> Unit,
    onReconnect: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val scroll = rememberScrollState()
    val connected = bleState.connectionState == RingConnectionState.CONNECTED
    val lowRateWarning = connected && bleState.isStreaming && telemetry.sampleRateHz in 0.1f..12f

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "NovoRing",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = "Smart-ring accelerometer gesture controller · local only",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        // Connection hero card
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = if (connected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant
                },
            ),
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = if (connected) Icons.Default.BluetoothConnected else Icons.Default.BluetoothDisabled,
                            contentDescription = null,
                            tint = if (connected) NovoGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Column {
                            Text(
                                text = when {
                                    connected -> bleState.connectedName ?: "Ring Connected"
                                    bleState.connectionState == RingConnectionState.CONNECTING -> "Connecting…"
                                    bleState.connectionState == RingConnectionState.RECONNECTING -> "Reconnecting…"
                                    telemetry.simulatorRunning -> "Phone IMU Simulator Active"
                                    else -> "No Ring Connected"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = when {
                                    connected -> "${bleState.activeFamily?.displayName ?: "BLE"} · %.1f Hz".format(telemetry.sampleRateHz)
                                    telemetry.simulatorRunning -> "Streaming phone accelerometer · %.1f Hz".format(telemetry.sampleRateHz)
                                    appSettings.bleConfig.lastDeviceName != null -> "Last: ${appSettings.bleConfig.lastDeviceName}"
                                    else -> "Scan in the Ring tab or try Phone IMU Simulator"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (connected) {
                        OutlinedButton(onClick = onDisconnect) { Text("Disconnect") }
                    } else {
                        Button(onClick = onOpenRingTab) { Text("Pair / Scan Ring") }
                        if (appSettings.bleConfig.lastDeviceAddress != null) {
                            FilledTonalButton(onClick = onReconnect) { Text("Reconnect") }
                        }
                    }
                }
            }
        }

        // Low sample rate firmware advisory
        if (lowRateWarning) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = NovoAmber.copy(alpha = 0.16f)),
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(Icons.Default.Warning, contentDescription = null, tint = NovoAmber)
                    Text(
                        text = "Low stream rate (%.1f Hz). Stock Colmi R02/R06/R10 firmware throttles 0xA1 to ~1 Hz. For responsive flick/tap detection, use higher-rate firmware (e.g., ~50 Hz mod) or test with Phone IMU Simulator."
                            .format(telemetry.sampleRateHz),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        // Arm / Pause card
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = if (appSettings.armed) Icons.Default.CheckCircle else Icons.Default.PauseCircle,
                        contentDescription = null,
                        tint = if (appSettings.armed) NovoGreen else NovoAmber,
                    )
                    Column {
                        Text(
                            text = if (appSettings.armed) "Gesture Actions Armed" else "Gesture Actions Paused",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = if (appSettings.armed) {
                                "Detected finger movements trigger mapped phone actions"
                            } else {
                                "Signals still plot below, but phone actions are suppressed"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Switch(checked = appSettings.armed, onCheckedChange = onToggleArmed)
            }
        }

        // Accessibility Service banner
        if (!accessibilityEnabled) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.AccessibilityNew, contentDescription = null)
                        Column {
                            Text("Enable Accessibility for Scroll/Tap/Close", style = MaterialTheme.typography.labelLarge)
                            Text(
                                "Media & Open App work now; enable NovoRing Gesture Control for touch gestures.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                    FilledTonalButton(onClick = onOpenAccessibilitySettings) {
                        Text("Enable")
                    }
                }
            }
        }

        // Live accelerometer waveform
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(Icons.Default.Sensors, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("Live Accelerometer Signal", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                    Text(
                        text = "%.1f Hz · Peak %.2fg".format(telemetry.sampleRateHz, telemetry.recentPeakG),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                AccelWaveformChart(
                    samples = telemetry.waveform,
                    thresholdG = minOf(appSettings.gestureConfig.tapThresholdG, appSettings.gestureConfig.flickThresholdG),
                )

                val s = telemetry.latestSample
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    AxisStat("X (H)", s?.linearXG ?: 0f)
                    AxisStat("Y (V)", s?.linearYG ?: 0f)
                    AxisStat("Z (Tap)", s?.linearZG ?: 0f)
                    AxisStat("|a_lin|", s?.linearMagnitudeG ?: 0f)
                }

                if (telemetry.simulatorAvailable) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Phone IMU Simulator (test without ring)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Switch(checked = telemetry.simulatorRunning, onCheckedChange = onToggleSimulator)
                    }
                }
            }
        }

        // Last detected gesture
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Default.TouchApp, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                    Text("Last Gesture", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                }
                val lastBuiltIn = telemetry.lastGesture
                val showTrained = lastTrainedDetection != null &&
                    (lastBuiltIn == null || lastTrainedDetection.timestampMs >= lastBuiltIn.timestampMs)
                if (!showTrained && lastBuiltIn == null) {
                    Text(
                        text = "No gesture detected yet",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (showTrained && lastTrainedDetection != null) {
                    val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(lastTrainedDetection.timestampMs))
                    val pct = (lastTrainedDetection.confidence * 100f).roundToInt()
                    Text(
                        text = "${lastTrainedDetection.gesture.name}  ·  $pct%  ·  $timeStr (${lastTrainedDetection.source.label})",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    telemetry.lastActionSummary?.let {
                        Text(
                            text = "Action: $it",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (lastBuiltIn != null) {
                    val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(lastBuiltIn.timestampMs))
                    val unitStr = if (lastBuiltIn.gesture == RingGesture.TWIST_CW || lastBuiltIn.gesture == RingGesture.TWIST_CCW) {
                        "%.0f°".format(lastBuiltIn.peakG)
                    } else {
                        "%.2fg".format(lastBuiltIn.peakG)
                    }
                    Text(
                        text = "${lastBuiltIn.gesture.displayName}  ·  $unitStr  ·  $timeStr (${lastBuiltIn.source.label})",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    telemetry.lastActionSummary?.let {
                        Text(
                            text = "Action: $it",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // Quick manual triggers to verify mappings
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Quick Test Triggers", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "Simulate any gesture right now to verify your action mappings:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(
                        RingGesture.FLICK_UP,
                        RingGesture.FLICK_DOWN,
                        RingGesture.SINGLE_TAP,
                        RingGesture.DOUBLE_TAP,
                        RingGesture.FLICK_LEFT,
                        RingGesture.FLICK_RIGHT,
                        RingGesture.TWIST_CW,
                        RingGesture.TWIST_CCW,
                        RingGesture.SHAKE,
                    ).forEach { gesture ->
                        AssistChip(
                            onClick = { onManualGesture(gesture) },
                            label = { Text(gesture.displayName) },
                            leadingIcon = { Icon(Icons.Default.PlayArrow, contentDescription = null) },
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun AxisStat(label: String, value: Float) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            text = "%+.2fg".format(value),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
