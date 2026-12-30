package com.novogence.novobot.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novogence.novobot.data.models.KeyValuePair
import com.novogence.novobot.data.models.MCPServerConfig
import com.novogence.novobot.data.models.MCPServerConnectionState
import com.novogence.novobot.data.models.MCPTransportType
import com.novogence.novobot.ui.components.BottomAlertDialog
import com.novogence.novobot.ui.components.LinkUtils
import com.novogence.novobot.viewmodel.AppUiState
import com.novogence.novobot.viewmodel.AppViewModel

@Composable
fun MCPSettingsTab(
    viewModel: AppViewModel,
    state: AppUiState
) {
    val servers = state.config.mcpServers
    var selectedID by remember(servers.size) {
        mutableStateOf(servers.firstOrNull()?.id)
    }
    var showJsonSheet by remember { mutableStateOf(false) }
    var jsonDraft by remember { mutableStateOf("") }
    var jsonError by remember { mutableStateOf<String?>(null) }
    var showLogs by remember { mutableStateOf(false) }

    val activeServer = servers.firstOrNull { it.id == selectedID } ?: servers.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header + JSON import/export + Add Server
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "MCP Servers",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = {
                    jsonDraft = if (servers.isEmpty()) {
                        """
                        {
                          "mcpServers": {
                            "remote-example": {
                              "url": "http://192.168.1.50:8080/mcp"
                            }
                          }
                        }
                        """.trimIndent()
                    } else {
                        MCPServerConfig.exportToStandardJSON(servers)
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
                    val newServer = MCPServerConfig(
                        name = "Remote MCP",
                        enabled = true,
                        transport = MCPTransportType.http,
                        url = "http://192.168.1.50:8080/mcp"
                    )
                    viewModel.updateConfig { it.copy(mcpServers = it.mcpServers + newServer) }
                    selectedID = newServer.id
                }
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Add")
            }
        }

        if (servers.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Configure Model Context Protocol (MCP) Servers",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                )
                Text(
                    text = "Connect remote Streamable HTTP / SSE MCP endpoints (or local Stdio processes), or import standard mcpServers JSON.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            // Server chips list
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (srv in servers) {
                    val snap = state.mcpSnapshots[srv.id]
                    FilterChip(
                        selected = activeServer?.id == srv.id,
                        onClick = { selectedID = srv.id },
                        leadingIcon = {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(statusColor(snap?.state, srv.enabled))
                            )
                        },
                        label = { Text(srv.name.ifBlank { "MCP Server" }) }
                    )
                }
            }
        }

        if (activeServer != null) {
            val snap = state.mcpSnapshots[activeServer.id]
            var argsDraft by remember(activeServer.id) {
                mutableStateOf(activeServer.args.joinToString(" "))
            }
            var showToken by remember(activeServer.id) { mutableStateOf(false) }

            fun updateServer(transform: (MCPServerConfig) -> MCPServerConfig) {
                viewModel.updateConfig { cfg ->
                    cfg.copy(mcpServers = cfg.mcpServers.map { if (it.id == activeServer.id) transform(it) else it })
                }
            }

            HorizontalDivider()

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = activeServer.name.ifBlank { "MCP Server" },
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = activeServer.enabled,
                    onCheckedChange = { on ->
                        updateServer { it.copy(enabled = on) }
                        viewModel.launchSyncMCPServers()
                    }
                )
                IconButton(
                    onClick = {
                        viewModel.removeMCPServer(activeServer.id)
                        selectedID = servers.firstOrNull { it.id != activeServer.id }?.id
                    }
                ) {
                    Icon(Icons.Default.Delete, contentDescription = "Delete", tint = MaterialTheme.colorScheme.error)
                }
            }

            // Status Banner + Connect button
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
                        .background(statusColor(snap?.state, activeServer.enabled))
                )
                Text(
                    text = snap?.state?.label ?: "Disconnected",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    modifier = Modifier.weight(1f)
                )
                Button(onClick = { viewModel.reconnectMCPServer(activeServer) }) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Connect")
                }
            }

            OutlinedTextField(
                value = activeServer.name,
                onValueChange = { v -> updateServer { it.copy(name = v) } },
                label = { Text("Server Name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            // Transport selector (equal width & equal height buttons)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MCPTransportType.entries.forEach { t ->
                    FilterChip(
                        selected = activeServer.transport == t,
                        onClick = { updateServer { it.copy(transport = t) } },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        label = {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = t.displayName,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    )
                }
            }

            if (activeServer.transport == MCPTransportType.http) {
                OutlinedTextField(
                    value = activeServer.url,
                    onValueChange = { v -> updateServer { it.copy(url = v) } },
                    label = { Text("Endpoint URL") },
                    placeholder = { Text("http://192.168.1.50:8080/mcp") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = activeServer.bearerToken,
                    onValueChange = { v -> updateServer { it.copy(bearerToken = v) } },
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
                KeyValueListEditor(
                    title = "Optional HTTP Headers",
                    addLabel = "Add Header",
                    pairs = activeServer.headers,
                    onChanged = { list -> updateServer { it.copy(headers = list) } }
                )
            } else {
                Text(
                    text = "Note: On standalone Android phones, remote HTTP/SSE MCP servers are recommended since CLI runtimes (npx/uvx) are not bundled on Android.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = activeServer.command,
                    onValueChange = { v -> updateServer { it.copy(command = v) } },
                    label = { Text("Command") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = argsDraft,
                    onValueChange = { v ->
                        argsDraft = v
                        updateServer { it.copy(args = splitArgs(v)) }
                    },
                    label = { Text("Arguments (space-separated)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = activeServer.workingDirectory,
                    onValueChange = { v -> updateServer { it.copy(workingDirectory = v) } },
                    label = { Text("Working Directory (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                KeyValueListEditor(
                    title = "Environment Variables",
                    addLabel = "Add Env Var",
                    pairs = activeServer.env,
                    onChanged = { list -> updateServer { it.copy(env = list) } }
                )
            }

            // Require Approval toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Ask for approval before executing tools from this server",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = activeServer.requireApproval,
                    onCheckedChange = { v -> updateServer { it.copy(requireApproval = v) } }
                )
            }

            HorizontalDivider()

            // Discovered Tools
            val tools = snap?.tools.orEmpty()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Discovered Tools (${tools.size})",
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

            if (tools.isEmpty()) {
                Text(
                    text = "Tap Connect to discover tools exposed by this server.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                for (tool in tools) {
                    val isEnabled = tool.name !in activeServer.disabledTools
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                updateServer { srv ->
                                    val nextDisabled = if (isEnabled) srv.disabledTools + tool.name
                                    else srv.disabledTools - tool.name
                                    srv.copy(disabledTools = nextDisabled)
                                }
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = isEnabled,
                            onCheckedChange = { checked ->
                                updateServer { srv ->
                                    val nextDisabled = if (checked) srv.disabledTools - tool.name
                                    else srv.disabledTools + tool.name
                                    srv.copy(disabledTools = nextDisabled)
                                }
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = tool.name,
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Medium
                                )
                            )
                            if (tool.description.isNotBlank()) {
                                Text(
                                    text = tool.description,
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
            title = { Text("Import / Export mcpServers JSON") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Paste standard Claude Desktop / Cursor / Open WebUI mcpServers JSON.",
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
                            val imported = MCPServerConfig.importFromStandardJSON(jsonDraft)
                            viewModel.updateConfig { cfg ->
                                val list = cfg.mcpServers.toMutableList()
                                for (srv in imported) {
                                    val idx = list.indexOfFirst { it.name == srv.name }
                                    if (idx >= 0) {
                                        list[idx] = srv.copy(id = list[idx].id)
                                    } else {
                                        list.add(srv)
                                    }
                                }
                                cfg.copy(mcpServers = list)
                            }
                            showJsonSheet = false
                            viewModel.launchSyncMCPServers()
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
private fun KeyValueListEditor(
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
                    placeholder = { Text("Key") },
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

private fun statusColor(state: MCPServerConnectionState?, enabled: Boolean): Color {
    if (!enabled) return Color.Gray.copy(alpha = 0.5f)
    return when (state) {
        is MCPServerConnectionState.Connected -> Color(0xFF22C55E)
        is MCPServerConnectionState.Connecting -> Color(0xFFF59E0B)
        is MCPServerConnectionState.Error -> Color(0xFFEF4444)
        else -> Color.Gray
    }
}

private fun splitArgs(input: String): List<String> {
    val result = mutableListOf<String>()
    val current = StringBuilder()
    var quote: Char? = null
    for (ch in input) {
        if (quote != null) {
            if (ch == quote) quote = null else current.append(ch)
        } else if (ch == '"' || ch == '\'') {
            quote = ch
        } else if (ch.isWhitespace()) {
            if (current.isNotEmpty()) {
                result.add(current.toString())
                current.clear()
            }
        } else {
            current.append(ch)
        }
    }
    if (current.isNotEmpty()) result.add(current.toString())
    return result
}
