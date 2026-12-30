package com.novogence.novobot.ui.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.novogence.novobot.automation.AutomationNotificationHelper
import com.novogence.novobot.automation.AutomationScheduler
import com.novogence.novobot.data.models.SavedAutomation
import com.novogence.novobot.ui.chat.ScheduleAutomationDialog
import com.novogence.novobot.ui.components.BottomAlertDialog
import com.novogence.novobot.viewmodel.AppUiState
import com.novogence.novobot.viewmodel.AppViewModel
import java.text.DateFormat
import java.util.Date

@Composable
fun AutomationsSettingsTab(
    viewModel: AppViewModel,
    state: AppUiState
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var renamingItem by remember { mutableStateOf<SavedAutomation?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var schedulingItem by remember { mutableStateOf<SavedAutomation?>(null) }
    var deletingItem by remember { mutableStateOf<SavedAutomation?>(null) }

    var exactAlarmGranted by remember { mutableStateOf(AutomationScheduler.canScheduleExactAlarms(context)) }
    var notificationsGranted by remember { mutableStateOf(AutomationNotificationHelper.canPostNotifications(context)) }
    var ignoringBatteryOpt by remember {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        mutableStateOf(pm?.isIgnoringBatteryOptimizations(context.packageName) == true)
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationsGranted = granted || AutomationNotificationHelper.canPostNotifications(context)
        if (notificationsGranted) {
            viewModel.showToast("Notification permission granted")
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                exactAlarmGranted = AutomationScheduler.canScheduleExactAlarms(context)
                notificationsGranted = AutomationNotificationHelper.canPostNotifications(context)
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                ignoringBatteryOpt = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Bolt,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Text(
                text = "Saved Automations",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "${state.savedAutomations.size}",
                style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Text(
            text = "Run saved phone-use sequences directly, schedule daily or one-time runs, rename, or delete them.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (!exactAlarmGranted || !notificationsGranted || !ignoringBatteryOpt) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFFD97706).copy(alpha = 0.12f))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = Color(0xFFD97706),
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "Background Scheduling Permissions",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    )
                }
                Text(
                    text = "For scheduled tasks to fire on time while NovoBot is closed or the screen is off, grant exact alarms, notifications, and unrestricted battery.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!exactAlarmGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    OutlinedButton(
                        onClick = {
                            val intent = Intent(
                                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                Uri.parse("package:${context.packageName}")
                            ).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            runCatching { context.startActivity(intent) }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Allow Alarms & Reminders")
                    }
                }
                if (!notificationsGranted) {
                    OutlinedButton(
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            } else {
                                val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                runCatching { context.startActivity(intent) }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Allow Notifications")
                    }
                }
                if (!ignoringBatteryOpt) {
                    OutlinedButton(
                        onClick = {
                            val intent = Intent(
                                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:${context.packageName}")
                            ).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            runCatching { context.startActivity(intent) }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Allow Unrestricted Battery")
                    }
                }
            }
        }

        if (state.savedAutomations.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "No saved automations yet",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                )
                Text(
                    text = "After any chat response or phone-use task, tap \"Save Auto\" on the assistant response to save it here.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            val timeFormatter = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
            for (auto in state.savedAutomations) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = auto.name,
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val schedLabel = auto.scheduleLabel
                            Text(
                                text = buildString {
                                    if (auto.steps.isNotEmpty()) {
                                        append("${auto.steps.size} step${if (auto.steps.size == 1) "" else "s"}")
                                        val breakdown = buildList {
                                            if (auto.mcpStepCount > 0) add("${auto.mcpStepCount} MCP")
                                            if (auto.a2aStepCount > 0) add("${auto.a2aStepCount} A2A")
                                        }
                                        if (breakdown.isNotEmpty()) {
                                            append(" (${breakdown.joinToString(", ")})")
                                        }
                                    } else {
                                        append("Prompt automation")
                                    }
                                    if (auto.mcpStepCount == 0 && auto.activeMCPServerIDs.isNotEmpty()) {
                                        append(" · ${auto.activeMCPServerIDs.size} MCP")
                                    }
                                    if (auto.a2aStepCount == 0 && auto.activeA2AAgentIDs.isNotEmpty()) {
                                        append(" · ${auto.activeA2AAgentIDs.size} A2A")
                                    }
                                    if (schedLabel != null) append(" · $schedLabel")
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (schedLabel != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val lastStatus = auto.lastRunStatus
                            if (!lastStatus.isNullOrBlank()) {
                                val whenText = auto.lastRunEpochMs?.let { " (${timeFormatter.format(Date(it))})" }.orEmpty()
                                Text(
                                    text = "Last run: $lastStatus$whenText",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                renameDraft = auto.name
                                renamingItem = auto
                            },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = "Rename automation",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = { deletingItem = auto },
                            modifier = Modifier.size(34.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "Delete automation",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = { viewModel.runSavedAutomation(auto) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Run")
                        }
                        OutlinedButton(
                            onClick = { schedulingItem = auto },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (auto.scheduleEnabled) "Edit Schedule" else "Schedule")
                        }
                    }

                    val lastConvId = auto.lastRunConversationId
                    if (!lastConvId.isNullOrBlank()) {
                        TextButton(
                            onClick = { viewModel.openSavedConversationById(lastConvId) },
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("View Last Run Result")
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
    }

    renamingItem?.let { target ->
        BottomAlertDialog(
            onDismissRequest = { renamingItem = null },
            title = { Text("Rename Automation") },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    label = { Text("Automation Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            dismissButton = {
                TextButton(onClick = { renamingItem = null }) { Text("Cancel") }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.renameAutomation(target.id, renameDraft)
                        renamingItem = null
                    },
                    enabled = renameDraft.trim().isNotEmpty()
                ) {
                    Text("Save")
                }
            }
        )
    }

    schedulingItem?.let { target ->
        ScheduleAutomationDialog(
            automation = target,
            onSave = { enabled, hour, minute, repeatDaily ->
                viewModel.scheduleAutomation(target.id, enabled, hour, minute, repeatDaily)
                schedulingItem = null
            },
            onDismiss = { schedulingItem = null }
        )
    }

    deletingItem?.let { target ->
        BottomAlertDialog(
            onDismissRequest = { deletingItem = null },
            title = { Text("Delete Automation?") },
            text = {
                Text(
                    text = "Delete \"${target.name}\" and cancel any active schedule?",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            dismissButton = {
                TextButton(onClick = { deletingItem = null }) { Text("Cancel") }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteAutomation(target.id)
                        deletingItem = null
                    }
                ) {
                    Text("Delete")
                }
            }
        )
    }
}
