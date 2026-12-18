package com.novogence.novobot.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novogence.novobot.data.models.APIProviderConfig
import com.novogence.novobot.data.models.KeyValuePair
import com.novogence.novobot.data.models.ReasoningLevel
import com.novogence.novobot.services.ApiErrorFormatter
import com.novogence.novobot.viewmodel.AppUiState
import com.novogence.novobot.viewmodel.AppViewModel
import kotlinx.coroutines.launch

@Composable
fun ProvidersSettingsTab(
    viewModel: AppViewModel,
    state: AppUiState
) {
    val providers = state.config.providers
    var selectedID by remember(providers.size) {
        mutableStateOf(
            state.selectedProviderID?.takeIf { id -> providers.any { it.id == id } }
                ?: providers.firstOrNull()?.id
        )
    }
    var revealKey by remember { mutableStateOf(false) }
    var testStatus by remember(selectedID) { mutableStateOf<String?>(null) }
    var testIsError by remember(selectedID) { mutableStateOf(false) }
    var isTesting by remember { mutableStateOf(false) }
    var manualModelDraft by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    val activeIndex = providers.indexOfFirst { it.id == selectedID }.takeIf { it >= 0 }
        ?: providers.indices.firstOrNull()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Provider Selector Row + Add Provider
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "API Connections",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = {
                    val newProvider = APIProviderConfig(
                        name = "Local OpenAI-Compatible Server",
                        baseURL = "http://192.168.1.50:1234/v1"
                    )
                    viewModel.updateConfig { it.copy(providers = it.providers + newProvider) }
                    selectedID = newProvider.id
                }
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text("Add Provider")
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            providers.forEach { p ->
                val isDef = state.config.defaultProviderID == p.id
                FilterChip(
                    selected = activeIndex != null && providers[activeIndex].id == p.id,
                    onClick = { selectedID = p.id },
                    label = { Text(p.name.ifBlank { "Provider" }) },
                    leadingIcon = if (isDef) {
                        {
                            Icon(
                                Icons.Default.Star,
                                contentDescription = null,
                                tint = Color(0xFFEAB308),
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    } else null
                )
            }
        }

        if (activeIndex != null) {
            val provider = providers[activeIndex]

            fun updateCurrentProvider(transform: (APIProviderConfig) -> APIProviderConfig) {
                viewModel.updateConfig { cfg ->
                    val list = cfg.providers.toMutableList()
                    val idx = list.indexOfFirst { it.id == provider.id }
                    if (idx >= 0) list[idx] = transform(list[idx])
                    cfg.copy(providers = list)
                }
            }

            // Connection Details Header + Delete
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Connection Details",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.weight(1f)
                )
                if (providers.size > 1) {
                    IconButton(
                        onClick = {
                            val removedId = provider.id
                            viewModel.updateConfig { cfg ->
                                val rem = cfg.providers.filterNot { it.id == removedId }
                                cfg.copy(
                                    providers = rem,
                                    defaultProviderID = if (cfg.defaultProviderID == removedId) rem.firstOrNull()?.id else cfg.defaultProviderID
                                )
                            }
                            selectedID = providers.firstOrNull { it.id != removedId }?.id
                        }
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = "Delete provider", tint = MaterialTheme.colorScheme.error)
                    }
                }
            }

            OutlinedTextField(
                value = provider.name,
                onValueChange = { v -> updateCurrentProvider { it.copy(name = v) } },
                label = { Text("Name") },
                placeholder = { Text("LM Studio") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(
                    value = provider.baseURL,
                    onValueChange = { v -> updateCurrentProvider { it.copy(baseURL = v) } },
                    label = { Text("Base URL") },
                    placeholder = { Text("http://192.168.1.50:1234/v1") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "Normalized endpoint: ${provider.normalizedBaseURL}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            OutlinedTextField(
                value = state.apiKeys[provider.id].orEmpty(),
                onValueChange = { viewModel.updateAPIKey(provider.id, it) },
                label = { Text("API Key (optional for local servers)") },
                singleLine = true,
                visualTransformation = if (revealKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { revealKey = !revealKey }) {
                        Icon(
                            imageVector = if (revealKey) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "Toggle visibility"
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Allow self-signed HTTPS certificates",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        text = "Useful for LAN HTTPS reverse proxies",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = provider.allowSelfSignedTLS,
                    onCheckedChange = { checked -> updateCurrentProvider { it.copy(allowSelfSignedTLS = checked) } }
                )
            }

            // Custom HTTP Headers
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Custom HTTP Headers",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = {
                            updateCurrentProvider { it.copy(customHeaders = it.customHeaders + KeyValuePair()) }
                        }
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Add Header")
                    }
                }
                provider.customHeaders.forEachIndexed { hIdx, pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedTextField(
                            value = pair.key,
                            onValueChange = { k ->
                                updateCurrentProvider { p ->
                                    val copy = p.customHeaders.toMutableList()
                                    copy[hIdx] = copy[hIdx].copy(key = k)
                                    p.copy(customHeaders = copy)
                                }
                            },
                            placeholder = { Text("Header") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = pair.value,
                            onValueChange = { v ->
                                updateCurrentProvider { p ->
                                    val copy = p.customHeaders.toMutableList()
                                    copy[hIdx] = copy[hIdx].copy(value = v)
                                    p.copy(customHeaders = copy)
                                }
                            },
                            placeholder = { Text("Value") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                updateCurrentProvider { p ->
                                    p.copy(customHeaders = p.customHeaders.filterIndexed { i, _ -> i != hIdx })
                                }
                            }
                        ) {
                            Icon(Icons.Default.RemoveCircleOutline, contentDescription = "Remove", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }

            // Test Connection Button
            Button(
                onClick = {
                    isTesting = true
                    testStatus = null
                    scope.launch {
                        val res = viewModel.testConnection(provider)
                        isTesting = false
                        res.onSuccess { fetched ->
                            testIsError = false
                            val n = fetched.models.size
                            testStatus = "Connected! Found $n model${if (n == 1) "" else "s"} in ${fetched.latencyMs} ms."
                        }.onFailure { err ->
                            testIsError = true
                            testStatus = ApiErrorFormatter.formatThrowable(err)
                        }
                    }
                },
                enabled = !isTesting,
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isTesting) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp), color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Testing connection...")
                } else {
                    Text("Test Connection & Fetch Models")
                }
            }

            testStatus?.let { status ->
                Text(
                    text = status,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (testIsError) MaterialTheme.colorScheme.error else Color(0xFF16A34A)
                )
            }

            HorizontalDivider()

            // Models & Default Selection
            Text(
                text = "Models & Default Selection",
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
            )
            val defModel = state.config.defaultModelID
            if (!defModel.isNullOrBlank()) {
                val defProvName = providers.firstOrNull { it.id == state.config.defaultProviderID }?.name ?: "Provider"
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(Icons.Default.Star, contentDescription = null, tint = Color(0xFFEAB308), modifier = Modifier.size(16.dp))
                    Text(
                        text = "Default: $defModel ($defProvName)",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                    )
                }
            } else {
                Text(
                    text = "No default model set yet. Test connection and star a model below.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            val fetched = state.modelsByProvider[provider.id].orEmpty()
            fetched.forEach { model ->
                val isDef = state.config.defaultModelID == model.id && state.config.defaultProviderID == provider.id
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = model.id,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = { viewModel.setDefaultModel(provider.id, model.id) }
                    ) {
                        Icon(
                            imageVector = if (isDef) Icons.Default.Star else Icons.Outlined.StarOutline,
                            contentDescription = null,
                            tint = if (isDef) Color(0xFFEAB308) else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(if (isDef) "Default" else "Set Default", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            // Manual Model ID Fallback
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = manualModelDraft,
                    onValueChange = { manualModelDraft = it },
                    placeholder = { Text("Add manual model ID...") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = {
                        val trimmed = manualModelDraft.trim()
                        if (trimmed.isNotEmpty() && trimmed !in provider.manualModelIDs) {
                            updateCurrentProvider { it.copy(manualModelIDs = it.manualModelIDs + trimmed) }
                        }
                        manualModelDraft = ""
                    }
                ) {
                    Text("Add")
                }
            }
        }

        HorizontalDivider()

        // Default Generation Parameters
        Text(
            text = "Default Generation Parameters",
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
        )

        val gen = state.config.generation

        // Reasoning Level Selector (including explicit Off option)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "Reasoning Level",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
            )
            Text(
                text = "Select Off to disable thinking/reasoning_effort for faster direct replies and low-latency phone-use steps.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ReasoningLevel.entries.forEach { level ->
                    FilterChip(
                        selected = gen.reasoningLevel == level,
                        onClick = { viewModel.setReasoningLevel(level) },
                        label = { Text(level.label) }
                    )
                }
            }
        }

        OutlinedTextField(
            value = gen.systemPrompt,
            onValueChange = { v -> viewModel.updateConfig { it.copy(generation = it.generation.copy(systemPrompt = v)) } },
            label = { Text("System Prompt") },
            minLines = 3,
            maxLines = 5,
            modifier = Modifier.fillMaxWidth()
        )

        Column {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text("Temperature", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                Text(String.format("%.2f", gen.temperature), style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace))
            }
            Slider(
                value = gen.temperature.toFloat(),
                onValueChange = { v ->
                    viewModel.updateConfig { it.copy(generation = it.generation.copy(temperature = v.toDouble())) }
                },
                valueRange = 0f..2f,
                steps = 39
            )
        }

        Column {
            Row(modifier = Modifier.fillMaxWidth()) {
                Text("Top-P", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                Text(String.format("%.2f", gen.topP), style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace))
            }
            Slider(
                value = gen.topP.toFloat(),
                onValueChange = { v ->
                    viewModel.updateConfig { it.copy(generation = it.generation.copy(topP = v.toDouble())) }
                },
                valueRange = 0.05f..1.0f,
                steps = 18
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedTextField(
                value = (gen.maxTokens ?: 0).toString(),
                onValueChange = { raw ->
                    val parsed = raw.filter { it.isDigit() }.toIntOrNull() ?: 0
                    viewModel.updateConfig {
                        it.copy(generation = it.generation.copy(maxTokens = if (parsed > 0) parsed else null))
                    }
                },
                label = { Text("Max Tokens (0=default)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = gen.timeoutSeconds.toInt().toString(),
                onValueChange = { raw ->
                    val parsed = raw.filter { it.isDigit() }.toDoubleOrNull()?.coerceIn(10.0, 600.0) ?: 120.0
                    viewModel.updateConfig {
                        it.copy(generation = it.generation.copy(timeoutSeconds = parsed))
                    }
                },
                label = { Text("Timeout (sec)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(20.dp))
    }
}
