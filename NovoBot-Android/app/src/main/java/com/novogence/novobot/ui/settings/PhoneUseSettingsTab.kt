package com.novogence.novobot.ui.settings

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.RingtoneManager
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
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.Assistant
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.novogence.novobot.viewmodel.AppUiState
import com.novogence.novobot.viewmodel.AppViewModel

@Composable
fun PhoneUseSettingsTab(
    viewModel: AppViewModel,
    state: AppUiState
) {
    val context = LocalContext.current
    var micGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        micGranted = granted
        if (granted) {
            viewModel.showToast("Microphone permission granted")
        }
    }

    val overlayGranted = remember(state.showingSettings) {
        Settings.canDrawOverlays(context)
    }
    var ignoringBatteryOpt by remember(state.showingSettings) {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        mutableStateOf(pm?.isIgnoringBatteryOptimizations(context.packageName) == true)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Accessibility Service Status Card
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
                Icon(
                    imageVector = Icons.Default.AccessibilityNew,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Android Accessibility Service",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (state.accessibilityConnected) Icons.Default.CheckCircle else Icons.Default.Warning,
                    contentDescription = null,
                    tint = if (state.accessibilityConnected) Color(0xFF16A34A) else Color(0xFFD97706),
                    modifier = Modifier.size(20.dp)
                )
            }
            Text(
                text = if (state.accessibilityConnected) {
                    "Connected. NovoBot can inspect UI trees, capture Set-of-Mark screenshots, and perform automated gestures when requested."
                } else {
                    "Not enabled. Enable NovoBot in Android Accessibility Settings to allow automated phone-use tasks."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = {
                    val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { context.startActivity(intent) }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (state.accessibilityConnected) "Manage Accessibility Service" else "Enable Accessibility Service")
            }
        }

        // Default Digital Assistant Card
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
                Icon(
                    imageVector = Icons.Default.Assistant,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "System Default Digital Assistant",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }
            Text(
                text = "Set NovoBot as your Android default digital assistant app to trigger Hands-Free Voice Mode via long-press power button or corner swipe.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = {
                    val intent = Intent(Settings.ACTION_VOICE_INPUT_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { context.startActivity(intent) }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Open Default Digital Assistant Settings")
            }
        }

        // Permissions Row (Microphone & Overlay)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = {
                    if (!micGranted) {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    } else {
                        viewModel.showToast("Microphone permission is already granted")
                    }
                },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Mic, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (micGranted) "Mic Ready" else "Grant Mic")
            }

            OutlinedButton(
                onClick = {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${context.packageName}")
                    ).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { context.startActivity(intent) }
                },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Layers, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (overlayGranted) "Overlay Ready" else "Overlay Perm")
            }
        }

        // Keep Accessibility Service Alive (Battery Optimization Exclusion)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.BatterySaver,
                    contentDescription = null,
                    tint = if (ignoringBatteryOpt) Color(0xFF16A34A) else Color(0xFFD97706)
                )
                Text(
                    text = "Keep Service Alive (Battery Optimization)",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (ignoringBatteryOpt) Icons.Default.CheckCircle else Icons.Default.Warning,
                    contentDescription = null,
                    tint = if (ignoringBatteryOpt) Color(0xFF16A34A) else Color(0xFFD97706),
                    modifier = Modifier.size(18.dp)
                )
            }
            Text(
                text = if (ignoringBatteryOpt) {
                    "Unrestricted. NovoBot is excluded from Android battery optimization to reduce OEM kills during long automations."
                } else {
                    "Optimized. Excluding NovoBot from battery optimization helps keep the Accessibility Service alive during multi-step automations."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = {
                    val direct = Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:${context.packageName}")
                    ).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val fallback = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching { context.startActivity(direct) }
                        .onFailure { runCatching { context.startActivity(fallback) } }
                    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    ignoringBatteryOpt = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (ignoringBatteryOpt) "Manage Battery Settings" else "Disable Battery Optimization")
            }
        }

        HorizontalDivider()

        // Phone-Use Behavior Toggles
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Enable Phone-Use tools by default",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Expose automated screen & gesture tools to your local LLM on new sessions.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = state.config.phoneUseEnabledByDefault,
                    onCheckedChange = { checked ->
                        viewModel.setPhoneUseEnabled(checked)
                        viewModel.updateConfig { it.copy(phoneUseEnabledByDefault = checked) }
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Attach Set-of-Mark annotated screenshots",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Sends numbered UI overlays to vision-capable local models. Disable for text-only models.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = state.config.phoneUseVisionScreenshots,
                    onCheckedChange = { checked ->
                        viewModel.updateConfig { it.copy(phoneUseVisionScreenshots = checked) }
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Show Manual Focus dialog when taps stall",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Off by default. When off, NovoBot retries 3 times and then asks the model to switch approaches instead of pausing. Login prompts stay enabled.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = state.config.manualFocusDialogEnabled,
                    onCheckedChange = { checked ->
                        viewModel.updateConfig { it.copy(manualFocusDialogEnabled = checked) }
                    }
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Scroll Distance",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${(state.config.scrollDistanceFraction * 100).toInt()}% of screen",
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Text(
                    text = "Controls how far each automated scroll gesture travels (default 60%).",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Slider(
                    value = state.config.scrollDistanceFraction.coerceIn(0.2f, 0.9f),
                    onValueChange = { fraction ->
                        val rounded = Math.round(fraction * 20f) / 20f
                        viewModel.updateConfig { it.copy(scrollDistanceFraction = rounded) }
                    },
                    valueRange = 0.2f..0.9f,
                    steps = 13
                )
            }

            // Completion Sound Picker
            val soundPickerLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.StartActivityForResult()
            ) { result ->
                if (result.resultCode == Activity.RESULT_OK) {
                    val picked: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                    }
                    val defaultUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                    when {
                        picked == null -> {
                            viewModel.setCompletionSound(AppViewModel.COMPLETION_SOUND_MUTED, "Muted (Off)")
                        }
                        defaultUri != null && picked == defaultUri -> {
                            viewModel.setCompletionSound(null, null)
                        }
                        else -> {
                            val title = runCatching {
                                RingtoneManager.getRingtone(context, picked)?.getTitle(context)
                            }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Custom Sound"
                            viewModel.setCompletionSound(picked.toString(), title)
                        }
                    }
                }
            }

            val currentSoundLabel = when (state.config.completionSoundUri) {
                AppViewModel.COMPLETION_SOUND_MUTED -> "Muted (Off)"
                null, "" -> "Default Notification"
                else -> state.config.completionSoundTitle?.takeIf { it.isNotBlank() } ?: "Custom Sound"
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.NotificationsActive,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Completion Sound",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = currentSoundLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = {
                            val defaultUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                            val existingUri = when (state.config.completionSoundUri) {
                                AppViewModel.COMPLETION_SOUND_MUTED -> null
                                null, "" -> defaultUri
                                else -> runCatching { Uri.parse(state.config.completionSoundUri) }.getOrNull() ?: defaultUri
                            }
                            val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                                putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
                                putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Automation Completion Sound")
                                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                                putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                                putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, defaultUri)
                                putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existingUri)
                            }
                            runCatching { soundPickerLauncher.launch(intent) }
                                .onFailure { viewModel.showToast("Could not open sound picker") }
                        }
                    ) {
                        Text("Choose Sound")
                    }
                    OutlinedButton(
                        onClick = { viewModel.playCompletionDing() },
                        enabled = state.config.completionSoundUri != AppViewModel.COMPLETION_SOUND_MUTED
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Test")
                    }
                    if (state.config.completionSoundUri != null) {
                        TextButton(onClick = { viewModel.setCompletionSound(null, null) }) {
                            Text("Reset")
                        }
                    }
                }
            }
        }

        HorizontalDivider()

        // Privacy Assurance
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xFF16A34A).copy(alpha = 0.1f))
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = Icons.Default.PrivacyTip,
                contentDescription = null,
                tint = Color(0xFF16A34A),
                modifier = Modifier.size(20.dp)
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Strict Local-First Privacy",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = Color(0xFF16A34A)
                )
                Text(
                    text = "NovoBot never sends screen trees, screenshots, voice transcripts, or sessions to third-party servers. Outbound traffic is strictly restricted to your configured local LLM endpoint and permitted MCP servers. All sessions start in ephemeral Temporary Mode until explicitly saved.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
    }
}
