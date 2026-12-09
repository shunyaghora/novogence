package com.novogence.novotunes.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.novogence.novotunes.data.models.MusicSource
import com.novogence.novotunes.data.models.SleepTimerCalculator
import com.novogence.novotunes.data.models.SourceType
import com.novogence.novotunes.playback.PlayerUiState
import com.novogence.novotunes.ui.library.sourceTypeIcon
import com.novogence.novotunes.viewmodel.LibraryUiState
import com.novogence.novotunes.viewmodel.LibraryViewModel
import com.novogence.novotunes.viewmodel.SourceSyncState
import java.net.URI
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: LibraryViewModel,
    state: LibraryUiState,
    playerState: PlayerUiState,
    onPickLocalFolder: () -> Unit,
    onBack: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var showConfigJsonDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Text(
                        text = "Settings",
                        fontWeight = FontWeight.Bold
                    )
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            TabRow(selectedTabIndex = selectedTab) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    text = { Text("Music Folders") }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    text = { Text("Playback & Cache") }
                )
            }

            if (selectedTab == 0) {
                MusicSourcesTab(
                    state = state,
                    onPickLocalFolder = onPickLocalFolder,
                    onAddSource = { viewModel.openAddSourceDialog(SourceType.SMB) },
                    onToggleEnabled = { src, enabled -> viewModel.toggleSourceEnabled(src, enabled) },
                    onRescan = { viewModel.rescanSource(it) },
                    onEdit = { viewModel.openEditSourceDialog(it) },
                    onRemove = { viewModel.removeSource(it) },
                    onViewConfigJson = { showConfigJsonDialog = true }
                )
            } else {
                PlaybackAndCacheTab(
                    state = state,
                    sleepTimerRemainingSeconds = playerState.sleepTimerRemainingSeconds,
                    configPath = viewModel.configFilePath(),
                    onIncludeSubfoldersChanged = { viewModel.setIncludeSubfolders(it) },
                    onAutoTrackAdvanceChanged = { viewModel.setAutoTrackAdvance(it) },
                    onOpenSleepTimer = { viewModel.setShowingSleepTimerDialog(true) },
                    onCacheLimitChanged = { viewModel.updateCacheLimit(it) },
                    onClearCache = { viewModel.clearRemoteCache() },
                    onViewConfigJson = { showConfigJsonDialog = true }
                )
            }
        }
    }

    if (showConfigJsonDialog) {
        val context = LocalContext.current
        val jsonText = remember(state.config) { viewModel.exportConfigJson() }
        AlertDialog(
            onDismissRequest = { showConfigJsonDialog = false },
            title = { Text("config.json") },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        text = "Passwords and SSH keys are stored separately in Android Keystore.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(10.dp)
                    ) {
                        Text(
                            text = jsonText,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("NovoTunes config.json", jsonText))
                    Toast.makeText(context, "Copied config.json", Toast.LENGTH_SHORT).show()
                }) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Copy")
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfigJsonDialog = false }) {
                    Text("Close")
                }
            }
        )
    }
}

@Composable
private fun MusicSourcesTab(
    state: LibraryUiState,
    onPickLocalFolder: () -> Unit,
    onAddSource: () -> Unit,
    onToggleEnabled: (MusicSource, Boolean) -> Unit,
    onRescan: (MusicSource) -> Unit,
    onEdit: (MusicSource) -> Unit,
    onRemove: (MusicSource) -> Unit,
    onViewConfigJson: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "Configured Music Sources",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "Add local folders, SMB network shares, SSH/SFTP hosts, or WebDAV servers.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(
                    onClick = onPickLocalFolder,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                ) {
                    Icon(Icons.Filled.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Add Local", maxLines = 1, softWrap = false)
                }
                Button(
                    onClick = onAddSource,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .height(50.dp)
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Add Remote", maxLines = 1, softWrap = false)
                }
            }
        }

        if (state.config.sources.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "No music sources configured yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(20.dp)
                    )
                }
            }
        } else {
            items(state.config.sources, key = { it.id }) { source ->
                SourceCard(
                    source = source,
                    syncState = state.syncStates[source.id] ?: SourceSyncState.Idle,
                    onToggleEnabled = { onToggleEnabled(source, it) },
                    onRescan = { onRescan(source) },
                    onEdit = { onEdit(source) },
                    onRemove = { onRemove(source) }
                )
            }
        }

        item {
            Spacer(modifier = Modifier.height(4.dp))
            OutlinedButton(
                onClick = onViewConfigJson,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Inspect config.json")
            }
        }
    }
}

@Composable
private fun SourceCard(
    source: MusicSource,
    syncState: SourceSyncState,
    onToggleEnabled: (Boolean) -> Unit,
    onRescan: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = sourceTypeIcon(source.type),
                    contentDescription = null,
                    tint = if (source.isEnabled) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = source.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer)
                                .padding(horizontal = 6.dp, vertical = 1.dp)
                        ) {
                            Text(
                                text = source.type.shortLabel,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        if (source.recursive) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                            ) {
                                Text(
                                    text = "Recursive",
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    Text(
                        text = source.location,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = source.isEnabled,
                    onCheckedChange = onToggleEnabled
                )
            }

            when (syncState) {
                is SourceSyncState.Ready -> {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "${syncState.trackCount} audio ${if (syncState.trackCount == 1) "file" else "files"} indexed",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                is SourceSyncState.Scanning -> {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Scanning…",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                is SourceSyncState.Error -> {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = syncState.message,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                SourceSyncState.Idle -> Unit
            }

            Spacer(modifier = Modifier.height(6.dp))
            HorizontalDivider()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onRescan) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Rescan")
                }
                TextButton(onClick = onEdit) {
                    Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Edit")
                }
                TextButton(onClick = onRemove) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun PlaybackAndCacheTab(
    state: LibraryUiState,
    sleepTimerRemainingSeconds: Long?,
    configPath: String,
    onIncludeSubfoldersChanged: (Boolean) -> Unit,
    onAutoTrackAdvanceChanged: (Boolean) -> Unit,
    onOpenSleepTimer: () -> Unit,
    onCacheLimitChanged: (Int) -> Unit,
    onClearCache: () -> Unit,
    onViewConfigJson: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Playback & Browsing",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Auto-advance to next track",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "Automatically play the next track when the current one ends. When off, playback stops after each track.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = state.config.autoTrackAdvance,
                        onCheckedChange = onAutoTrackAdvanceChanged
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Include subfolders when viewing a folder",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "Recursively display and play audio inside nested subfolders.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = state.includeSubfolders,
                        onCheckedChange = onIncludeSubfoldersChanged
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Sleep timer (one-time)",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = if (sleepTimerRemainingSeconds != null) {
                                "Active — pausing playback in ${SleepTimerCalculator.formatCountdown(sleepTimerRemainingSeconds)}"
                            } else {
                                "Stop playback after a set duration, then automatically disable."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (sleepTimerRemainingSeconds != null) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    OutlinedButton(onClick = onOpenSleepTimer) {
                        Text(if (sleepTimerRemainingSeconds != null) "Manage" else "Set")
                    }
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Remote Playback Cache (SMB / SFTP / WebDAV)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(10.dp))

                var sliderCacheMB by remember(state.config.remoteCacheMaxMB) {
                    mutableIntStateOf(state.config.remoteCacheMaxMB.coerceIn(128, 4096))
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Maximum cache size", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "$sliderCacheMB MB",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Slider(
                    value = sliderCacheMB.toFloat(),
                    onValueChange = { raw ->
                        sliderCacheMB = ((raw / 128f).roundToInt() * 128).coerceIn(128, 4096)
                    },
                    onValueChangeFinished = {
                        onCacheLimitChanged(sliderCacheMB)
                    },
                    valueRange = 128f..4096f,
                    steps = 30
                )

                Spacer(modifier = Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Current usage: ${state.cacheSizeLabel}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(onClick = onClearCache) {
                        Text("Clear Cache")
                    }
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Configuration Storage",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = configPath,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(onClick = onViewConfigJson) {
                    Text("View / Copy config.json")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SourceEditorDialog(
    existingSource: MusicSource?,
    initialType: SourceType,
    pickedLocalTreeUri: String?,
    pickedSshKeyContent: String?,
    onRequestPickLocalFolder: () -> Unit,
    onRequestPickSshKey: () -> Unit,
    onClearPickedValues: () -> Unit,
    onSave: (MusicSource, String?, String?) -> Unit,
    onDismiss: () -> Unit
) {
    var type by remember(existingSource, initialType) {
        mutableStateOf(existingSource?.type ?: initialType)
    }
    var name by remember(existingSource) { mutableStateOf(existingSource?.name ?: "") }
    var location by remember(existingSource) { mutableStateOf(existingSource?.location ?: "") }
    var recursive by remember(existingSource) { mutableStateOf(existingSource?.recursive ?: true) }
    var isEnabled by remember(existingSource) { mutableStateOf(existingSource?.isEnabled ?: true) }
    var username by remember(existingSource) { mutableStateOf(existingSource?.username ?: "") }
    var password by remember(existingSource) { mutableStateOf("") }
    var passwordModified by remember(existingSource) { mutableStateOf(false) }
    var smbDomain by remember(existingSource) { mutableStateOf(existingSource?.smbDomain ?: "") }
    var sshPortText by remember(existingSource) {
        mutableStateOf(existingSource?.sshPort?.toString() ?: "22")
    }
    var sshPrivateKey by remember(existingSource) { mutableStateOf("") }
    var sshKeyModified by remember(existingSource) { mutableStateOf(false) }

    // Apply externally picked folder URI or SSH key content safely outside composition
    LaunchedEffect(pickedLocalTreeUri, pickedSshKeyContent) {
        var consumed = false
        if (pickedLocalTreeUri != null) {
            location = pickedLocalTreeUri
            if (name.isBlank()) {
                name = pickedLocalTreeUri.substringAfterLast("%2F").substringAfterLast('/')
                    .substringAfterLast(':').ifBlank { "Local Music" }
            }
            consumed = true
        }
        if (pickedSshKeyContent != null) {
            sshPrivateKey = pickedSshKeyContent
            sshKeyModified = true
            consumed = true
        }
        if (consumed) {
            onClearPickedValues()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (existingSource == null) "Add Music Source" else "Edit Music Source",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("Source Type", style = MaterialTheme.typography.labelMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    SourceType.entries.forEach { st ->
                        FilterChip(
                            selected = type == st,
                            onClick = { type = st },
                            label = { Text(st.shortLabel) }
                        )
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Display Name") },
                    placeholder = { Text("e.g. Home NAS Music") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = location,
                    onValueChange = { location = it },
                    label = {
                        Text(
                            when (type) {
                                SourceType.LOCAL -> "Folder Path or URI"
                                SourceType.SMB -> "SMB Share URL"
                                SourceType.SFTP -> "SFTP URL"
                                SourceType.WEBDAV -> "WebDAV URL"
                            }
                        )
                    },
                    placeholder = { Text(type.placeholderLocation) },
                    singleLine = true,
                    trailingIcon = if (type == SourceType.LOCAL) {
                        {
                            IconButton(onClick = onRequestPickLocalFolder) {
                                Icon(Icons.Filled.FolderOpen, contentDescription = "Pick folder")
                            }
                        }
                    } else null,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Scan subfolders recursively",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(checked = recursive, onCheckedChange = { recursive = it })
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Enabled",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(checked = isEnabled, onCheckedChange = { isEnabled = it })
                }

                if (type != SourceType.LOCAL) {
                    HorizontalDivider()
                    Text(
                        text = "Remote Authentication (Encrypted in Android Keystore)",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )

                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("Username (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            passwordModified = true
                        },
                        label = {
                            Text(
                                when {
                                    type == SourceType.SFTP && existingSource == null -> "Password or Key Passphrase (optional)"
                                    existingSource == null -> "Password (optional)"
                                    else -> "Leave blank to keep saved password"
                                }
                            )
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth()
                    )

                    if (type == SourceType.SMB) {
                        OutlinedTextField(
                            value = smbDomain,
                            onValueChange = { smbDomain = it },
                            label = { Text("SMB Domain / Workgroup (optional)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "Connects over SMB2/SMB3 (e.g. smb://192.168.1.10/Music). Leave username blank for guest access.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (type == SourceType.SFTP) {
                        OutlinedTextField(
                            value = sshPortText,
                            onValueChange = { sshPortText = it.filter { ch -> ch.isDigit() } },
                            label = { Text("SSH Port") },
                            placeholder = { Text("22") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedTextField(
                            value = sshPrivateKey,
                            onValueChange = {
                                sshPrivateKey = it
                                sshKeyModified = true
                            },
                            label = {
                                Text(
                                    if (existingSource == null) "SSH Private Key PEM (optional)"
                                    else "SSH Private Key (leave blank to keep)"
                                )
                            },
                            maxLines = 4,
                            trailingIcon = {
                                IconButton(onClick = onRequestPickSshKey) {
                                    Icon(Icons.Filled.Key, contentDescription = "Import SSH key file")
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "Supports password or OpenSSH/PEM private key authentication (ed25519, RSA, ECDSA).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    if (type == SourceType.WEBDAV) {
                        Text(
                            text = "Supports Nextcloud, OwnCloud, Synology, and Apache/Nginx WebDAV over HTTP or HTTPS.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = location.trim().isNotEmpty(),
                onClick = {
                    val trimmedLoc = location.trim()
                    val derivedName = name.trim().ifEmpty {
                        try {
                            URI(trimmedLoc.replace(" ", "%20")).path
                                ?.trimEnd('/')
                                ?.substringAfterLast('/')
                                ?.takeIf { it.isNotBlank() }
                        } catch (_: Exception) {
                            null
                        } ?: trimmedLoc.trimEnd('/').substringAfterLast('/').ifEmpty { type.shortLabel }
                    }

                    val source = MusicSource(
                        id = existingSource?.id ?: java.util.UUID.randomUUID().toString(),
                        name = derivedName,
                        type = type,
                        location = trimmedLoc,
                        recursive = recursive,
                        isEnabled = isEnabled,
                        username = username.trim().ifEmpty { null },
                        smbDomain = if (type == SourceType.SMB) smbDomain.trim().ifEmpty { null } else null,
                        sshPort = if (type == SourceType.SFTP) sshPortText.trim().toIntOrNull() else null
                    )

                    val pwdToSave = if (existingSource == null) {
                        password.ifEmpty { null }
                    } else {
                        if (passwordModified) password else null
                    }
                    val keyToSave = if (type == SourceType.SFTP) {
                        if (existingSource == null) sshPrivateKey.trim().ifEmpty { null }
                        else if (sshKeyModified) sshPrivateKey.trim() else null
                    } else null

                    onSave(source, pwdToSave, keyToSave)
                }
            ) {
                Text(if (existingSource == null) "Add Source" else "Save Changes")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
