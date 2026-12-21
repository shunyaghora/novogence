package com.novogence.novobot.ui.settings

import android.os.Environment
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.novogence.novobot.data.models.AppConfig
import com.novogence.novobot.services.LocalFileService
import com.novogence.novobot.viewmodel.AppUiState
import com.novogence.novobot.viewmodel.AppViewModel

@Composable
fun ToolsAndParsingSettingsTab(
    viewModel: AppViewModel,
    state: AppUiState
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val gen = state.config.generation
    var allFilesAccessGranted by remember {
        mutableStateOf(LocalFileService.hasAllFilesAccess(context))
    }
    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                allFilesAccessGranted = LocalFileService.hasAllFilesAccess(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val systemDownloadsDir = remember {
        runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)?.absolutePath
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: AppConfig.DEFAULT_SOURCE_DIR
    }
    var sourceDirInput by remember { mutableStateOf(state.config.defaultSourceDir) }
    LaunchedEffect(state.config.defaultSourceDir) {
        if (sourceDirInput.trim().trimEnd('/') != state.config.defaultSourceDir.trim().trimEnd('/')) {
            sourceDirInput = state.config.defaultSourceDir
        }
    }

    var destinationDirInput by remember { mutableStateOf(state.config.defaultDestinationDir) }
    LaunchedEffect(state.config.defaultDestinationDir) {
        if (destinationDirInput.trim().trimEnd('/') != state.config.defaultDestinationDir.trim().trimEnd('/')) {
            destinationDirInput = state.config.defaultDestinationDir
        }
    }

    var driveFolderInput by remember { mutableStateOf(state.config.defaultDriveFolder) }
    LaunchedEffect(state.config.defaultDriveFolder) {
        val cleaned = state.config.defaultDriveFolder.replace('\\', '/').trim().trim('/')
        if (driveFolderInput.replace('\\', '/').trim().trim('/') != cleaned) {
            driveFolderInput = state.config.defaultDriveFolder
        }
    }

    val sourceFolderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            val resolved = LocalFileService.resolveTreeUriToPath(context, uri)
            if (resolved != null) {
                sourceDirInput = resolved
                viewModel.updateConfig { it.copy(defaultSourceDir = resolved) }
                viewModel.showToast("Source folder set to $resolved")
            } else {
                viewModel.showToast("Could not resolve selected folder to a local filesystem path")
            }
        }
    }

    val destinationFolderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            val resolved = LocalFileService.resolveTreeUriToPath(context, uri)
            if (resolved != null) {
                destinationDirInput = resolved
                viewModel.updateConfig { it.copy(defaultDestinationDir = resolved) }
                viewModel.showToast("Destination folder set to $resolved")
            } else {
                viewModel.showToast("Could not resolve selected folder to a local filesystem path")
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Local Storage & All Files Access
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
                    imageVector = Icons.Default.FolderOpen,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Local Storage & File Access",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (allFilesAccessGranted) Icons.Default.CheckCircle else Icons.Default.Warning,
                    contentDescription = null,
                    tint = if (allFilesAccessGranted) Color(0xFF16A34A) else Color(0xFFD97706),
                    modifier = Modifier.size(20.dp)
                )
            }

            Text(
                text = if (allFilesAccessGranted) {
                    "All files access is granted. `read_local_file` can browse and read directly from your Default Source Directory, and `save_to_destination` writes directly to your Default Destination Directory."
                } else {
                    "All files access is not granted yet. Grant it for direct access to your configured Source and Destination folders outside Downloads."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Button(
                onClick = {
                    val opened = LocalFileService.openAllFilesAccessSettings(context)
                    if (!opened) {
                        viewModel.showToast("Could not open All files access settings on this Android version.")
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (allFilesAccessGranted) "Manage All Files Access" else "Grant All Files Access")
            }

            OutlinedTextField(
                value = sourceDirInput,
                onValueChange = { raw ->
                    sourceDirInput = raw
                    val normalized = raw.trim().trimEnd('/').ifEmpty { systemDownloadsDir }
                    viewModel.updateConfig { it.copy(defaultSourceDir = normalized) }
                },
                label = { Text("Default Source Directory") },
                placeholder = { Text(systemDownloadsDir) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedButton(
                onClick = {
                    runCatching { sourceFolderPickerLauncher.launch(null) }
                        .onFailure { viewModel.showToast("Could not open folder picker") }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Default.FolderOpen,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.padding(start = 6.dp))
                Text("Select Source Folder")
            }

            OutlinedTextField(
                value = destinationDirInput,
                onValueChange = { raw ->
                    destinationDirInput = raw
                    val normalized = raw.trim().trimEnd('/').ifEmpty { systemDownloadsDir }
                    viewModel.updateConfig { it.copy(defaultDestinationDir = normalized) }
                },
                label = { Text("Default Destination Directory") },
                placeholder = { Text(systemDownloadsDir) },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedButton(
                onClick = {
                    runCatching { destinationFolderPickerLauncher.launch(null) }
                        .onFailure { viewModel.showToast("Could not open folder picker") }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Default.Folder,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.padding(start = 6.dp))
                Text("Select Destination Folder")
            }

            OutlinedTextField(
                value = driveFolderInput,
                onValueChange = { raw ->
                    driveFolderInput = raw
                    val normalized = raw.replace('\\', '/').trim().trim('/').trim()
                        .ifEmpty { AppConfig.DEFAULT_DRIVE_FOLDER }
                    viewModel.updateConfig { it.copy(defaultDriveFolder = normalized) }
                },
                label = { Text("Default Google Drive Folder") },
                placeholder = { Text(AppConfig.DEFAULT_DRIVE_FOLDER) },
                supportingText = {
                    Text("Uploads automatically resolve (or create) and cache this folder's Drive ID.")
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
            )

            Text(
                text = "Files stay strictly on-device except when shared with your configured local LLM or explicitly enabled MCP servers.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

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
