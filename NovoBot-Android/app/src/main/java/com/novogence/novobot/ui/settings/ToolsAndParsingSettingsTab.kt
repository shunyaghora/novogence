package com.novogence.novobot.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.novogence.novobot.viewmodel.AppUiState
import com.novogence.novobot.viewmodel.AppViewModel

@Composable
fun ToolsAndParsingSettingsTab(
    viewModel: AppViewModel,
    state: AppUiState
) {
    val context = LocalContext.current
    val gen = state.config.generation

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // DuckDuckGo Local Web Search
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Public, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = "DuckDuckGo Local Web Search",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }

            SettingSwitchRow(
                title = "Enable DuckDuckGo Web Search by default on new chats",
                checked = state.config.webSearchEnabledByDefault,
                onCheckedChange = { checked ->
                    viewModel.setWebSearchEnabled(checked)
                    viewModel.updateConfig { it.copy(webSearchEnabledByDefault = checked) }
                }
            )

            SettingSwitchRow(
                title = "Auto-fallback for models without native tool calling",
                subtitle = "If a model rejects OpenAI function-calling tools, NovoBot searches DuckDuckGo locally and injects results into the prompt context.",
                checked = gen.preFetchWebSearchFallback,
                onCheckedChange = { checked ->
                    viewModel.updateConfig { it.copy(generation = it.generation.copy(preFetchWebSearchFallback = checked)) }
                }
            )
        }

        HorizontalDivider()

        // Local Document & Image Parsing
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Description, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = "Local Document & Image Parsers (100% On-Device)",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }

            SettingSwitchRow(
                title = "Run on-device OCR on scanned PDF pages",
                checked = gen.enableScannedPDFOCR,
                onCheckedChange = { checked ->
                    viewModel.updateConfig { it.copy(generation = it.generation.copy(enableScannedPDFOCR = checked)) }
                }
            )

            SettingSwitchRow(
                title = "Also run on-device OCR on uploaded images",
                subtitle = "Extracts text from photos for non-vision text-only models.",
                checked = gen.enableImageOCR,
                onCheckedChange = { checked ->
                    viewModel.updateConfig { it.copy(generation = it.generation.copy(enableImageOCR = checked)) }
                }
            )

            OutlinedTextField(
                value = gen.maxDocumentCharacters.toString(),
                onValueChange = { raw ->
                    val parsed = raw.filter { it.isDigit() }.toIntOrNull()?.coerceIn(2000, 500_000) ?: 60_000
                    viewModel.updateConfig { it.copy(generation = it.generation.copy(maxDocumentCharacters = parsed)) }
                },
                label = { Text("Max characters per parsed document (~15k tokens at 60k)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Text(
                text = "Supported locally: PDF (PDFBox + on-device ML Kit OCR), DOCX, XLSX, PPTX, ODT (local XML), RTF, HTML, CSV/TSV, Markdown, JSON, source code, and PNG/JPG/WEBP/HEIC/GIF images.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        HorizontalDivider()

        // Agent Loop & Security
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = "Agentic Tool Loop & Storage",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Max tool-calling iterations per turn",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = {
                        val next = (gen.maxToolIterations - 1).coerceAtLeast(1)
                        viewModel.updateConfig { it.copy(generation = it.generation.copy(maxToolIterations = next)) }
                    }
                ) {
                    Icon(Icons.Default.Remove, contentDescription = "Decrease")
                }
                Text(
                    text = gen.maxToolIterations.toString(),
                    style = MaterialTheme.typography.titleSmall.copy(fontFamily = FontFamily.Monospace)
                )
                IconButton(
                    onClick = {
                        val next = (gen.maxToolIterations + 1).coerceAtMost(100)
                        viewModel.updateConfig { it.copy(generation = it.generation.copy(maxToolIterations = next)) }
                    }
                ) {
                    Icon(Icons.Default.Add, contentDescription = "Increase")
                }
            }

            SettingSwitchRow(
                title = "Encrypt API keys with Android Keystore (AES-256-GCM)",
                subtitle = "When off, keys are stored in an app-private local JSON file.",
                checked = state.config.useKeystoreForSecrets,
                onCheckedChange = { checked ->
                    viewModel.updateConfig { it.copy(useKeystoreForSecrets = checked) }
                }
            )

            Text(
                text = "Local data directory: ${context.filesDir.absolutePath}",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        HorizontalDivider()

        // Chat Gestures
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Default.TouchApp, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = "Chat Gestures",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
                )
            }

            SettingSwitchRow(
                title = "Double-tap to start a new temporary chat",
                subtitle = "Double-tap the chat or welcome screen area to start a fresh temporary conversation.",
                checked = state.config.doubleTapNewChatEnabled,
                onCheckedChange = { checked ->
                    viewModel.updateConfig { it.copy(doubleTapNewChatEnabled = checked) }
                }
            )
        }

        Spacer(modifier = Modifier.height(20.dp))
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.bodyMedium)
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
