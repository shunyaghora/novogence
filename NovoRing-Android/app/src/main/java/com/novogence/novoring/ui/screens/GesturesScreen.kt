package com.novogence.novoring.ui.screens

import android.content.Intent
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.novogence.novoring.actions.ActionBinding
import com.novogence.novoring.actions.ActionCategory
import com.novogence.novoring.actions.ActionType
import com.novogence.novoring.gesture.RingGesture
import com.novogence.novoring.ui.theme.NovoAmber
import com.novogence.novoring.ui.theme.NovoBlueLight

@Composable
fun GesturesScreen(
    mappings: Map<RingGesture, ActionBinding>,
    accessibilityEnabled: Boolean,
    onUpdateMapping: (RingGesture, ActionBinding) -> Unit,
    onResetDefaults: () -> Unit,
    onTestAction: (ActionBinding) -> Unit,
) {
    val scroll = rememberScrollState()
    var editingGesture by remember { mutableStateOf<RingGesture?>(null) }
    var appPickerFor by remember { mutableStateOf<RingGesture?>(null) }
    var pointPickerFor by remember { mutableStateOf<RingGesture?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column {
                Text("Gesture Mappings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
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
            val binding = mappings[gesture] ?: ActionBinding(ActionType.NONE)
            val needsAccess = binding.type.requiresAccessibility && !accessibilityEnabled
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { editingGesture = gesture },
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

        Spacer(modifier = Modifier.height(8.dp))
    }

    editingGesture?.let { gesture ->
        ActionPickerDialog(
            gesture = gesture,
            current = mappings[gesture] ?: ActionBinding(ActionType.NONE),
            onDismiss = { editingGesture = null },
            onSelect = { type ->
                editingGesture = null
                when (type) {
                    ActionType.OPEN_APP -> appPickerFor = gesture
                    ActionType.TAP_CUSTOM_POINT -> pointPickerFor = gesture
                    else -> onUpdateMapping(gesture, ActionBinding(type))
                }
            },
        )
    }

    appPickerFor?.let { gesture ->
        AppPickerDialog(
            onDismiss = { appPickerFor = null },
            onPick = { pkg, label ->
                appPickerFor = null
                onUpdateMapping(
                    gesture,
                    ActionBinding(
                        type = ActionType.OPEN_APP,
                        targetPackage = pkg,
                        targetAppLabel = label,
                    ),
                )
            },
        )
    }

    pointPickerFor?.let { gesture ->
        val existing = mappings[gesture]
        CustomPointPickerDialog(
            initialX = existing?.customXPercent ?: 0.5f,
            initialY = existing?.customYPercent ?: 0.5f,
            onDismiss = { pointPickerFor = null },
            onSave = { x, y ->
                pointPickerFor = null
                onUpdateMapping(
                    gesture,
                    ActionBinding(
                        type = ActionType.TAP_CUSTOM_POINT,
                        customXPercent = x,
                        customYPercent = y,
                    ),
                )
            },
        )
    }
}

@Composable
private fun ActionPickerDialog(
    gesture: RingGesture,
    current: ActionBinding,
    onDismiss: () -> Unit,
    onSelect: (ActionType) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Action for ${gesture.displayName}") },
        text = {
            LazyColumn(modifier = Modifier.heightIn(max = 420.dp)) {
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
