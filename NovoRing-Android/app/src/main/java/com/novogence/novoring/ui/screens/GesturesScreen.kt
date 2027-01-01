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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.novogence.novoring.gesture.RecordingPhase
import com.novogence.novoring.gesture.RecordingState
import com.novogence.novoring.gesture.TrainedGesture
import com.novogence.novoring.gesture.TrainedGestureRecognizer
import com.novogence.novoring.service.RingController
import com.novogence.novoring.ui.components.TrainedGesturePreviewChart
import com.novogence.novoring.ui.theme.NovoAmber
import com.novogence.novoring.ui.theme.NovoBlueLight
import com.novogence.novoring.ui.theme.NovoGreen
import com.novogence.novoring.ui.theme.NovoRed
import com.novogence.novoring.ui.theme.NovoTeal
import kotlin.math.roundToInt

private sealed class ActionPickTarget {
    data object ReviewDraft : ActionPickTarget()
    data class ExistingGesture(val gesture: TrainedGesture) : ActionPickTarget()
}

@Composable
fun GesturesScreen(
    bleState: RingBleClient.BleUiState,
    uiState: RingController.UiState,
    accessibilityEnabled: Boolean,
    onOpenRingTab: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onStartRecording: () -> Unit,
    onCancelRecording: () -> Unit,
    onSaveGesture: (name: String, action: ActionBinding) -> Boolean,
    onUpdateGestureAction: (gestureId: String, action: ActionBinding) -> Unit,
    onSetGestureEnabled: (gestureId: String, enabled: Boolean) -> Unit,
    onDeleteGesture: (gestureId: String) -> Unit,
    onToggleTriggers: (Boolean) -> Unit,
    onSetRecordingReps: (Int) -> Unit,
    onSetMatchThreshold: (Float) -> Unit,
    onTestAction: (ActionBinding) -> Unit,
) {
    val scroll = rememberScrollState()
    var gestureName by rememberSaveable { mutableStateOf("") }
    var draftAction by remember { mutableStateOf(ActionBinding(ActionType.NONE)) }
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingGesture by remember { mutableStateOf<TrainedGesture?>(null) }

    var actionPickerFor by remember { mutableStateOf<ActionPickTarget?>(null) }
    var appPickerFor by remember { mutableStateOf<ActionPickTarget?>(null) }
    var pointPickerFor by remember { mutableStateOf<ActionPickTarget?>(null) }

    LaunchedEffect(uiState.recording.phase) {
        if (uiState.recording.phase == RecordingPhase.REVIEW && gestureName.isBlank()) {
            gestureName = "Gesture ${uiState.gestures.size + 1}"
        }
    }

    val bleConnected = bleState.connectionState == RingConnectionState.CONNECTED
    val sensorActive = bleConnected || uiState.phoneSensorRunning
    val hzLabel = if (uiState.sampleRateHz in 0.05f..9.95f) {
        "${"%.1f".format(uiState.sampleRateHz)} Hz"
    } else {
        "${"%.0f".format(uiState.sampleRateHz)} Hz"
    }
    val statusText = when {
        bleConnected -> "${bleState.connectedName ?: "Ring"} · $hzLabel"
        uiState.phoneSensorRunning -> "Phone Sensor · $hzLabel"
        else -> "Not Connected"
    }
    val anyNeedsAccessibility = !accessibilityEnabled &&
        uiState.gestures.any { it.enabled && it.action.type.requiresAccessibility }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Header + compact connection pill + triggers toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "NovoRing",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (sensorActive) NovoGreen.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.clickable(onClick = onOpenRingTab),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (sensorActive) NovoGreen else NovoAmber),
                        )
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (sensorActive) NovoGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Triggers",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Switch(
                    checked = uiState.triggersEnabled,
                    onCheckedChange = onToggleTriggers,
                )
            }
        }

        if (anyNeedsAccessibility) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Enable Accessibility Service for scroll/tap/navigation actions.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(onClick = onOpenAccessibilitySettings) {
                        Text("Enable")
                    }
                }
            }
        }

        // Main Gesture Recording Card with Live Signal & configurable sample count
        FiveRepRecorderCard(
            sensorActive = sensorActive,
            uiState = uiState,
            gestureName = gestureName,
            draftAction = draftAction,
            onGestureNameChange = { gestureName = it },
            onPickDraftAction = { actionPickerFor = ActionPickTarget.ReviewDraft },
            onSetRecordingReps = onSetRecordingReps,
            onStartRecording = {
                gestureName = ""
                draftAction = ActionBinding(ActionType.NONE)
                onStartRecording()
            },
            onCancelRecording = {
                gestureName = ""
                draftAction = ActionBinding(ActionType.NONE)
                onCancelRecording()
            },
            onSaveGesture = {
                if (onSaveGesture(gestureName, draftAction)) {
                    gestureName = ""
                    draftAction = ActionBinding(ActionType.NONE)
                }
            },
            onOpenRingTab = onOpenRingTab,
        )

        // Configurable match probability & live recognition bar when idle
        if (uiState.recording.phase == RecordingPhase.IDLE) {
            MatchThresholdCard(
                matchThreshold = uiState.matchThreshold,
                onSetMatchThreshold = onSetMatchThreshold,
            )
            if (sensorActive && uiState.gestures.isNotEmpty()) {
                LiveMatchBar(uiState = uiState)
            }
        }

        // Saved Gestures
        Text(
            text = "Saved Gestures (${uiState.gestures.size})",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )

        if (uiState.gestures.isEmpty()) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Text(
                    text = "No gestures yet. Tap \"Record Gesture (${uiState.recordingReps}×)\" above to train your first gesture.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        } else {
            uiState.gestures.forEach { gesture ->
                val isExpanded = expandedId == gesture.id
                val confidence = if (sensorActive && gesture.enabled) uiState.liveScores[gesture.id] else null

                SavedGestureItemCard(
                    gesture = gesture,
                    expanded = isExpanded,
                    liveConfidence = confidence,
                    matchThreshold = uiState.matchThreshold,
                    accessibilityEnabled = accessibilityEnabled,
                    onToggleExpand = { expandedId = if (isExpanded) null else gesture.id },
                    onToggleEnabled = { onSetGestureEnabled(gesture.id, it) },
                    onChangeAction = { actionPickerFor = ActionPickTarget.ExistingGesture(gesture) },
                    onTestAction = { onTestAction(gesture.action) },
                    onDelete = { deletingGesture = gesture },
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
    }

    // ---- Dialogs ----

    actionPickerFor?.let { target ->
        val current = when (target) {
            is ActionPickTarget.ReviewDraft -> draftAction
            is ActionPickTarget.ExistingGesture -> target.gesture.action
        }
        val title = when (target) {
            is ActionPickTarget.ReviewDraft -> "Assign Action"
            is ActionPickTarget.ExistingGesture -> "Action for ${target.gesture.name}"
        }
        ActionPickerDialog(
            title = title,
            current = current,
            onDismiss = { actionPickerFor = null },
            onSelect = { type ->
                actionPickerFor = null
                when (type) {
                    ActionType.OPEN_APP -> appPickerFor = target
                    ActionType.TAP_CUSTOM_POINT -> pointPickerFor = target
                    else -> applyPickedAction(
                        target = target,
                        binding = ActionBinding(type),
                        onDraft = { draftAction = it },
                        onExisting = onUpdateGestureAction,
                    )
                }
            },
        )
    }

    appPickerFor?.let { target ->
        AppPickerDialog(
            onDismiss = { appPickerFor = null },
            onPick = { pkg, label ->
                appPickerFor = null
                applyPickedAction(
                    target = target,
                    binding = ActionBinding(
                        type = ActionType.OPEN_APP,
                        targetPackage = pkg,
                        targetAppLabel = label,
                    ),
                    onDraft = { draftAction = it },
                    onExisting = onUpdateGestureAction,
                )
            },
        )
    }

    pointPickerFor?.let { target ->
        val existing = when (target) {
            is ActionPickTarget.ReviewDraft -> draftAction
            is ActionPickTarget.ExistingGesture -> target.gesture.action
        }
        CustomPointPickerDialog(
            initialX = existing.customXPercent,
            initialY = existing.customYPercent,
            onDismiss = { pointPickerFor = null },
            onSave = { x, y ->
                pointPickerFor = null
                applyPickedAction(
                    target = target,
                    binding = ActionBinding(
                        type = ActionType.TAP_CUSTOM_POINT,
                        customXPercent = x,
                        customYPercent = y,
                    ),
                    onDraft = { draftAction = it },
                    onExisting = onUpdateGestureAction,
                )
            },
        )
    }

    deletingGesture?.let { gesture ->
        AlertDialog(
            onDismissRequest = { deletingGesture = null },
            title = { Text("Delete Gesture") },
            text = { Text("Delete \"${gesture.name}\"?") },
            dismissButton = {
                TextButton(onClick = { deletingGesture = null }) { Text("Cancel") }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteGesture(gesture.id)
                        if (expandedId == gesture.id) expandedId = null
                        deletingGesture = null
                    },
                ) {
                    Text("Delete", color = NovoRed)
                }
            },
        )
    }
}

private fun applyPickedAction(
    target: ActionPickTarget,
    binding: ActionBinding,
    onDraft: (ActionBinding) -> Unit,
    onExisting: (String, ActionBinding) -> Unit,
) {
    when (target) {
        is ActionPickTarget.ReviewDraft -> onDraft(binding)
        is ActionPickTarget.ExistingGesture -> onExisting(target.gesture.id, binding)
    }
}

@Composable
private fun FiveRepRecorderCard(
    sensorActive: Boolean,
    uiState: RingController.UiState,
    gestureName: String,
    draftAction: ActionBinding,
    onGestureNameChange: (String) -> Unit,
    onPickDraftAction: () -> Unit,
    onSetRecordingReps: (Int) -> Unit,
    onStartRecording: () -> Unit,
    onCancelRecording: () -> Unit,
    onSaveGesture: () -> Unit,
    onOpenRingTab: () -> Unit,
) {
    val rec = uiState.recording
    val targetReps = uiState.recordingReps

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Record Gesture",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (rec.isActive || rec.phase == RecordingPhase.REVIEW) {
                    TextButton(onClick = onCancelRecording) {
                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Cancel")
                    }
                }
            }

            // Live 3-axis signal during recording or whenever streaming
            if (sensorActive && rec.phase != RecordingPhase.REVIEW) {
                val p = uiState.latestPoint
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("X: ${"%+.2f".format(p?.x ?: 0f)}g", style = MaterialTheme.typography.labelMedium)
                    Text("Y: ${"%+.2f".format(p?.y ?: 0f)}g", style = MaterialTheme.typography.labelMedium)
                    Text("Z: ${"%+.2f".format(p?.z ?: 0f)}g", style = MaterialTheme.typography.labelMedium)
                    Text(
                        text = if (uiState.sampleRateHz in 0.05f..9.95f) {
                            "${"%.1f".format(uiState.sampleRateHz)} Hz"
                        } else {
                            "${"%.0f".format(uiState.sampleRateHz)} Hz"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TrainedGesturePreviewChart(
                    samples = uiState.liveSignal,
                    height = 115.dp,
                    emptyMessage = "Waiting for live accelerometer signal…",
                )
            }

            when (rec.phase) {
                RecordingPhase.IDLE -> {
                    Text(
                        text = if (targetReps == 1) {
                            "Record 1 gesture sample, then assign an action."
                        } else {
                            "Repeat your gesture $targetReps times with a short pause between each repetition, then assign an action."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Samples to Record",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "${RecordingState.MIN_REPETITIONS}–${RecordingState.MAX_REPETITIONS} repetitions per gesture",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilledTonalIconButton(
                                onClick = { onSetRecordingReps(targetReps - 1) },
                                enabled = targetReps > RecordingState.MIN_REPETITIONS,
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(Icons.Default.Remove, contentDescription = "Fewer samples", modifier = Modifier.size(18.dp))
                            }
                            Text(
                                text = "$targetReps",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                            FilledTonalIconButton(
                                onClick = { onSetRecordingReps(targetReps + 1) },
                                enabled = targetReps < RecordingState.MAX_REPETITIONS,
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(Icons.Default.Add, contentDescription = "More samples", modifier = Modifier.size(18.dp))
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onStartRecording,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.FiberManualRecord, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Record Gesture (${targetReps}×)")
                        }
                        if (!sensorActive) {
                            OutlinedButton(onClick = onOpenRingTab) {
                                Text("Connect Ring")
                            }
                        }
                    }
                }

                RecordingPhase.GET_READY,
                RecordingPhase.RECORDING_REP,
                RecordingPhase.PAUSING -> {
                    val phaseColor = when (rec.phase) {
                        RecordingPhase.GET_READY -> NovoAmber
                        RecordingPhase.RECORDING_REP -> NovoRed
                        RecordingPhase.PAUSING -> NovoTeal
                        else -> MaterialTheme.colorScheme.primary
                    }
                    val phaseHeadline = when (rec.phase) {
                        RecordingPhase.GET_READY -> "Get Ready… (${"%.1f".format(rec.countdownSec)}s)"
                        RecordingPhase.RECORDING_REP -> "Rep ${rec.currentRep} of ${rec.totalReps}: Perform gesture! (${"%.1f".format(rec.countdownSec)}s)"
                        RecordingPhase.PAUSING -> "Pause — rest hand (${"%.1f".format(rec.countdownSec)}s)"
                        else -> ""
                    }

                    // Repetition progress dots
                    RepetitionStepRow(rec = rec)

                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = phaseColor.copy(alpha = 0.16f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = phaseHeadline,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = phaseColor,
                                )
                                if (rec.phase == RecordingPhase.RECORDING_REP) {
                                    Text(
                                        text = "${rec.currentRepSamples.size} pts",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = phaseColor,
                                    )
                                }
                            }
                            LinearProgressIndicator(
                                progress = { rec.phaseProgress },
                                color = phaseColor,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                RecordingPhase.REVIEW -> {
                    val consistencyPct = (rec.consistencyScore * 100f).roundToInt()
                    val consensus = remember(rec.completedReps) {
                        TrainedGestureRecognizer.consensusPreview(rec.completedReps)
                    }
                    val summaryLabel = if (rec.totalReps == 1) {
                        "1 sample recorded"
                    } else {
                        "${rec.totalReps} repetitions recorded · $consistencyPct% consistency"
                    }

                    RepetitionStepRow(rec = rec)

                    Text(
                        text = summaryLabel,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (rec.totalReps == 1 || consistencyPct >= 75) NovoGreen else NovoAmber,
                    )

                    TrainedGesturePreviewChart(
                        samples = consensus,
                        height = 84.dp,
                    )

                    OutlinedTextField(
                        value = gestureName,
                        onValueChange = onGestureNameChange,
                        label = { Text("Gesture Name") },
                        placeholder = { Text("e.g., Tilt Left, Twist, Point Up") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Assigned Action", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                text = draftAction.label(),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        FilledTonalButton(onClick = onPickDraftAction) {
                            Icon(Icons.Default.TouchApp, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Choose Action")
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onSaveGesture,
                            enabled = gestureName.isNotBlank(),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.Save, contentDescription = null)
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Save Gesture")
                        }
                        OutlinedButton(onClick = onCancelRecording) {
                            Text("Discard")
                        }
                    }
                }
            }

            rec.statusMessage?.let { msg ->
                if (rec.phase == RecordingPhase.IDLE) {
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun MatchThresholdCard(
    matchThreshold: Float,
    onSetMatchThreshold: (Float) -> Unit,
) {
    val pct = (matchThreshold * 100f).roundToInt()
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Match Probability",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "$pct%+",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Slider(
                value = matchThreshold,
                onValueChange = { raw ->
                    // Snap cleanly to 5% increments (50%..95%)
                    val snapped = ((raw * 20f).roundToInt() / 20f)
                        .coerceIn(
                            TrainedGestureRecognizer.MIN_TRIGGER_THRESHOLD,
                            TrainedGestureRecognizer.MAX_TRIGGER_THRESHOLD,
                        )
                    onSetMatchThreshold(snapped)
                },
                valueRange = TrainedGestureRecognizer.MIN_TRIGGER_THRESHOLD..TrainedGestureRecognizer.MAX_TRIGGER_THRESHOLD,
                steps = 8,
            )
            Text(
                text = "Actions trigger when a live gesture reaches $pct% confidence or higher.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RepetitionStepRow(rec: RecordingState) {
    val completedCount = rec.completedReps.size
    val dotSize = when {
        rec.totalReps <= 6 -> 32.dp
        rec.totalReps <= 8 -> 27.dp
        else -> 24.dp
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (rep in 1..rec.totalReps) {
            val done = rep <= completedCount
            val active = rec.phase == RecordingPhase.RECORDING_REP && rep == rec.currentRep
            val bg = when {
                done -> NovoGreen
                active -> NovoRed
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
            val fg = if (done || active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
            Box(
                modifier = Modifier
                    .size(dotSize)
                    .clip(CircleShape)
                    .background(bg),
                contentAlignment = Alignment.Center,
            ) {
                if (done) {
                    Icon(Icons.Default.Check, contentDescription = "Rep $rep done", tint = fg, modifier = Modifier.size(16.dp))
                } else {
                    Text(text = "$rep", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = fg)
                }
            }
        }
    }
}

@Composable
private fun LiveMatchBar(uiState: RingController.UiState) {
    val top = uiState.topMatch
    val confidence = top?.confidence ?: 0f
    val pct = (confidence * 100f).roundToInt()
    val threshold = uiState.matchThreshold
    val hit = confidence >= threshold

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (hit) NovoGreen.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Live Match", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    text = if (top != null) "${top.gestureName} · $pct%" else "Listening…",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (hit) NovoGreen else MaterialTheme.colorScheme.onSurface,
                )
            }
            ConfidenceBarWithMarker(confidence = confidence, threshold = threshold)
            uiState.lastActionStatus?.let { status ->
                Text(
                    text = status,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ConfidenceBarWithMarker(confidence: Float, threshold: Float) {
    val clamped = confidence.coerceIn(0f, 1f)
    val clampedThreshold = threshold.coerceIn(0.1f, 0.99f)
    val fill = when {
        clamped >= clampedThreshold -> NovoGreen
        clamped >= (clampedThreshold - 0.20f).coerceAtLeast(0.35f) -> NovoAmber
        else -> MaterialTheme.colorScheme.primary
    }
    val track = MaterialTheme.colorScheme.outlineVariant
    val marker = MaterialTheme.colorScheme.onSurface

    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(RoundedCornerShape(4.dp)),
    ) {
        drawRect(color = track, size = size)
        if (clamped > 0f) {
            drawRect(color = fill, size = size.copy(width = size.width * clamped))
        }
        val markerX = size.width * clampedThreshold
        drawLine(color = marker, start = Offset(markerX, 0f), end = Offset(markerX, size.height), strokeWidth = 3f)
    }
}

@Composable
private fun SavedGestureItemCard(
    gesture: TrainedGesture,
    expanded: Boolean,
    liveConfidence: Float?,
    matchThreshold: Float,
    accessibilityEnabled: Boolean,
    onToggleExpand: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onChangeAction: () -> Unit,
    onTestAction: () -> Unit,
    onDelete: () -> Unit,
) {
    val consensus = remember(gesture.id, gesture.repetitions.size) {
        TrainedGestureRecognizer.consensusPreview(gesture.repetitions)
    }
    val needsAccess = gesture.action.type.requiresAccessibility && !accessibilityEnabled
    val thresholdPct = (matchThreshold * 100f).roundToInt()

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggleExpand),
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = gesture.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "→ ${gesture.action.label()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (gesture.action.type != ActionType.NONE) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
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

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (liveConfidence != null) {
                        val pct = (liveConfidence * 100f).roundToInt()
                        val hit = liveConfidence >= matchThreshold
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
                        contentDescription = null,
                    )
                }
            }

            AnimatedVisibility(visible = expanded) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HorizontalDivider()
                    TrainedGesturePreviewChart(samples = consensus, height = 74.dp)

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val repText = if (gesture.repetitions.size == 1) "1 sample" else "${gesture.repetitions.size} repetitions"
                        Text(
                            text = "$repText · triggers at $thresholdPct%+",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Switch(checked = gesture.enabled, onCheckedChange = onToggleEnabled)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilledTonalButton(onClick = onChangeAction) {
                            Text("Action")
                        }
                        if (gesture.action.type != ActionType.NONE) {
                            OutlinedButton(onClick = onTestAction) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Test")
                            }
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
private fun ActionPickerDialog(
    title: String,
    current: ActionBinding,
    onDismiss: () -> Unit,
    onSelect: (ActionType) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                ActionCategory.entries.forEach { category ->
                    val actions = ActionType.entries.filter { it.category == category }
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
                            val selected = current.type == action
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
                pkg to info.loadLabel(pm).toString()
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
                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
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
        title = { Text("Pick Tap Point") },
        text = {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Tap preview to set point (${(xPct * 100).toInt()}%, ${(yPct * 100).toInt()}%)",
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
                        drawLine(NovoBlueLight.copy(alpha = 0.5f), Offset(px, 0f), Offset(px, size.height), strokeWidth = 2f)
                        drawLine(NovoBlueLight.copy(alpha = 0.5f), Offset(0f, py), Offset(size.width, py), strokeWidth = 2f)
                        drawCircle(NovoBlueLight, radius = 10.dp.toPx(), center = Offset(px, py))
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        confirmButton = {
            TextButton(onClick = { onSave(xPct, yPct) }) { Text("Save") }
        },
    )
}
