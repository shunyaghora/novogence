package com.novogence.novobot.ui.chat

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novogence.novobot.data.models.A2AAgentConfig
import com.novogence.novobot.data.models.AttachmentKind
import com.novogence.novobot.data.models.ChatAttachment
import com.novogence.novobot.data.models.ChatMessage
import com.novogence.novobot.data.models.ReasoningLevel
import com.novogence.novobot.data.models.SavedAutomation
import com.novogence.novobot.ui.components.BottomAlertDialog
import com.novogence.novobot.ui.settings.a2aStatusColor
import com.novogence.novobot.viewmodel.AppUiState
import com.novogence.novobot.viewmodel.AppViewModel
import com.novogence.novobot.viewmodel.SettingsTab
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerBottomSheet(
    viewModel: AppViewModel,
    state: AppUiState,
    onDismiss: () -> Unit
) {
    var search by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Select Model",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = {
                        state.activeProvider?.let { viewModel.launchRefreshModels(it) }
                    }
                ) {
                    if (state.isFetchingModels) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = "Refresh models")
                    }
                }
            }

            // Provider Switcher
            if (state.config.providers.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    for (provider in state.config.providers) {
                        FilterChip(
                            selected = state.activeProvider?.id == provider.id,
                            onClick = { viewModel.selectProvider(provider.id) },
                            label = { Text(provider.name) }
                        )
                    }
                }
            }

            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Filter models...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                singleLine = true,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            )

            val filtered = state.availableModelsForActiveProvider.filter {
                search.isBlank() || it.id.contains(search, ignoreCase = true)
            }

            if (filtered.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = if (state.isFetchingModels) "Loading models..." else "No models loaded",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    state.lastModelFetchError?.let { err ->
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 3
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            onDismiss()
                            viewModel.openSettings(SettingsTab.CONNECTIONS)
                        }
                    ) {
                        Text("Configure Connection")
                    }
                }
            } else {
                val activePid = state.activeProvider?.id.orEmpty()
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(filtered, key = { it.id }) { model ->
                        val isCurrent = state.selectedModelID == model.id
                        val isDefault = state.config.defaultModelID == model.id &&
                            state.config.defaultProviderID == activePid

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(
                                    if (isCurrent) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                    else Color.Transparent
                                )
                                .clickable {
                                    viewModel.selectModel(activePid, model.id)
                                    onDismiss()
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (isCurrent) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                contentDescription = null,
                                tint = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = model.id,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { viewModel.setDefaultModel(activePid, model.id) },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    imageVector = if (isDefault) Icons.Default.Star else Icons.Outlined.StarOutline,
                                    contentDescription = "Set as default model",
                                    tint = if (isDefault) Color(0xFFEAB308) else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }

            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Tap ★ to set default model",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        onDismiss()
                        viewModel.openSettings(SettingsTab.CONNECTIONS)
                    }
                ) {
                    Text("Manage Servers")
                }
            }
        }
    }
}

@Composable
fun SaveChatDialog(
    viewModel: AppViewModel,
    state: AppUiState,
    onDismiss: () -> Unit
) {
    var title by remember { mutableStateOf(state.currentConversation.suggestedTitle) }
    var isGeneratingTitle by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    BottomAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Bookmark, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Save Conversation") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Save this temporary chat locally to your sidebar.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Conversation Title") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = {
                        isGeneratingTitle = true
                        scope.launch {
                            title = viewModel.generateAITitleForCurrentChat()
                            isGeneratingTitle = false
                        }
                    },
                    enabled = !isGeneratingTitle && state.selectedModelID.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isGeneratingTitle) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Generating title...")
                    } else {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Generate with AI")
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    viewModel.saveCurrentConversation(title)
                    onDismiss()
                },
                enabled = title.trim().isNotEmpty()
            ) {
                Text("Save Chat")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsQuickBottomSheet(
    viewModel: AppViewModel,
    state: AppUiState,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "Tools for This Chat",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )

            // DuckDuckGo Web Search Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Default.Public, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text("DuckDuckGo Web Search", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                    Text(
                        "Local search + webpage reader (no API key)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = state.webSearchEnabled,
                    onCheckedChange = { viewModel.setWebSearchEnabled(it) }
                )
            }

            HorizontalDivider()

            // Automated Phone-Use Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(Icons.Default.Smartphone, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(modifier = Modifier.weight(1f)) {
                    Text("Automated Phone-Use", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium))
                    Text(
                        if (state.accessibilityConnected) {
                            "Accessibility active — screen inspection & gestures ready"
                        } else {
                            "Enable NovoBot Accessibility Service in Phone-Use Settings"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = state.phoneUseEnabled,
                    onCheckedChange = { viewModel.setPhoneUseEnabled(it) }
                )
            }

            HorizontalDivider()

            // Reasoning Level Quick Control (Temporary for current session)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (state.sessionReasoningLevel != null && state.sessionReasoningLevel != state.config.generation.reasoningLevel) {
                        "Reasoning Level (Temporary · Default: ${state.config.generation.reasoningLevel.label})"
                    } else {
                        "Reasoning Level (Current Session)"
                    },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ReasoningLevel.entries.forEach { level ->
                        FilterChip(
                            selected = state.effectiveReasoningLevel == level,
                            onClick = { viewModel.setSessionReasoningLevel(level) },
                            label = { Text(level.label) }
                        )
                    }
                }
            }

            HorizontalDivider()

            // Skills Section
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Skills (.md)",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        onDismiss()
                        viewModel.openSettings(SettingsTab.SKILLS)
                    }
                ) {
                    Text("Manage")
                }
            }
            if (state.availableSkills.isEmpty()) {
                Text(
                    text = "No .md skills installed yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                for (skill in state.availableSkills.take(8)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(skill.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "/${skill.slug}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = skill.id in state.activeSkillIDs,
                            onCheckedChange = { viewModel.toggleSkillForCurrentChat(skill.id) }
                        )
                    }
                }
            }

            HorizontalDivider()

            // MCP Servers Section
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "MCP Servers",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        onDismiss()
                        viewModel.openSettings(SettingsTab.MCP)
                    }
                ) {
                    Text("Configure")
                }
            }
            val enabledServers = state.config.mcpServers.filter { it.enabled }
            if (enabledServers.isEmpty()) {
                Text(
                    text = "No enabled MCP servers. Add one in Settings → MCP.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                for (server in enabledServers) {
                    val snap = state.mcpSnapshots[server.id]
                    val isOn = server.id in state.activeMCPServerIDs
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    if (snap?.state?.isConnected == true) Color(0xFF22C55E) else Color(0xFFF59E0B)
                                )
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(server.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                snap?.state?.label ?: "Disconnected",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = isOn,
                            onCheckedChange = { viewModel.toggleMCPServerForChat(server.id, it) }
                        )
                    }
                }
            }

            HorizontalDivider()

            // A2A Agents Section (placed immediately after MCP Servers)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "A2A Agents",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        onDismiss()
                        viewModel.openSettings(SettingsTab.A2A)
                    }
                ) {
                    Text("Configure")
                }
            }
            val enabledA2AAgents = state.config.a2aAgents.filter { it.enabled && it.url.isNotBlank() }
            if (enabledA2AAgents.isEmpty()) {
                Text(
                    text = "No enabled A2A agents. Add one in Settings → A2A.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                for (agent in enabledA2AAgents) {
                    val snap = state.a2aSnapshots[agent.id]
                    val isOn = agent.id in state.activeA2AAgentIDs
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(a2aStatusColor(snap?.state, agent.enabled))
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(agent.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                snap?.state?.label ?: agent.url,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Switch(
                            checked = isOn,
                            onCheckedChange = { viewModel.toggleA2AAgentForChat(agent.id, it) }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun A2AAgentsQuickBottomSheet(
    viewModel: AppViewModel,
    state: AppUiState,
    onDismiss: () -> Unit
) {
    val enabledAgents = state.config.a2aAgents.filter { it.enabled && it.url.isNotBlank() }
    var delegatingAgent by remember { mutableStateOf<A2AAgentConfig?>(null) }
    var delegationPrompt by remember(delegatingAgent?.id) {
        mutableStateOf(state.composerText.trim())
    }
    var selectedSkill by remember(delegatingAgent?.id) { mutableStateOf<String?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Hub, contentDescription = null, tint = Color(0xFF0284C7))
                Text(
                    text = "A2A External Agents",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = {
                        onDismiss()
                        viewModel.openSettings(SettingsTab.A2A)
                    }
                ) {
                    Text("Configure")
                }
            }

            Text(
                text = "Toggle agents ON so NovoBot can delegate automatically in chat, or tap Delegate to invoke an external A2A agent directly.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (enabledAgents.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "No A2A agents configured yet. Add external A2A protocol agents with URL, optional Bearer token, and custom headers.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = {
                            onDismiss()
                            viewModel.openSettings(SettingsTab.A2A)
                        }
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Add A2A Agent")
                    }
                }
            } else {
                for (agent in enabledAgents) {
                    val snap = state.a2aSnapshots[agent.id]
                    val isOn = agent.id in state.activeA2AAgentIDs
                    val isDelegatingHere = delegatingAgent?.id == agent.id
                    val card = snap?.card
                    val enabledSkills = card?.skills.orEmpty().filter { it.id !in agent.disabledSkills }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(
                                if (isOn) Color(0xFF0284C7).copy(alpha = 0.08f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            )
                            .border(
                                width = 1.dp,
                                color = if (isOn) Color(0xFF0284C7).copy(alpha = 0.35f) else Color.Transparent,
                                shape = RoundedCornerShape(12.dp)
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(a2aStatusColor(snap?.state, agent.enabled))
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = agent.name.ifBlank { "A2A Agent" },
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = card?.description?.takeIf { it.isNotBlank() }
                                        ?: snap?.state?.label
                                        ?: agent.url,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Switch(
                                checked = isOn,
                                onCheckedChange = { viewModel.toggleA2AAgentForChat(agent.id, it) }
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = snap?.state?.label ?: "Ready",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            OutlinedButton(
                                onClick = {
                                    delegatingAgent = if (isDelegatingHere) null else agent
                                }
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(modifier = Modifier.width(5.dp))
                                Text(if (isDelegatingHere) "Close" else "Delegate")
                            }
                        }

                        if (isDelegatingHere) {
                            HorizontalDivider()
                            if (enabledSkills.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    FilterChip(
                                        selected = selectedSkill == null,
                                        onClick = { selectedSkill = null },
                                        label = { Text("Auto skill") }
                                    )
                                    for (skill in enabledSkills) {
                                        val skillId = skill.id.ifBlank { skill.name }
                                        FilterChip(
                                            selected = selectedSkill == skillId,
                                            onClick = { selectedSkill = skillId },
                                            label = { Text(skill.name.ifBlank { skill.id }) }
                                        )
                                    }
                                }
                            }
                            OutlinedTextField(
                                value = delegationPrompt,
                                onValueChange = { delegationPrompt = it },
                                label = { Text("Task / message for ${agent.name}") },
                                placeholder = { Text("Describe what to delegate...") },
                                minLines = 2,
                                maxLines = 5,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Button(
                                onClick = {
                                    val promptToSend = delegationPrompt.trim()
                                    if (promptToSend.isNotEmpty()) {
                                        if (state.composerText.trim() == promptToSend) {
                                            viewModel.updateComposerText("")
                                        }
                                        onDismiss()
                                        viewModel.invokeA2AAgentDirectly(
                                            agent = agent,
                                            prompt = promptToSend,
                                            skill = selectedSkill
                                        )
                                    }
                                },
                                enabled = delegationPrompt.trim().isNotEmpty() && !state.isGenerating,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Invoke ${agent.name}")
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SkillsQuickBottomSheet(
    viewModel: AppViewModel,
    state: AppUiState,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Markdown Skills (.md)",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        modifier = Modifier.weight(1f)
                    )
                    if (state.availableSkills.isNotEmpty()) {
                        val allSelected = state.availableSkills.all { it.id in state.activeSkillIDs }
                        TextButton(
                            onClick = {
                                if (allSelected) {
                                    state.availableSkills.forEach {
                                        if (it.id in state.activeSkillIDs) viewModel.toggleSkillForCurrentChat(it.id)
                                    }
                                } else {
                                    state.availableSkills.forEach {
                                        if (it.id !in state.activeSkillIDs) viewModel.toggleSkillForCurrentChat(it.id)
                                    }
                                }
                            }
                        ) {
                            Text(if (allSelected) "Clear All" else "Select All")
                        }
                    }
                    TextButton(
                        onClick = {
                            onDismiss()
                            viewModel.openSettings(SettingsTab.SKILLS)
                        }
                    ) {
                        Text("Manage")
                    }
                }

            if (state.availableSkills.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "No .md skills found yet. Create or import Markdown skill files to reuse instructions across chats.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(
                        onClick = {
                            onDismiss()
                            viewModel.openSettings(SettingsTab.SKILLS)
                        }
                    ) {
                        Text("Add or Import Skills")
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(state.availableSkills, key = { it.id }) { skill ->
                        val isSelected = skill.id in state.activeSkillIDs
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(
                                    if (isSelected) MaterialTheme.colorScheme.secondary.copy(alpha = 0.14f)
                                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (isSelected) MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f)
                                    else Color.Transparent,
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .clickable { viewModel.toggleSkillForCurrentChat(skill.id) }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = skill.name,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = isSelected,
                                onCheckedChange = { viewModel.toggleSkillForCurrentChat(skill.id) }
                            )
                        }
                    }
                }
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val count = state.activeSkills.size
                    Text(if (count > 0) "Done ($count selected)" else "Done")
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
        }
    }
}

@Composable
fun AttachmentPreviewDialog(
    attachment: ChatAttachment,
    onDismiss: () -> Unit
) {
    val fullBitmap = remember(attachment.imageBase64) {
        attachment.imageBase64?.let { b64 ->
            runCatching {
                val bytes = Base64.decode(b64, Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
            }.getOrNull()
        }
    }

    BottomAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text(attachment.filename, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val meta = buildString {
                    append(attachment.mimeType)
                    append(" · ${attachment.formattedSize}")
                    attachment.pageCount?.let { append(" · $it pages") }
                    if (attachment.truncated) append(" · Truncated")
                }
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (attachment.kind == AttachmentKind.image && fullBitmap != null) {
                    Image(
                        bitmap = fullBitmap,
                        contentDescription = attachment.filename,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                    attachment.ocrText?.takeIf { it.isNotBlank() }?.let { ocr ->
                        Text(
                            text = "On-Device OCR Text",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        SelectionContainer {
                            Text(
                                text = ocr,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .padding(8.dp)
                            )
                        }
                    }
                } else {
                    SelectionContainer {
                        Text(
                            text = attachment.extractedText ?: "(No text extracted)",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .padding(10.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

@Composable
fun SaveAutomationDialog(
    suggestedName: String,
    stepCount: Int,
    mcpStepCount: Int = 0,
    a2aStepCount: Int = 0,
    canGenerateTitle: Boolean,
    onGenerateTitle: suspend () -> String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var name by remember(suggestedName) { mutableStateOf(suggestedName) }
    var isGeneratingTitle by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val phoneStepCount = (stepCount - mcpStepCount - a2aStepCount).coerceAtLeast(0)
    val summaryText = when {
        stepCount > 0 -> {
            val parts = buildList {
                if (phoneStepCount > 0) add("$phoneStepCount phone-use")
                if (mcpStepCount > 0) add("$mcpStepCount MCP")
                if (a2aStepCount > 0) add("$a2aStepCount A2A")
            }
            val breakdown = if (parts.isNotEmpty()) " (${parts.joinToString(", ")})" else ""
            val extras = buildList {
                if (mcpStepCount > 0) add("MCP tools")
                if (a2aStepCount > 0) add("A2A agents")
            }
            if (extras.isNotEmpty()) {
                "Save these $stepCount step${if (stepCount == 1) "" else "s"}$breakdown and their ${extras.joinToString(" & ")} locally to replay anytime, even if turned off in chat."
            } else {
                "Save these $phoneStepCount phone-use step${if (phoneStepCount == 1) "" else "s"} locally to replay them directly anytime."
            }
        }
        else ->
            "Save this prompt and its active tools, A2A agents, and skills locally to rerun anytime."
    }

    BottomAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Bolt, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Save as Automation") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Automation Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = {
                        isGeneratingTitle = true
                        scope.launch {
                            name = onGenerateTitle()
                            isGeneratingTitle = false
                        }
                    },
                    enabled = !isGeneratingTitle && canGenerateTitle,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isGeneratingTitle) {
                        CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Generating title...")
                    } else {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Generate with AI")
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(name)
                    onDismiss()
                },
                enabled = name.trim().isNotEmpty()
            ) {
                Text("Save Automation")
            }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutomationsBottomSheet(
    viewModel: AppViewModel,
    state: AppUiState,
    onDismiss: () -> Unit
) {
    var renamingItem by remember { mutableStateOf<SavedAutomation?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var schedulingItem by remember { mutableStateOf<SavedAutomation?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Bolt, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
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
                TextButton(
                    onClick = {
                        onDismiss()
                        viewModel.openSettings(SettingsTab.AUTOMATIONS)
                    }
                ) {
                    Text("Manage")
                }
            }

            if (state.savedAutomations.isEmpty()) {
                Text(
                    text = "No saved automations yet. After any chat response or phone-use task, tap \"Save Auto\" on the assistant response to save it for one-tap replay.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                for (auto in state.savedAutomations) {
                    var menuOpen by remember(auto.id) { mutableStateOf(false) }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = auto.name,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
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
                        }
                        Button(
                            onClick = {
                                onDismiss()
                                viewModel.runSavedAutomation(auto)
                            }
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Run")
                        }
                        Box {
                            IconButton(
                                onClick = { menuOpen = true },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Default.MoreVert, contentDescription = "Options")
                            }
                            DropdownMenu(
                                expanded = menuOpen,
                                onDismissRequest = { menuOpen = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Schedule") },
                                    leadingIcon = { Icon(Icons.Default.Schedule, contentDescription = null) },
                                    onClick = {
                                        menuOpen = false
                                        schedulingItem = auto
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Rename") },
                                    leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                    onClick = {
                                        menuOpen = false
                                        renameDraft = auto.name
                                        renamingItem = auto
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                                    leadingIcon = {
                                        Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                    },
                                    onClick = {
                                        menuOpen = false
                                        viewModel.deleteAutomation(auto.id)
                                    }
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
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
}

@Composable
fun ScheduleAutomationDialog(
    automation: SavedAutomation,
    onSave: (enabled: Boolean, hour: Int, minute: Int, repeatDaily: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var enabled by remember(automation.id) { mutableStateOf(true) }
    var hour by remember(automation.id) { mutableStateOf(automation.scheduleHour.coerceIn(0, 23)) }
    var minute by remember(automation.id) { mutableStateOf(automation.scheduleMinute.coerceIn(0, 59)) }
    var repeatDaily by remember(automation.id) { mutableStateOf(automation.scheduleRepeatDaily) }

    BottomAlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Default.Schedule, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text("Schedule Automation") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = automation.name,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Enable Schedule", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }

                if (enabled) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text("Hour (0–23)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { hour = (hour + 23) % 24 }) {
                                    Icon(Icons.Default.Remove, contentDescription = "Decrease hour")
                                }
                                Text(
                                    text = String.format("%02d", hour),
                                    style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace)
                                )
                                IconButton(onClick = { hour = (hour + 1) % 24 }) {
                                    Icon(Icons.Default.Add, contentDescription = "Increase hour")
                                }
                            }
                        }

                        Text(":", style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))

                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text("Minute", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { minute = (minute + 59) % 60 }) {
                                    Icon(Icons.Default.Remove, contentDescription = "Decrease minute")
                                }
                                Text(
                                    text = String.format("%02d", minute),
                                    style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Monospace)
                                )
                                IconButton(onClick = { minute = (minute + 1) % 60 }) {
                                    Icon(Icons.Default.Add, contentDescription = "Increase minute")
                                }
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = repeatDaily,
                            onClick = { repeatDaily = true },
                            label = { Text("Daily") }
                        )
                        FilterChip(
                            selected = !repeatDaily,
                            onClick = { repeatDaily = false },
                            label = { Text("One-time") }
                        )
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
        confirmButton = {
            Button(onClick = { onSave(enabled, hour, minute, repeatDaily) }) {
                Text(if (enabled) "Save Schedule" else "Clear Schedule")
            }
        }
    )
}
