package com.novogence.bttoggle.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novogence.bttoggle.bluetooth.ConnectionState
import com.novogence.bttoggle.ui.BtToggleUiState
import com.novogence.bttoggle.ui.theme.ConnectedGreen
import com.novogence.bttoggle.ui.theme.ConnectingAmber
import com.novogence.bttoggle.ui.theme.DisabledGray
import com.novogence.bttoggle.ui.theme.DisconnectedRed

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainToggleScreen(
    uiState: BtToggleUiState,
    onToggleClick: () -> Unit,
    onSelectDeviceClick: () -> Unit,
    onCloseClick: () -> Unit,
    onOpenBluetoothSettings: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "BT Toggle",
                        fontWeight = FontWeight.SemiBold
                    )
                },
                actions = {
                    IconButton(onClick = onCloseClick) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Close app"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top section: configured device card
            ConfiguredDeviceCard(
                deviceName = uiState.savedDevice?.name,
                deviceAddress = uiState.savedDevice?.address,
                isBluetoothEnabled = uiState.isBluetoothEnabled,
                onSelectDeviceClick = onSelectDeviceClick
            )

            // Center section: large round toggle button
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.weight(1f)
            ) {
                if (!uiState.isBluetoothSupported) {
                    Text(
                        text = "Bluetooth is not supported on this device.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center
                    )
                } else {
                    LargeBluetoothToggleButton(
                        connectionState = uiState.connectionState,
                        hasSavedDevice = uiState.savedDevice != null,
                        isBluetoothEnabled = uiState.isBluetoothEnabled,
                        onClick = {
                            if (uiState.savedDevice != null) {
                                onToggleClick()
                            } else {
                                onSelectDeviceClick()
                            }
                        }
                    )
                }
            }

            // Bottom section: status / error feedback or Bluetooth off hint
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (uiState.statusMessage != null) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer
                        ),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = uiState.statusMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                textAlign = TextAlign.Center
                            )
                            if (uiState.needsSystemBluetoothSettings) {
                                Spacer(modifier = Modifier.height(10.dp))
                                OutlinedButton(onClick = onOpenBluetoothSettings) {
                                    Icon(
                                        imageVector = Icons.Rounded.Settings,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Open Bluetooth Settings")
                                }
                            }
                        }
                    }
                } else if (!uiState.isBluetoothEnabled && uiState.savedDevice != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.BluetoothDisabled,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Bluetooth is off. Tap the button to turn it on and connect.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConfiguredDeviceCard(
    deviceName: String?,
    deviceAddress: String?,
    isBluetoothEnabled: Boolean,
    onSelectDeviceClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "TARGET BLUETOOTH DEVICE",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                if (deviceName != null) {
                    Text(
                        text = deviceName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!deviceAddress.isNullOrBlank()) {
                        Text(
                            text = deviceAddress,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Text(
                        text = "No device selected",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = if (isBluetoothEnabled) {
                            "Choose from previously paired devices"
                        } else {
                            "Turn on Bluetooth to choose a paired device"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Button(onClick = onSelectDeviceClick) {
                Text(if (deviceName == null) "Select" else "Change")
            }
        }
    }
}

@Composable
private fun LargeBluetoothToggleButton(
    connectionState: ConnectionState,
    hasSavedDevice: Boolean,
    isBluetoothEnabled: Boolean,
    onClick: () -> Unit
) {
    val targetColor = when {
        !hasSavedDevice -> DisabledGray
        connectionState == ConnectionState.CONNECTED -> ConnectedGreen
        connectionState == ConnectionState.CONNECTING -> ConnectingAmber
        else -> DisconnectedRed
    }

    val animatedColor by animateColorAsState(
        targetValue = targetColor,
        animationSpec = tween(durationMillis = 300),
        label = "ToggleButtonColor"
    )

    val statusLabel = when {
        !hasSavedDevice -> "NO DEVICE"
        connectionState == ConnectionState.CONNECTED -> "CONNECTED"
        connectionState == ConnectionState.CONNECTING -> "CONNECTING"
        else -> "DISCONNECTED"
    }

    val helperLabel = when {
        !hasSavedDevice -> "Tap to choose a paired device"
        connectionState == ConnectionState.CONNECTED -> "Tap to disconnect"
        connectionState == ConnectionState.CONNECTING -> "Tap to cancel"
        !isBluetoothEnabled -> "Tap to enable Bluetooth & connect"
        else -> "Tap to connect"
    }

    // Outer halo ring
    Surface(
        shape = CircleShape,
        color = animatedColor.copy(alpha = 0.16f),
        border = BorderStroke(2.dp, animatedColor.copy(alpha = 0.35f)),
        modifier = Modifier.size(308.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(268.dp)
                    .shadow(elevation = 12.dp, shape = CircleShape)
                    .clip(CircleShape)
                    .background(animatedColor)
                    .clickable(onClick = onClick)
                    .padding(horizontal = 16.dp, vertical = 20.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    if (connectionState == ConnectionState.CONNECTING) {
                        CircularProgressIndicator(
                            color = Color.White,
                            strokeWidth = 4.dp,
                            modifier = Modifier.size(64.dp)
                        )
                    } else {
                        Icon(
                            imageVector = when (connectionState) {
                                ConnectionState.CONNECTED -> Icons.Rounded.BluetoothConnected
                                else -> Icons.Rounded.Bluetooth
                            },
                            contentDescription = statusLabel,
                            tint = Color.White,
                            modifier = Modifier.size(72.dp)
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip
                    )

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = helperLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.9f),
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}
