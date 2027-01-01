package com.novogence.novoring.ui.screens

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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.novogence.novoring.gesture.AxisSlot
import com.novogence.novoring.gesture.GestureConfig
import com.novogence.novoring.gesture.SensitivityPreset
import com.novogence.novoring.service.RingController
import com.novogence.novoring.ui.theme.NovoAmber
import com.novogence.novoring.ui.theme.NovoGreen
import com.novogence.novoring.ui.theme.NovoRed
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(
    appSettings: RingController.AppSettingsState,
    telemetry: RingController.TelemetryState,
    hasBlePermissions: Boolean,
    accessibilityEnabled: Boolean,
    notificationsEnabled: Boolean,
    ignoringBatteryOptimizations: Boolean,
    onApplyPreset: (SensitivityPreset) -> Unit,
    onUpdateGestureConfig: (GestureConfig) -> Unit,
    onStartCalibration: () -> Unit,
    onResetCalibration: () -> Unit,
    onSetHaptics: (Boolean) -> Unit,
    onSetForegroundService: (Boolean) -> Unit,
    onRequestBlePermissions: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onClearActionLog: () -> Unit,
) {
    val scroll = rememberScrollState()
    val cfg = appSettings.gestureConfig

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Tuning & Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        // Permissions & services checklist
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Permissions & Services", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                CheckRow("Bluetooth Scan & Connect", hasBlePermissions, onRequestBlePermissions)
                CheckRow("Accessibility (Scroll / Tap / Close)", accessibilityEnabled, onOpenAccessibilitySettings)
                CheckRow("Notifications (Foreground status)", notificationsEnabled, onRequestNotificationPermission)
                CheckRow("Unrestricted Battery", ignoringBatteryOptimizations, onRequestBatteryExemption)
            }
        }

        // Sensitivity & thresholds
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Gesture Sensitivity", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SensitivityPreset.entries.forEach { preset ->
                        FilterChip(
                            selected = cfg.sensitivity == preset,
                            onClick = { onApplyPreset(preset) },
                            label = { Text(preset.displayName.substringBefore(" ")) },
                        )
                    }
                }

                LabeledSlider(
                    label = "Tap threshold",
                    valueText = "%.2fg".format(cfg.tapThresholdG),
                    value = cfg.tapThresholdG,
                    range = 0.4f..2.6f,
                    onChange = { onUpdateGestureConfig(cfg.copy(tapThresholdG = it)) },
                )
                LabeledSlider(
                    label = "Flick threshold",
                    valueText = "%.2fg".format(cfg.flickThresholdG),
                    value = cfg.flickThresholdG,
                    range = 0.5f..2.8f,
                    onChange = { onUpdateGestureConfig(cfg.copy(flickThresholdG = it)) },
                )
                LabeledSlider(
                    label = "Twist angle",
                    valueText = "%.0f°".format(cfg.twistAngleDeg),
                    value = cfg.twistAngleDeg,
                    range = 25f..95f,
                    onChange = { onUpdateGestureConfig(cfg.copy(twistAngleDeg = it)) },
                )
                LabeledSlider(
                    label = "Shake threshold",
                    valueText = "%.2fg".format(cfg.shakeThresholdG),
                    value = cfg.shakeThresholdG,
                    range = 0.9f..3.0f,
                    onChange = { onUpdateGestureConfig(cfg.copy(shakeThresholdG = it)) },
                )
                LabeledSlider(
                    label = "Cooldown",
                    valueText = "${cfg.cooldownMs} ms",
                    value = cfg.cooldownMs.toFloat(),
                    range = 150f..900f,
                    onChange = { onUpdateGestureConfig(cfg.copy(cooldownMs = it.toLong())) },
                )
                LabeledSlider(
                    label = "Double/Triple tap window",
                    valueText = "${cfg.doubleTapWindowMs} ms",
                    value = cfg.doubleTapWindowMs.toFloat(),
                    range = 220f..700f,
                    onChange = { onUpdateGestureConfig(cfg.copy(doubleTapWindowMs = it.toLong())) },
                )

                ToggleRow(
                    title = "Low-latency single tap",
                    subtitle = "Fire Single Tap immediately (disables Double/Triple Tap delay)",
                    checked = cfg.lowLatencySingleTap,
                    onCheckedChange = { onUpdateGestureConfig(cfg.copy(lowLatencySingleTap = it)) },
                )
                ToggleRow(
                    title = "Twist CW / CCW gestures",
                    subtitle = "Detect finger/wrist roll angle transitions",
                    checked = cfg.enableTwistGestures,
                    onCheckedChange = { onUpdateGestureConfig(cfg.copy(enableTwistGestures = it)) },
                )
                ToggleRow(
                    title = "Shake gesture",
                    subtitle = "Detect 3+ rapid alternating peaks",
                    checked = cfg.enableShakeGesture,
                    onCheckedChange = { onUpdateGestureConfig(cfg.copy(enableShakeGesture = it)) },
                )
            }
        }

        // Axis orientation & handedness
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Ring Orientation & Axes", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                AxisRow("Horizontal (Left/Right)", cfg.orientation.horizontalAxis) {
                    onUpdateGestureConfig(cfg.copy(orientation = cfg.orientation.copy(horizontalAxis = it)))
                }
                AxisRow("Vertical (Up/Down)", cfg.orientation.verticalAxis) {
                    onUpdateGestureConfig(cfg.copy(orientation = cfg.orientation.copy(verticalAxis = it)))
                }
                AxisRow("Tap Axis", cfg.orientation.tapAxis) {
                    onUpdateGestureConfig(cfg.copy(orientation = cfg.orientation.copy(tapAxis = it)))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = cfg.orientation.invertX,
                        onClick = { onUpdateGestureConfig(cfg.copy(orientation = cfg.orientation.copy(invertX = !cfg.orientation.invertX))) },
                        label = { Text("Invert X") },
                    )
                    FilterChip(
                        selected = cfg.orientation.invertY,
                        onClick = { onUpdateGestureConfig(cfg.copy(orientation = cfg.orientation.copy(invertY = !cfg.orientation.invertY))) },
                        label = { Text("Invert Y") },
                    )
                    FilterChip(
                        selected = cfg.orientation.invertZ,
                        onClick = { onUpdateGestureConfig(cfg.copy(orientation = cfg.orientation.copy(invertZ = !cfg.orientation.invertZ))) },
                        label = { Text("Invert Z") },
                    )
                }
                ToggleRow(
                    title = "Left-hand mirror",
                    subtitle = "Flip horizontal Left/Right flicks for left-hand wear",
                    checked = cfg.orientation.leftHandMirror,
                    onCheckedChange = { onUpdateGestureConfig(cfg.copy(orientation = cfg.orientation.copy(leftHandMirror = it))) },
                )
            }
        }

        // Calibration
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Sensor Rest Calibration", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "Current bias offset: (%.3f, %.3f, %.3f) g".format(cfg.biasXG, cfg.biasYG, cfg.biasZG),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                telemetry.calibrationMessage?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onStartCalibration,
                        enabled = !telemetry.isCalibrating,
                    ) {
                        Text(if (telemetry.isCalibrating) "Sampling (${telemetry.calibrationSampleCount}/40)…" else "Calibrate Rest")
                    }
                    OutlinedButton(onClick = onResetCalibration) {
                        Text("Reset Bias")
                    }
                }
            }
        }

        // Behavior
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Behavior", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                ToggleRow(
                    title = "Haptic confirmation",
                    subtitle = "Vibrate subtly when a gesture triggers an action",
                    checked = appSettings.hapticsEnabled,
                    onCheckedChange = onSetHaptics,
                )
                ToggleRow(
                    title = "Background keep-alive service",
                    subtitle = "Keep BLE accelerometer streaming active across other apps",
                    checked = appSettings.foregroundServiceEnabled,
                    onCheckedChange = onSetForegroundService,
                )
            }
        }

        // Action execution log
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Action Log (${telemetry.actionLog.size})", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    IconButton(onClick = onClearActionLog) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "Clear log")
                    }
                }
                if (telemetry.actionLog.isEmpty()) {
                    Text(
                        text = "No gestures executed yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                    telemetry.actionLog.take(20).forEach { entry ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${fmt.format(Date(entry.timestampMs))} · ${entry.gestureName} → ${entry.actionLabel}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = entry.detail,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (entry.success) MaterialTheme.colorScheme.onSurfaceVariant else NovoRed,
                                )
                            }
                        }
                        HorizontalDivider(modifier = Modifier.padding(vertical = 2.dp))
                    }
                }
            }
        }

        // Attribution
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("About & Attribution", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "NovoRing v${com.novogence.novoring.BuildConfig.VERSION_NAME} by NOVOGENCE · Strictly local (no INTERNET permission, no cloud sync, no health tracking).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "BLE transport hardening and Colmi/56ff UUIDs adapted from PulseLoopAndroid (github.com/foureight84/PulseLoopAndroid), ported from PulseLoop iOS by Saksham Bhutani, licensed under CC BY 4.0.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun CheckRow(label: String, granted: Boolean, onFix: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.weight(1f),
        ) {
            Icon(
                imageVector = if (granted) Icons.Default.CheckCircle else Icons.Default.Warning,
                contentDescription = null,
                tint = if (granted) NovoGreen else NovoAmber,
            )
            Text(label, style = MaterialTheme.typography.bodySmall)
        }
        if (!granted) {
            FilledTonalButton(onClick = onFix) { Text("Grant") }
        }
    }
}

@Composable
private fun LabeledSlider(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodySmall)
            Text(valueText, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        }
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun AxisRow(label: String, selected: AxisSlot, onSelect: (AxisSlot) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AxisSlot.entries.forEach { slot ->
                FilterChip(
                    selected = selected == slot,
                    onClick = { onSelect(slot) },
                    label = { Text(slot.label) },
                )
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
