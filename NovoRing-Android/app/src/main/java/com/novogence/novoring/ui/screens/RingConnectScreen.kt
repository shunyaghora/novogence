package com.novogence.novoring.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.BluetoothSearching
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.novogence.novoring.BuildConfig
import com.novogence.novoring.ble.PacketDirection
import com.novogence.novoring.ble.RingBleClient
import com.novogence.novoring.ble.RingConnectionState
import com.novogence.novoring.service.RingController
import com.novogence.novoring.ui.theme.NovoAmber
import com.novogence.novoring.ui.theme.NovoGreen
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun RingConnectScreen(
    bleState: RingBleClient.BleUiState,
    uiState: RingController.UiState,
    hasBlePermissions: Boolean,
    accessibilityEnabled: Boolean,
    onRequestBlePermissions: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnect: (address: String, name: String) -> Unit,
    onReconnectLast: () -> Unit,
    onDisconnect: () -> Unit,
    onTogglePhoneSensor: (Boolean) -> Unit,
    onClearPacketLog: () -> Unit,
) {
    val scroll = rememberScrollState()
    val clipboard = LocalClipboardManager.current
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }

    val scanning = bleState.connectionState == RingConnectionState.SCANNING
    val connected = bleState.connectionState == RingConnectionState.CONNECTED

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Ring Connection", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        if (!bleState.bluetoothAvailable || bleState.bluetoothOff) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Text(
                    text = if (!bleState.bluetoothAvailable) {
                        "Bluetooth hardware unavailable. You can still use the Phone Sensor below."
                    } else {
                        "Bluetooth is turned off. Enable Bluetooth to connect your ring."
                    },
                    modifier = Modifier.padding(14.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        bleState.lastError?.let { error ->
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Text(text = error, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
            }
        }

        // Connected status card
        if (connected) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = bleState.connectedName ?: bleState.connectedAddress ?: "Ring Connected",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val pollNote = if (bleState.autoPollActive) " · Auto-poll" else ""
                    Text(
                        text = "${"%.1f".format(uiState.sampleRateHz)} Hz · RX: ${bleState.packetsReceived} · Accel: ${bleState.accelSamplesReceived}$pollNote",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = onDisconnect) {
                        Text("Disconnect")
                    }
                }
            }
        }

        // Scan & pair card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Nearby Rings", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!connected && uiState.lastDeviceAddress != null && hasBlePermissions) {
                            OutlinedButton(onClick = onReconnectLast) {
                                Text("Reconnect")
                            }
                        }
                        if (!hasBlePermissions) {
                            Button(onClick = onRequestBlePermissions) { Text("Allow BLE") }
                        } else if (scanning) {
                            FilledTonalButton(onClick = onStopScan) {
                                Icon(Icons.Default.Stop, contentDescription = null)
                                Text(" Stop")
                            }
                        } else {
                            Button(onClick = onStartScan) {
                                Icon(Icons.AutoMirrored.Filled.BluetoothSearching, contentDescription = null)
                                Text(" Scan")
                            }
                        }
                    }
                }

                if (bleState.discovered.isEmpty()) {
                    Text(
                        text = if (scanning) "Scanning nearby Bluetooth devices…" else "Tap Scan to find your ring.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    bleState.discovered.forEach { ring ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(ring.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                val detail = when {
                                    ring.statusNote != null && ring.rssi == 0 -> "${ring.address} · ${ring.statusNote}"
                                    ring.statusNote != null -> "${ring.address} · ${ring.rssi} dBm · ${ring.statusNote}"
                                    else -> "${ring.address} · ${ring.rssi} dBm"
                                }
                                Text(
                                    text = detail,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (ring.isLikelyRing) NovoGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            FilledTonalButton(onClick = { onConnect(ring.address, ring.name) }) {
                                Text("Connect")
                            }
                        }
                        HorizontalDivider()
                    }
                }
            }
        }

        // Phone sensor fallback
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Use Phone Accelerometer", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = if (uiState.phoneSensorAvailable) {
                            "Record and trigger gestures with the phone's built-in 50 Hz sensor"
                        } else {
                            "No accelerometer sensor available on this phone"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = uiState.phoneSensorRunning,
                    enabled = uiState.phoneSensorAvailable,
                    onCheckedChange = onTogglePhoneSensor,
                )
            }
        }

        // Permissions
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Permissions", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                PermissionRow("Bluetooth", hasBlePermissions, onRequestBlePermissions)
                PermissionRow("Accessibility (Scroll / Tap / Back / Home)", accessibilityEnabled, onOpenAccessibilitySettings)
            }
        }

        // Collapsible BLE diagnostics
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showDiagnostics = !showDiagnostics },
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "BLE Diagnostics (${bleState.packetLog.size})",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Icon(
                        imageVector = if (showDiagnostics) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                    )
                }

                AnimatedVisibility(visible = showDiagnostics) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            IconButton(
                                onClick = {
                                    val text = bleState.packetLog.joinToString("\n") {
                                        "${if (it.direction == PacketDirection.INCOMING) "RX" else "TX"} ${it.hex} // ${it.summary}"
                                    }
                                    clipboard.setText(AnnotatedString(text))
                                },
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = "Copy diagnostics")
                            }
                            IconButton(onClick = onClearPacketLog) {
                                Icon(Icons.Default.DeleteSweep, contentDescription = "Clear diagnostics")
                            }
                        }

                        if (bleState.packetLog.isEmpty()) {
                            Text(
                                text = "No BLE packets logged yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())
                            bleState.packetLog.take(25).forEach { entry ->
                                Text(
                                    text = "${fmt.format(Date(entry.timestampMs))} ${if (entry.direction == PacketDirection.INCOMING) "RX" else "TX"} · ${entry.summary}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (entry.direction == PacketDirection.INCOMING) NovoGreen else MaterialTheme.colorScheme.primary,
                                )
                                if (entry.hex.isNotEmpty()) {
                                    Text(
                                        text = entry.hex,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    )
                                }
                                HorizontalDivider()
                            }
                        }
                    }
                }
            }
        }

        Text(
            text = "NovoRing v${BuildConfig.VERSION_NAME} · Local-only (no internet permission)",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun PermissionRow(label: String, granted: Boolean, onGrant: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = if (granted) NovoGreen else NovoAmber,
            )
            Text(label, style = MaterialTheme.typography.bodySmall)
        }
        if (!granted) {
            FilledTonalButton(onClick = onGrant) { Text("Grant") }
        }
    }
}
