package com.novogence.novoring.ui.screens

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
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.novogence.novoring.ble.AccelPacketFormat
import com.novogence.novoring.ble.DiscoveredRing
import com.novogence.novoring.ble.PacketDirection
import com.novogence.novoring.ble.RingBleClient
import com.novogence.novoring.ble.RingBleConfig
import com.novogence.novoring.ble.RingConnectionState
import com.novogence.novoring.ble.RingFamily
import com.novogence.novoring.ui.theme.NovoGreen
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun RingScanScreen(
    bleState: RingBleClient.BleUiState,
    bleConfig: RingBleConfig,
    simulatorRunning: Boolean,
    simulatorAvailable: Boolean,
    onRequestBlePermissions: () -> Unit,
    hasBlePermissions: Boolean,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnect: (address: String, family: RingFamily?, name: String) -> Unit,
    onDisconnect: () -> Unit,
    onStartStream: () -> Unit,
    onStopStream: () -> Unit,
    onToggleJringCamera: (Boolean) -> Unit,
    onUpdateBleConfig: (RingBleConfig) -> Unit,
    onToggleSimulator: (Boolean) -> Unit,
    onClearPacketLog: () -> Unit,
) {
    val scroll = rememberScrollState()
    val clipboard = LocalClipboardManager.current
    val scanning = bleState.connectionState == RingConnectionState.SCANNING
    val connected = bleState.connectionState == RingConnectionState.CONNECTED

    var serviceUuidText by remember(bleConfig.customServiceUuid) { mutableStateOf(bleConfig.customServiceUuid) }
    var notifyUuidText by remember(bleConfig.customNotifyUuid) { mutableStateOf(bleConfig.customNotifyUuid) }
    var writeUuidText by remember(bleConfig.customWriteUuid) { mutableStateOf(bleConfig.customWriteUuid) }
    var payloadOffsetText by remember(bleConfig.payloadOffset) { mutableStateOf(bleConfig.payloadOffset.toString()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Ring & BLE Stream", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        if (!bleState.bluetoothAvailable) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Text(
                    text = "Bluetooth hardware is unavailable on this device. You can still test gestures using the Phone IMU Simulator below.",
                    modifier = Modifier.padding(14.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        } else if (bleState.bluetoothOff) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            ) {
                Text(
                    text = "Bluetooth is turned off. Enable Bluetooth in system settings to scan for your smart ring.",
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

        // Connected controls
        if (connected) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "${bleState.connectedName ?: bleState.connectedAddress}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${bleState.activeFamily?.displayName ?: "BLE"} · RX packets: ${bleState.packetsReceived} · Accel samples: ${bleState.accelSamplesReceived}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (bleState.activeFamily == RingFamily.JRING_56FF) {
                            Button(onClick = { onToggleJringCamera(!bleState.isStreaming) }) {
                                Text(if (bleState.isStreaming) "Disable 0x07 Camera" else "Enable 0x07 Camera")
                            }
                        } else if (bleState.activeFamily == RingFamily.COLMI_QRING) {
                            if (bleState.isStreaming) {
                                FilledTonalButton(onClick = onStopStream) {
                                    Icon(Icons.Default.Stop, contentDescription = null)
                                    Text("Stop 0xA1")
                                }
                            } else {
                                Button(onClick = onStartStream) {
                                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                                    Text("Start 0xA1 Stream")
                                }
                            }
                        }
                        OutlinedButton(onClick = onDisconnect) { Text("Disconnect") }
                    }
                }
            }
        }

        // Scan card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Nearby Rings", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    if (!hasBlePermissions) {
                        Button(onClick = onRequestBlePermissions) { Text("Grant BLE") }
                    } else if (scanning) {
                        FilledTonalButton(onClick = onStopScan) {
                            Icon(Icons.Default.Stop, contentDescription = null)
                            Text("Stop")
                        }
                    } else {
                        Button(onClick = onStartScan) {
                            Icon(Icons.AutoMirrored.Filled.BluetoothSearching, contentDescription = null)
                            Text("Scan")
                        }
                    }
                }

                if (bleState.discovered.isEmpty()) {
                    Text(
                        text = if (scanning) "Scanning for Colmi/QRing, Jring (56ff), and BLE peripherals…" else "Wake your ring (remove from charger briefly) and tap Scan.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    bleState.discovered.forEach { ring ->
                        DiscoveredRingRow(ring = ring, onConnect = onConnect)
                        HorizontalDivider()
                    }
                }
            }
        }

        // Phone IMU simulator
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Phone IMU Simulator", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = if (simulatorAvailable) {
                            "Feed the phone's 50 Hz accelerometer into the gesture engine to test without a ring"
                        } else {
                            "No accelerometer sensor found on this device"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = simulatorRunning,
                    enabled = simulatorAvailable,
                    onCheckedChange = onToggleSimulator,
                )
            }
        }

        // Protocol decoder configuration
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Accelerometer Packet Decoder", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                AccelPacketFormat.entries.forEach { format ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onUpdateBleConfig(bleConfig.copy(packetFormat = format)) }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = bleConfig.packetFormat == format,
                            onClick = { onUpdateBleConfig(bleConfig.copy(packetFormat = format)) },
                            label = { Text(format.displayName) },
                        )
                    }
                }
                Text(
                    text = bleConfig.packetFormat.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text("Full-Scale Range (±g)", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(2f, 4f, 8f, 16f).forEach { range ->
                        FilterChip(
                            selected = bleConfig.scaleRangeG == range,
                            onClick = { onUpdateBleConfig(bleConfig.copy(scaleRangeG = range)) },
                            label = { Text("±${range.toInt()}g") },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Auto-start Colmi 0xA1 0x04 on connect", style = MaterialTheme.typography.bodySmall)
                    Switch(
                        checked = bleConfig.autoStartStream,
                        onCheckedChange = { onUpdateBleConfig(bleConfig.copy(autoStartStream = it)) },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Poll fallback (0xA1 0x03)", style = MaterialTheme.typography.bodySmall)
                        Text(
                            "For rings that only reply when polled (~${1000 / bleConfig.pollIntervalMs.coerceAtLeast(1)} Hz)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = bleConfig.enablePollFallback,
                        onCheckedChange = { onUpdateBleConfig(bleConfig.copy(enablePollFallback = it)) },
                    )
                }

                OutlinedTextField(
                    value = payloadOffsetText,
                    onValueChange = { txt ->
                        payloadOffsetText = txt.filter { it.isDigit() }
                        payloadOffsetText.toIntOrNull()?.let { offset ->
                            onUpdateBleConfig(bleConfig.copy(payloadOffset = offset.coerceIn(0, 64)))
                        }
                    },
                    label = { Text("Generic payload byte offset") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text("Custom UUIDs (Generic BLE mode)", style = MaterialTheme.typography.labelMedium)
                OutlinedTextField(
                    value = serviceUuidText,
                    onValueChange = { serviceUuidText = it },
                    label = { Text("Service UUID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = notifyUuidText,
                    onValueChange = { notifyUuidText = it },
                    label = { Text("Notify UUID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = writeUuidText,
                    onValueChange = { writeUuidText = it },
                    label = { Text("Write UUID (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(
                    onClick = {
                        onUpdateBleConfig(
                            bleConfig.copy(
                                customServiceUuid = serviceUuidText.trim(),
                                customNotifyUuid = notifyUuidText.trim(),
                                customWriteUuid = writeUuidText.trim(),
                            )
                        )
                    },
                ) {
                    Text("Save Custom UUIDs")
                }
            }
        }

        // Raw BLE packet console
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Raw BLE Packet Console (${bleState.packetLog.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Row {
                        IconButton(
                            onClick = {
                                val text = bleState.packetLog.joinToString("\n") {
                                    "${it.direction.name.take(2)} [${it.characteristicUuid}] ${it.hex}  // ${it.summary}"
                                }
                                clipboard.setText(AnnotatedString(text))
                            },
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = "Copy log")
                        }
                        IconButton(onClick = onClearPacketLog) {
                            Icon(Icons.Default.DeleteSweep, contentDescription = "Clear log")
                        }
                    }
                }
                if (bleState.packetLog.isEmpty()) {
                    Text(
                        text = "No BLE packets captured yet. Use this console to verify unknown ring opcodes and byte layouts.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())
                    bleState.packetLog.take(25).forEach { entry ->
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = "${fmt.format(Date(entry.timestampMs))} ${if (entry.direction == PacketDirection.INCOMING) "RX" else "TX"} [${entry.characteristicUuid}]",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (entry.direction == PacketDirection.INCOMING) NovoGreen else MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = entry.hex,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                            )
                            Text(
                                text = entry.summary,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun DiscoveredRingRow(
    ring: DiscoveredRing,
    onConnect: (address: String, family: RingFamily?, name: String) -> Unit,
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = ring.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(
                text = "${ring.address} · ${ring.rssi} dBm · ${ring.family?.displayName ?: "Unclassified"}",
                style = MaterialTheme.typography.labelSmall,
                color = if (ring.isLikelyRing) NovoGreen else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(
                onClick = { onConnect(ring.address, ring.family ?: RingFamily.GENERIC_BLE, ring.name) },
            ) {
                Text("Connect")
            }
            OutlinedButton(
                onClick = { menuExpanded = true },
                modifier = Modifier.padding(start = 4.dp),
            ) {
                Text("As…")
            }
            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                RingFamily.entries.forEach { family ->
                    DropdownMenuItem(
                        text = { Text(family.displayName) },
                        onClick = {
                            menuExpanded = false
                            onConnect(ring.address, family, ring.name)
                        },
                    )
                }
            }
        }
    }
}
