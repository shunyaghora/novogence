package com.novogence.novoring.ui.screens

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Sensors
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.novogence.novoring.actions.ActionBinding
import com.novogence.novoring.actions.ActionCategory
import com.novogence.novoring.actions.ActionType
import com.novogence.novoring.ble.RingBleClient
import com.novogence.novoring.ble.RingConnectionState
import com.novogence.novoring.gesture.GestureTrainingState
import com.novogence.novoring.gesture.RingGesture
import com.novogence.novoring.gesture.TrainedGesture
import com.novogence.novoring.gesture.TrainedGestureRecognizer
import com.novogence.novoring.service.RingController
import com.novogence.novoring.ui.components.AccelWaveformChart
import com.novogence.novoring.ui.components.TrainedGesturePreviewChart
import com.novogence.novoring.ui.theme.NovoAmber
import com.novogence.novoring.ui.theme.NovoBlueLight
import com.novogence.novoring.ui.theme.NovoGreen
import com.novogence.novoring.ui.theme.NovoRed
import com.novogence.novoring.ui.theme.NovoTeal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private enum class GesturesSubTab(val label: String) {
    TRAINING("Gesture Training"),
    BUILT_IN("Built-in Mappings"),
}

private sealed class ActionPickerTarget {
    data class BuiltIn(val gesture: RingGesture) : ActionPickerTarget()
    data class Trained(val gesture: TrainedGesture) : ActionPickerTarget()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GesturesScreen(
    bleState: RingBleClient.BleUiState,
    appSettings: RingController.AppSettingsState,
    telemetry: RingController.TelemetryState,
    trainingState: GestureTrainingState,
    accessibilityEnabled: Boolean,
    onOpenRingTab: () -> Unit,
    onStartRawDataMode: () -> Unit,
    onStopRawDataMode: () -> Unit,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onDiscardRecording: () -> Unit,
    onSaveTrainedGesture: (String) -> Boolean,
    onRenameTrainedGesture: (String, String) -> Unit,
    onDeleteTrainedGesture: (String) -> Unit,
    onSetTrainedGestureEnabled: (String, Boolean) -> Unit,
    onAddActionToTrainedGesture: (String, ActionBinding) -> Unit,
    onRemoveActionFromTrainedGesture: (String, Int) -> Unit,
    onToggleActionTriggers: (Boolean) -> Unit,
    onArmGlobal: () -> Unit,
    onUpdateMapping: (RingGesture, ActionBinding) -> Unit,
    onResetDefaults: () -> Unit,
    onTestAction: (ActionBinding) -> Unit,
) {
    val scroll = rememberScrollState()
    var activeSubTab by rememberSaveable { mutableStateOf(GesturesSubTab.TRAINING) }

    var actionPickerTarget by remember { mutableStateOf<ActionPickerTarget?>(null) }
    var appPickerTarget by remember { mutableStateOf<ActionPickerTarget?>(null) }
    var pointPickerTarget by remember { mutableStateOf<ActionPickerTarget?>(null) }

    var expandedGestureId by rememberSaveable { mutableStateOf<String?>(null) }
    var gestureNameInput by rememberSaveable { mutableStateOf("") }
    var renamingGesture by remember { mutableStateOf<TrainedGesture?>(null) }
    var deletingGesture by remember { mutableStateOf<TrainedGesture?>(null) }

    val bleConnected = bleState.connectionState == RingConnectionState.CONNECTED
    val rawDataActive = (bleConnected && bleState.isStreaming) || telemetry.simulatorRunning
    val activeSourceLabel = when {
        bleConnected && bleState.isStreaming -> bleState.connectedName ?: "BLE Ring"
        telemetry.simulatorRunning -> "Phone IMU"
        else -> null
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "Gestures",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GesturesSubTab.entries.forEach { tab ->
                FilterChip(
                    selected = activeSubTab == tab,
                    onClick = { activeSubTab = tab },
                    label = {
                        val suffix = if (tab == GesturesSubTab.TRAINING && appSettings.trainedGestures.isNotEmpty()) {
                            " (${appSettings.trainedGestures.size})"
                        } else {
                            ""
                        }
                        Text("${tab.label}$suffix")
                    },
                    leadingIcon = if (activeSubTab == tab) {
                        { Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    } else null,
                )
            }
        }

        if (activeSubTab == GesturesSubTab.TRAINING) {
            // 1. Raw Data Mode card
            RawDataModeCard(
                bleConnected = bleConnected,
                rawDataActive = rawDataActive,
                activeSourceLabel = activeSourceLabel,
                telemetry = telemetry,
                thresholdG = minOf(
                    appSettings.gestureConfig.tapThresholdG,
                    appSettings.gestureConfig.flickThresholdG,
                ),
                onStartRawDataMode = onStartRawDataMode,
                onStopRawDataMode = onStopRawDataMode,
                onOpenRingTab = onOpenRingTab,
            )

            // 2. Action Triggers switch card
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Bolt,
                                contentDescription = null,
                                tint = if (appSettings.trainedActionTriggersEnabled) NovoGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Column {
                                Text(
                                    text = "Action Triggers",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = if (appSettings.trainedActionTriggersEnabled) {
                                        "Actions trigger when gesture is detected with 80%+ confidence"
                                    } else {
                                        "Gestures still detect live, but configured actions are paused"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Switch(
                            checked = appSettings.trainedActionTriggersEnabled,
                            onCheckedChange = onToggleActionTriggers,
                        )
                    }

                    if (appSettings.trainedActionTriggersEnabled && !appSettings.armed) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Global Gesture Actions are paused on Dashboard",
                                style = MaterialTheme.typography.labelSmall,
                                color = NovoAmber,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = onArmGlobal) {
                                Text("Arm")
                            }
                        }
                    }
                }
            }

            // 3. Record a Gesture card
            RecordGestureCard(
                rawDataActive = rawDataActive,
                trainingState = trainingState,
                gestureNameInput = gestureNameInput,
                onGestureNameChange = { gestureNameInput = it },
                onStartRecording = onStartRecording,
                onStopRecording = onStopRecording,
                onDiscardRecording = {
                    gestureNameInput = ""
                    onDiscardRecording()
                },
                onSaveGesture = {
                    if (onSaveTrainedGesture(gestureNameInput)) {
                        gestureNameInput = ""
                    }
                },
            )

            // 4. Live Detection card (when Raw Data Mode active and gestures exist)
            if (rawDataActive && appSettings.trainedGestures.isNotEmpty() && !trainingState.isRecording) {
                LiveRecognitionCard(
                    trainingState = trainingState,
                    actionTriggersEnabled = appSettings.trainedActionTriggersEnabled,
                )
            }

            // 5. Saved Gestures section
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Saved Gestures (${appSettings.trainedGestures.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Click on a saved gesture to expand details and select \"Add Action\" to configure triggers.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (appSettings.trainedGestures.isEmpty()) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "No trained gestures yet",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Start Raw Data Mode above, click \"Start Recording\", perform your gesture (20–30+ samples), then click \"Stop Recording\" to name and save it.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else {
                    appSettings.trainedGestures.forEach { gesture ->
                        val isExpanded = expandedGestureId == gesture.id
                        val liveConfidence = if (rawDataActive && gesture.enabled) {
                            trainingState.liveScores[gesture.id]
                        } else null

                        SavedGestureCard(
                            gesture = gesture,
                            expanded = isExpanded,
                            liveConfidence = liveConfidence,
                            accessibilityEnabled = accessibilityEnabled,
                            onToggleExpand = {
                                expandedGestureId = if (isExpanded) null else gesture.id
                            },
                            onToggleEnabled = { enabled ->
                                onSetTrainedGestureEnabled(gesture.id, enabled)
                            },
                            onAddAction = {
                                actionPickerTarget = ActionPickerTarget.Trained(gesture)
                            },
                            onTestAction = onTestAction,
                            onRemoveAction = { idx ->
                                onRemoveActionFromTrainedGesture(gesture.id, idx)
                            },
                            onRename = { renamingGesture = gesture },
                            onDelete = { deletingGesture = gesture },
                        )
                    }
                }
            }
        } else {
            // Built-in Mappings sub-tab (preserves existing 11 built-in gestures)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Built-in Gesture Mappings",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Tap a gesture row to assign scrolling, taps, apps, or media actions",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                OutlinedButton(onClick = onResetDefaults) {
                    Icon(Icons.Default.Restore, contentDescription = null)
                    Text(" Reset Defaults")
                }
            }

            RingGesture.entries.forEach { gesture ->
                val binding = appSettings.mappings[gesture] ?: ActionBinding(ActionType.NONE)
                val needsAccess = binding.type.requiresAccessibility && !accessibilityEnabled
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { actionPickerTarget = ActionPickerTarget.BuiltIn(gesture) },
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(gesture.displayName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = gesture.description,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "→ ${binding.label()}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                            )
                            if (needsAccess) {
                                Text(
                                    text = "Requires Accessibility Service",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = NovoAmber,
                                )
                            }
                        }
                        FilledTonalIconButton(onClick = { onTestAction(binding) }) {
                            Icon(Icons.Default.PlayArrow, contentDescription = "Test action")
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }

    // ---- Shared dialogs ----

    actionPickerTarget?.let { target ->
        val title = when (target) {
            is ActionPickerTarget.BuiltIn -> "Action for ${target.gesture.displayName}"
            is ActionPickerTarget.Trained -> "Add Action for ${target.gesture.name}"
        }
        val currentBinding = when (target) {
            is ActionPickerTarget.BuiltIn -> appSettings.mappings[target.gesture] ?: ActionBinding(ActionType.NONE)
            is ActionPickerTarget.Trained -> null
        }
        val includeNone = target is ActionPickerTarget.BuiltIn

        ActionPickerDialog(
            title = title,
            current = currentBinding,
            includeNone = includeNone,
            onDismiss = { actionPickerTarget = null },
            onSelect = { type ->
                actionPickerTarget = null
                when (type) {
                    ActionType.OPEN_APP -> appPickerTarget = target
                    ActionType.TAP_CUSTOM_POINT -> pointPickerTarget = target
                    else -> applyActionToTarget(
                        target = target,
                        binding = ActionBinding(type),
                        onUpdateMapping = onUpdateMapping,
                        onAddActionToTrainedGesture = onAddActionToTrainedGesture,
                    )
                }
            },
        )
    }

    appPickerTarget?.let { target ->
        AppPickerDialog(
            onDismiss = { appPickerTarget = null },
            onPick = { pkg, label ->
                appPickerTarget = null
                applyActionToTarget(
                    target = target,
                    binding = ActionBinding(
                        type = ActionType.OPEN_APP,
                        targetPackage = pkg,
                        targetAppLabel = label,
                    ),
                    onUpdateMapping = onUpdateMapping,
                    onAddActionToTrainedGesture = onAddActionToTrainedGesture,
                )
            },
        )
    }

    pointPickerTarget?.let { target ->
        val existing = (target as? ActionPickerTarget.BuiltIn)?.let { appSettings.mappings[it.gesture] }
        CustomPointPickerDialog(
            initialX = existing?.customXPercent ?: 0.5f,
            initialY = existing?.customYPercent ?: 0.5f,
            onDismiss = { pointPickerTarget = null },
            onSave = { x, y ->
                pointPickerTarget = null
                applyActionToTarget(
                    target = target,
                    binding = ActionBinding(
                        type = ActionType.TAP_CUSTOM_POINT,
                        customXPercent = x,
                        customYPercent = y,
                    ),
                    onUpdateMapping = onUpdateMapping,
                    onAddActionToTrainedGesture = onAddActionToTrainedGesture,
                )
            },
        )
    }

    renamingGesture?.let { gesture ->
        RenameGestureDialog(
            initialName = gesture.name,
            onDismiss = { renamingGesture = null },
            onConfirm = { newName ->
                onRenameTrainedGesture(gesture.id, newName)
                renamingGesture = null
            },
        )
    }

    deletingGesture?.let { gesture ->
        AlertDialog(
            onDismissRequest = { deletingGesture = null },
            title = { Text("Delete Gesture") },
            text = { Text("Delete \"${gesture.name}\" and its ${gesture.actions.size} configured action(s)?") },
            dismissButton = {
                TextButton(onClick = { deletingGesture = null }) { Text("Cancel") }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteTrainedGesture(gesture.id)
                        if (expandedGestureId == gesture.id) expandedGestureId = null
                        deletingGesture = null
                    },
                ) {
                    Text("Delete", color = NovoRed)
                }
            },
        )
    }
}

private fun applyActionToTarget(
    target: ActionPickerTarget,
    binding: ActionBinding,
    onUpdateMapping: (RingGesture, ActionBinding) -> Unit,
    onAddActionToTrainedGesture: (String, ActionBinding) -> Unit,
) {
    when (target) {
        is ActionPickerTarget.BuiltIn -> onUpdateMapping(target.gesture, binding)
        is ActionPickerTarget.Trained -> onAddActionToTrainedGesture(target.gesture.id, binding)
    }
}

@Composable
private fun RawDataModeCard(
    bleConnected: Boolean,
    rawDataActive: Boolean,
    activeSourceLabel: String?,
    telemetry: RingController.TelemetryState,
    thresholdG: Float,
    onStartRawDataMode: () -> Unit,
    onStopRawDataMode: () -> Unit,
    onOpenRingTab: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (rawDataActive) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        ),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Default.Sensors,
                        contentDescription = null,
                        tint = if (rawDataActive) NovoGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column {
                        Text(
                            text = "Raw Data Mode",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = when {
                                rawDataActive -> "Receiving accelerometer data · $activeSourceLabel · %.1f Hz".format(telemetry.sampleRateHz)
                                bleConnected -> "Ring connected — start Raw Data Mode to stream accelerometer data"
                                else -> "Start Raw Data Mode to receive accelerometer data (Phone IMU if no ring paired)"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (rawDataActive) {
                    FilledTonalButton(onClick = onStopRawDataMode) {
                        Icon(Icons.Default.Stop, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Stop Raw Data Mode")
                    }
                } else {
                    Button(onClick = onStartRawDataMode) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Start Raw Data Mode")
                    }
                }
                if (!bleConnected) {
                    OutlinedButton(onClick = onOpenRingTab) {
                        Text("Pair Ring")
                    }
                }
            }

            if (rawDataActive) {
                val s = telemetry.latestSample
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("X: %+.2fg".format(s?.mappedXG ?: 0f), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
                    Text("Y: %+.2fg".format(s?.mappedYG ?: 0f), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
                    Text("Z: %+.2fg".format(s?.mappedZG ?: 0f), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
                    Text("%.1f Hz".format(telemetry.sampleRateHz), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                AccelWaveformChart(
                    samples = telemetry.waveform,
                    thresholdG = thresholdG,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecordGestureCard(
    rawDataActive: Boolean,
    trainingState: GestureTrainingState,
    gestureNameInput: String,
    onGestureNameChange: (String) -> Unit,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onDiscardRecording: () -> Unit,
    onSaveGesture: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "Record a Gesture",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Perform your gesture (e.g., point up, tilt left, twist clockwise) and aim for 20–30+ samples.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            when {
                trainingState.isRecording -> {
                    val sampleCount = trainingState.recordingSamples.size
                    val countColor = when {
                        sampleCount >= TrainedGestureRecognizer.RECOMMENDED_TARGET_SAMPLES -> NovoGreen
                        sampleCount >= TrainedGestureRecognizer.RECOMMENDED_MIN_SAMPLES -> NovoTeal
                        else -> NovoAmber
                    }
                    val countHint = when {
                        sampleCount >= TrainedGestureRecognizer.RECOMMENDED_TARGET_SAMPLES -> "Great! 30+ samples captured"
                        sampleCount >= TrainedGestureRecognizer.RECOMMENDED_MIN_SAMPLES -> "Good! 20+ samples captured"
                        else -> "Aim for 20–30+ samples"
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(NovoRed),
                            )
                            Text(
                                text = "Recording · $sampleCount samples",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = countColor,
                            )
                        }
                        Text(
                            text = countHint,
                            style = MaterialTheme.typography.labelSmall,
                            color = countColor,
                        )
                    }

                    TrainedGesturePreviewChart(
                        samples = trainingState.recordingSamples,
                        height = 80.dp,
                    )

                    Button(
                        onClick = onStopRecording,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NovoRed,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Stop Recording")
                    }
                }

                trainingState.hasPendingRecording -> {
                    val count = trainingState.pendingRecordedSamples.size
                    val durationSec = trainingState.pendingDurationMs / 1000f
                    val canSave = count >= TrainedGestureRecognizer.MIN_SAVE_SAMPLES

                    Text(
                        text = "Captured $count samples (%.2fs)".format(durationSec),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        color = if (count >= TrainedGestureRecognizer.RECOMMENDED_MIN_SAMPLES) NovoGreen else NovoAmber,
                    )

                    if (count < TrainedGestureRecognizer.RECOMMENDED_MIN_SAMPLES) {
                        Text(
                            text = if (canSave) {
                                "Fewer than 20 samples captured — 20–30+ samples is recommended for best accuracy."
                            } else {
                                "Too few samples ($count). At least ${TrainedGestureRecognizer.MIN_SAVE_SAMPLES} samples are required (20–30+ recommended)."
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = NovoAmber,
                        )
                    }

                    TrainedGesturePreviewChart(
                        samples = trainingState.pendingRecordedSamples,
                        height = 76.dp,
                    )

                    if (canSave) {
                        OutlinedTextField(
                            value = gestureNameInput,
                            onValueChange = onGestureNameChange,
                            label = { Text("Gesture Name") },
                            placeholder = { Text("e.g., Point Up, Tilt Left, Twist Clockwise") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            listOf("Point Up", "Tilt Left", "Twist Clockwise").forEach { suggestion ->
                                AssistChip(
                                    onClick = { onGestureNameChange(suggestion) },
                                    label = { Text(suggestion) },
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onSaveGesture,
                                enabled = gestureNameInput.isNotBlank(),
                            ) {
                                Icon(Icons.Default.Save, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Save Gesture")
                            }
                            OutlinedButton(onClick = onDiscardRecording) {
                                Text("Discard")
                            }
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onStartRecording, enabled = rawDataActive) {
                                Icon(Icons.Default.FiberManualRecord, contentDescription = null)
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Start Recording")
                            }
                            OutlinedButton(onClick = onDiscardRecording) {
                                Text("Discard")
                            }
                        }
                    }
                }

                else -> {
                    Button(
                        onClick = onStartRecording,
                        enabled = rawDataActive,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Default.FiberManualRecord, contentDescription = null)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Start Recording")
                    }
                    if (!rawDataActive) {
                        Text(
                            text = "Start Raw Data Mode above to enable recording.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            trainingState.statusMessage?.let { msg ->
                Text(
                    text = msg,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun LiveRecognitionCard(
    trainingState: GestureTrainingState,
    actionTriggersEnabled: Boolean,
) {
    val top = trainingState.topMatch
    val pct = ((top?.confidence ?: 0f) * 100f).roundToInt()
    val matched = (top?.confidence ?: 0f) >= TrainedGestureRecognizer.CONFIDENCE_TRIGGER_THRESHOLD

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (matched) NovoGreen.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Live Recognition",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = if (top != null) "${top.gestureName} · $pct%" else "Listening…",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (matched) NovoGreen else MaterialTheme.colorScheme.onSurface,
                )
            }

            ConfidenceBarWithThreshold(
                confidence = top?.confidence ?: 0f,
                threshold = TrainedGestureRecognizer.CONFIDENCE_TRIGGER_THRESHOLD,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = when {
                        matched && actionTriggersEnabled -> "80%+ match — actions triggered"
                        matched -> "80%+ match (Action Triggers off)"
                        else -> "Trigger threshold: 80%"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (matched) NovoGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                trainingState.lastTriggered?.let { last ->
                    val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(last.timestampMs))
                    Text(
                        text = "Last: ${last.gesture.name} (${(last.confidence * 100).roundToInt()}%) · $timeStr",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ConfidenceBarWithThreshold(
    confidence: Float,
    threshold: Float,
    modifier: Modifier = Modifier,
) {
    val clamped = confidence.coerceIn(0f, 1f)
    val fillColor = when {
        clamped >= threshold -> NovoGreen
        clamped >= 0.55f -> NovoAmber
        else -> MaterialTheme.colorScheme.primary
    }
    val trackColor = MaterialTheme.colorScheme.outlineVariant
    val markerColor = MaterialTheme.colorScheme.onSurface

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(5.dp)),
    ) {
        val w = size.width
        val h = size.height
        drawRect(color = trackColor, size = size)
        if (clamped > 0f) {
            drawRect(color = fillColor, size = size.copy(width = w * clamped))
        }
        val markerX = w * threshold.coerceIn(0f, 1f)
        drawLine(
            color = markerColor,
            start = Offset(markerX, 0f),
            end = Offset(markerX, h),
            strokeWidth = 3f,
        )
    }
}

@Composable
private fun SavedGestureCard(
    gesture: TrainedGesture,
    expanded: Boolean,
    liveConfidence: Float?,
    accessibilityEnabled: Boolean,
    onToggleExpand: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onAddAction: () -> Unit,
    onTestAction: (ActionBinding) -> Unit,
    onRemoveAction: (Int) -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val actionSummary = when (gesture.actions.size) {
        0 -> "No actions"
        1 -> gesture.actions.first().label()
        else -> "${gesture.actions.size} actions"
    }
    val durationSec = gesture.durationMs / 1000f
    val patternType = remember(gesture.id, gesture.samples.size) {
        if (TrainedGestureRecognizer.isDynamicGesture(gesture.samples)) "Motion" else "Pose"
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggleExpand),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = gesture.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (!gesture.enabled) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                            ) {
                                Text(
                                    text = "Disabled",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = "${gesture.samples.size} samples · %.1fs · $patternType".format(durationSec),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "→ $actionSummary",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (gesture.actions.isNotEmpty()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (gesture.actions.isNotEmpty()) FontWeight.Medium else FontWeight.Normal,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (liveConfidence != null) {
                        val pct = (liveConfidence * 100f).roundToInt()
                        val hit = liveConfidence >= TrainedGestureRecognizer.CONFIDENCE_TRIGGER_THRESHOLD
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (hit) NovoGreen.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Text(
                                text = "$pct%",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (hit) NovoGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                    Icon(
                        imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = if (expanded) "Collapse details" else "Expand details",
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HorizontalDivider()

                    TrainedGesturePreviewChart(
                        samples = gesture.samples,
                        height = 76.dp,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Gesture Detection", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                            Text(
                                text = "Recorded at %.0f Hz · triggers at 80%+ confidence".format(gesture.sampleRateHz),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = gesture.enabled, onCheckedChange = onToggleEnabled)
                    }

                    HorizontalDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Actions (${gesture.actions.size})",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        FilledTonalButton(onClick = onAddAction) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Add Action")
                        }
                    }

                    if (gesture.actions.isEmpty()) {
                        Text(
                            text = "No actions added yet. Select \"Add Action\" to trigger phone actions when this gesture is detected with 80%+ confidence.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        gesture.actions.forEachIndexed { index, binding ->
                            val needsAccess = binding.type.requiresAccessibility && !accessibilityEnabled
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                        RoundedCornerShape(10.dp),
                                    )
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = binding.label(),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = binding.type.description,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (needsAccess) {
                                        Text(
                                            text = "Requires Accessibility Service",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = NovoAmber,
                                        )
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(onClick = { onTestAction(binding) }) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = "Test action")
                                    }
                                    IconButton(onClick = { onRemoveAction(index) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Remove action", tint = NovoRed)
                                    }
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(onClick = onRename) {
                            Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Rename")
                        }
                        OutlinedButton(onClick = onDelete) {
                            Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp), tint = NovoRed)
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Delete", color = NovoRed)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RenameGestureDialog(
    initialName: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Rename Gesture") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Gesture Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name) },
                enabled = name.isNotBlank(),
            ) {
                Text("Save")
            }
        },
    )
}

@Composable
private fun ActionPickerDialog(
    title: String,
    current: ActionBinding?,
    includeNone: Boolean,
    onDismiss: () -> Unit,
    onSelect: (ActionType) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
                ActionCategory.entries.forEach { category ->
                    val actions = ActionType.entries.filter {
                        it.category == category && (includeNone || it != ActionType.NONE)
                    }
                    if (actions.isNotEmpty()) {
                        item(key = "cat_${category.name}") {
                            Text(
                                text = category.displayName,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.secondary,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                            )
                        }
                        items(actions, key = { it.name }) { action ->
                            val selected = current?.type == action
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelect(action) }
                                    .padding(vertical = 8.dp),
                            ) {
                                Text(
                                    text = if (selected) "✓ ${action.displayName}" else action.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = action.description,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

@Composable
private fun AppPickerDialog(
    onDismiss: () -> Unit,
    onPick: (packageName: String, label: String) -> Unit,
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    val installedApps = remember(context) {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(intent, 0)
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                val label = info.loadLabel(pm).toString()
                pkg to label
            }
            .distinctBy { it.first }
            .sortedBy { it.second.lowercase() }
    }
    val filtered = remember(query, installedApps) {
        if (query.isBlank()) installedApps
        else installedApps.filter {
            it.second.contains(query, ignoreCase = true) || it.first.contains(query, ignoreCase = true)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose App to Open") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search apps") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                    items(filtered, key = { it.first }) { (pkg, label) ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPick(pkg, label) }
                                .padding(vertical = 8.dp),
                        ) {
                            Text(label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(pkg, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun CustomPointPickerDialog(
    initialX: Float,
    initialY: Float,
    onDismiss: () -> Unit,
    onSave: (Float, Float) -> Unit,
) {
    var xPct by remember { mutableFloatStateOf(initialX) }
    var yPct by remember { mutableFloatStateOf(initialY) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Pick Custom Tap Point") },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Tap inside the phone preview to choose the normalized screen location (${(xPct * 100).toInt()}%, ${(yPct * 100).toInt()}%)",
                    style = MaterialTheme.typography.bodySmall,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.55f)
                        .aspectRatio(9f / 18f)
                        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(16.dp))
                        .border(2.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                xPct = (offset.x / size.width.toFloat()).coerceIn(0.02f, 0.98f)
                                yPct = (offset.y / size.height.toFloat()).coerceIn(0.02f, 0.98f)
                            }
                        },
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val px = size.width * xPct
                        val py = size.height * yPct
                        drawLine(
                            color = NovoBlueLight.copy(alpha = 0.5f),
                            start = Offset(px, 0f),
                            end = Offset(px, size.height),
                            strokeWidth = 2f,
                        )
                        drawLine(
                            color = NovoBlueLight.copy(alpha = 0.5f),
                            start = Offset(0f, py),
                            end = Offset(size.width, py),
                            strokeWidth = 2f,
                        )
                        drawCircle(
                            color = NovoBlueLight,
                            radius = 10.dp.toPx(),
                            center = Offset(px, py),
                        )
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        confirmButton = {
            TextButton(onClick = { onSave(xPct, yPct) }) { Text("Save Point") }
        },
    )
}
