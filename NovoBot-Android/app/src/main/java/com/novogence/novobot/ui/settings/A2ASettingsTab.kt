package com.novogence.novobot.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novogence.novobot.data.models.A2AAgentConfig
import com.novogence.novobot.data.models.A2AAgentConnectionState
import com.novogence.novobot.data.models.KeyValuePair
import com.novogence.novobot.ui.components.BottomAlertDialog
import com.novogence.novobot.ui.components.LinkUtils
import com.novogence.novobot.viewmodel.AppUiState
import com.novogence.novobot.viewmodel.AppViewModel

@Composable
fun A2ASettingsTab(
    viewModel: AppViewModel,
    state: AppUiState
) {
    val agents = state.config.a2aAgents
    var selectedID by remember(agents.size) {
        mutableStateOf(agents.firstOrNull()?.id)
    }
    var showJsonSheet by remember { mutableStateOf(false) }
    var jsonDraft by remember { mutableStateOf("") }
    var jsonError by remember { mutableStateOf<String?>(null) }
    var showLogs by remember { mutableStateOf(false) }

    val activeAgent = agents.firstOrNull { it.id == selectedID } ?: agents.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header + JSON import/export + Add Agent
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "A2A Agents",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = {
                    jsonDraft = if (agents.isEmpty()) {
                        """
                        {
                          "a2aAgents": {
                            "Research Agent": {
                              "url": "https://agent.example.com",
                              "bearerToken": "",
                              "headers": {
                                "X-Custom-Header": "value"
                              }
                            }
                          }
                        }
                        """.trimIndent()
                    } else {
                        A2AAgentConfig.exportToStandardJSON(agents)
                    }
                    jsonError = null
                    showJsonSheet = true
                }
            ) {
                Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("JSON")
            }
            Button(
                onClick = {
                    val newAgent = A2AAgentConfig(
                        name = "External A2A Agent",
                        enabled = true,
                        url = "https://agent.example.com"
                    )
                    viewModel.updateConfig { it.copy(a2aAgents = it.a2aAgents + newAgent) }
                    selectedID = newAgent.id
                }
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Add")
            }
        }

        if (agents.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Configure Agent2Agent (A2A) External Agents",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                )
                Text(
                    text = "Connect external agents implementing the A2A protocol (v0.2 / v0.3 / v1.0). NovoBot discovers Agent Cards (/.well-known/agent-card.json or agent.json), supports Bearer token + optional custom headers, lets you delegate tasks from chat, and replays A2A agents in saved automations.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            // Agent chips list
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (agent in agents) {
                    val snap = state.a2aSnapshots[agent.id]
                    FilterChip(
                        selected = activeAgent?.id == agent.id,
                        onClick = { selectedID = agent.id },
                        leadingIcon = {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(a2aStatusColor(snap?.state, agent.enabled))
                            )
                        },
                        label = { Text(agent.name.ifBlank { "A2A Agent" }) }
                    )
                }
            }
        }

        if (activeAgent != null) {
            val snap = state.a2aSnapshots[activeAgent.id]
            var showToken by remember(activeAgent.id) { mutableStateOf(false) }

            fun updateAgent(transform: (A2AAgentConfig) -> A2AAgentConfig) {
                viewModel.updateConfig { cfg ->
                    cfg.copy(a2aAgents = cfg.a2aAgents.map { if (it.id == activeAgent.id) transform(it) else it })
                }
            }

            HorizontalDivider()

            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = activeAgent.name.ifBlank { "A2A Agent" },
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    )
                    Text(
                        text = "Tool ID: ${activeAgent.qualifiedToolName}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = activeAgent.enabled,
                    onCheckedChange = { on ->
                        updateAgent { it.copy(enabled = on) }
                        viewModel.launchSyncA2AAgents()
                    }
                )
                IconButton(
                    onClick = {
                        viewModel.removeA2AAgent(activeAgent.id)
                        selectedID = agents.firstOrNull { it.id != activeAgent.id }?.id
                    }
                ) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete", tint = MaterialTheme.colorScheme.error)
                }
            }

            // Status Banner + Discover/Connect button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .clip(CircleShape)
                        .background(a2aStatusColor(snap?.state, activeAgent.enabled))
                )
                Text(
                    text = snap?.state?.label ?: "Not connected",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    modifier = Modifier.weight(1f)
                )
                Button(onClick = { viewModel.reconnectA2AAgent(activeAgent) }) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Discover")
                }
            }

            OutlinedTextField(
                value = activeAgent.name,
                onValueChange = { v -> updateAgent { it.copy(name = v) } },
                label = { Text("Agent Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = activeAgent.url,
                onValueChange = { v -> updateAgent { it.copy(url = v) } },
                label = { Text("Agent URL or Agent Card URL") },
                placeholder = { Text("https://agent.example.com or .../.well-known/agent-card.json") },
                supportingText = {
                    Text("Accepts base URL, RPC endpoint, or direct agent-card.json URL.")
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = activeAgent.bearerToken,
                onValueChange = { v -> updateAgent { it.copy(bearerToken = v) } },
                label = { Text("Bearer Token (optional)") },
                placeholder = { Text("Enter bearer token (without 'Bearer ' prefix)") },
                singleLine = true,
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showToken = !showToken }) {
                        Icon(
                            imageVector = if (showToken) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = if (showToken) "Hide token" else "Show token"
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            A2AHeaderListEditor(
                title = "Optional HTTP Headers",
                addLabel = "Add Header",
                pairs = activeAgent.headers,
                onChanged = { list -> updateAgent { it.copy(headers = list) } }
            )

            // Allow Self-Signed TLS toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Allow self-signed TLS certificates",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = "Useful for local/LAN HTTPS agents with private certificates.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = activeAgent.allowSelfSignedTLS,
                    onCheckedChange = { v -> updateAgent { it.copy(allowSelfSignedTLS = v) } }
                )
            }

            // Require Approval toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Ask for approval before delegating to this agent",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = activeAgent.requireApproval,
                    onCheckedChange = { v -> updateAgent { it.copy(requireApproval = v) } }
                )
            }

            HorizontalDivider()

            // Discovered Agent Card & Skills
            val card = snap?.card
            val skills = card?.skills.orEmpty()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Agent Card & Skills (${skills.size})",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.weight(1f)
                )
                val logs = snap?.logs.orEmpty()
                if (logs.isNotEmpty()) {
                    TextButton(onClick = { showLogs = !showLogs }) {
                        Text(if (showLogs) "Hide Logs" else "Logs (${logs.size})")
                    }
                }
            }

            if (card != null) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = card.name.ifBlank { activeAgent.name },
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                    if (card.description.isNotBlank()) {
                        Text(
                            text = card.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    val metaParts = buildList {
                        if (card.protocolVersion.isNotBlank()) add("A2A ${card.protocolVersion}")
                        if (card.version.isNotBlank()) add("v${card.version}")
                        if (card.supportsStreaming) add("Streaming")
                    }
                    if (metaParts.isNotEmpty()) {
                        Text(
                            text = metaParts.joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (card.url.isNotBlank()) {
                        Text(
                            text = "RPC: ${card.url}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (skills.isEmpty()) {
                Text(
                    text = if (card == null) {
                        "Tap Discover to fetch this agent's A2A Agent Card and available skills."
                    } else {
                        "Agent Card discovered with no named skills listed — general task delegation is ready."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                for (skill in skills) {
                    val isEnabled = skill.id !in activeAgent.disabledSkills
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                updateAgent { cfg ->
                                    val nextDisabled = if (isEnabled) cfg.disabledSkills + skill.id
                                    else cfg.disabledSkills - skill.id
                                    cfg.copy(disabledSkills = nextDisabled)
                                }
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = isEnabled,
                            onCheckedChange = { checked ->
                                updateAgent { cfg ->
                                    val nextDisabled = if (checked) cfg.disabledSkills - skill.id
                                    else cfg.disabledSkills + skill.id
                                    cfg.copy(disabledSkills = nextDisabled)
                                }
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = skill.name.ifBlank { skill.id },
                                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium)
                            )
                            if (skill.id.isNotBlank() && skill.id != skill.name) {
                                Text(
                                    text = skill.id,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (skill.description.isNotBlank()) {
                                Text(
                                    text = skill.description,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            if (showLogs && !snap?.logs.isNullOrEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 160.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .verticalScroll(rememberScrollState())
                        .padding(8.dp)
                ) {
                    SelectionContainer {
                        Text(
                            text = LinkUtils.buildLinkifiedAnnotatedString(
                                text = snap!!.logs.joinToString("\n"),
                                linkColor = MaterialTheme.colorScheme.primary
                            ),
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
    }

    if (showJsonSheet) {
        BottomAlertDialog(
            onDismissRequest = { showJsonSheet = false },
            title = { Text("Import / Export a2aAgents JSON") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Import or export external A2A agent definitions with URL, optional bearerToken, and headers.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = jsonDraft,
                        onValueChange = { jsonDraft = it },
                        minLines = 7,
                        maxLines = 12,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        modifier = Modifier.fillMaxWidth()
                    )
                    jsonError?.let { err ->
                        Text(text = err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        try {
                            val imported = A2AAgentConfig.importFromStandardJSON(jsonDraft)
                            if (imported.isEmpty()) {
                                jsonError = "No valid A2A agents with a non-empty 'url' were found."
                                return@Button
                            }
                            viewModel.updateConfig { cfg ->
                                val list = cfg.a2aAgents.toMutableList()
                                for (agent in imported) {
                                    val idx = list.indexOfFirst { it.name == agent.name }
                                    if (idx >= 0) {
                                        list[idx] = agent.copy(id = list[idx].id)
                                    } else {
                                        list.add(agent)
                                    }
                                }
                                cfg.copy(a2aAgents = list)
                            }
                            showJsonSheet = false
                            viewModel.launchSyncA2AAgents()
                        } catch (e: Exception) {
                            jsonError = e.localizedMessage ?: e.message ?: "Invalid JSON"
                        }
                    }
                ) {
                    Text("Import")
                }
            },
            dismissButton = {
                TextButton(onClick = { showJsonSheet = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun A2AHeaderListEditor(
    title: String,
    addLabel: String,
    pairs: List<KeyValuePair>,
    onChanged: (List<KeyValuePair>) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(onClick = { onChanged(pairs + KeyValuePair()) }) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(addLabel)
            }
        }
        pairs.forEachIndexed { idx, pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedTextField(
                    value = pair.key,
                    onValueChange = { k ->
                        val copy = pairs.toMutableList()
                        copy[idx] = copy[idx].copy(key = k)
                        onChanged(copy)
                    },
                    placeholder = { Text("Header Name") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = pair.value,
                    onValueChange = { v ->
                        val copy = pairs.toMutableList()
                        copy[idx] = copy[idx].copy(value = v)
                        onChanged(copy)
                    },
                    placeholder = { Text("Value") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { onChanged(pairs.filterIndexed { i, _ -> i != idx }) }) {
                    Icon(Icons.Default.RemoveCircleOutline, contentDescription = "Remove", tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

internal fun a2aStatusColor(state: A2AAgentConnectionState?, enabled: Boolean): Color {
    if (!enabled) return Color.Gray.copy(alpha = 0.5f)
    return when (state) {
        is A2AAgentConnectionState.Connected -> Color(0xFF22C55E)
        is A2AAgentConnectionState.Connecting -> Color(0xFFF59E0B)
        is A2AAgentConnectionState.Error -> Color(0xFFEF4444)
        else -> Color.Gray
    }
}
