package com.novogence.novotunes.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.novogence.novotunes.data.models.FolderNode
import com.novogence.novotunes.data.models.MusicSource
import com.novogence.novotunes.data.models.SourceType
import com.novogence.novotunes.ui.components.AppBrandIcon
import com.novogence.novotunes.viewmodel.LibraryUiState
import com.novogence.novotunes.viewmodel.SidebarSelection
import com.novogence.novotunes.viewmodel.SourceSyncState

fun sourceTypeIcon(type: SourceType): ImageVector = when (type) {
    SourceType.LOCAL -> Icons.Filled.Folder
    SourceType.SMB -> Icons.Filled.Dns
    SourceType.SFTP -> Icons.Filled.Terminal
    SourceType.WEBDAV -> Icons.Filled.Language
}

private data class FlattenedFolderItem(
    val node: FolderNode,
    val source: MusicSource,
    val depth: Int,
    val isSourceRoot: Boolean
)

@Composable
fun FolderDrawerSheet(
    state: LibraryUiState,
    onSelectAllMusic: () -> Unit,
    onSelectFolder: (String) -> Unit,
    onPlayFolder: (FolderNode, Boolean) -> Unit,
    onRescanSource: (MusicSource) -> Unit,
    onRescanAll: () -> Unit,
    onAddLocalFolder: () -> Unit,
    onAddRemoteSource: () -> Unit,
    onOpenSettings: () -> Unit
) {
    // Track collapsed nodes (default expanded so hierarchy is immediately visible, matching macOS)
    val collapsedNodes = remember { mutableStateMapOf<String, Boolean>() }

    val flattenedItems = remember(state.enabledSources, state.sourceTrees, collapsedNodes.toMap()) {
        val list = mutableListOf<FlattenedFolderItem>()
        fun appendNode(node: FolderNode, source: MusicSource, depth: Int, isRoot: Boolean) {
            list.add(FlattenedFolderItem(node, source, depth, isRoot))
            val isCollapsed = collapsedNodes[node.id] == true
            if (!isCollapsed) {
                for (child in node.subfolders) {
                    appendNode(child, source, depth + 1, isRoot = false)
                }
            }
        }
        for (source in state.enabledSources) {
            val tree = state.sourceTrees[source.id]
            if (tree != null) {
                appendNode(tree, source, depth = 0, isRoot = true)
            }
        }
        list
    }

    ModalDrawerSheet(
        modifier = Modifier.width(320.dp)
    ) {
        Column(modifier = Modifier.fillMaxHeight()) {
            // Drawer Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AppBrandIcon(size = 38.dp, cornerRadius = 10.dp)
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "NovoTunes",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${state.allTracks.size} ${if (state.allTracks.size == 1) "track" else "tracks"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onRescanAll,
                    enabled = !state.isScanningAny
                ) {
                    if (state.isScanningAny) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.Refresh, contentDescription = "Rescan all folders")
                    }
                }
            }

            HorizontalDivider()

            // Scrollable Folder Hierarchy
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
            ) {
                item(key = "header_library") {
                    Text(
                        text = "LIBRARY",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                }

                item(key = "all_music") {
                    val isSelected = state.selection is SidebarSelection.AllTracks
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 2.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (isSelected) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.surface.copy(alpha = 0f)
                            )
                            .clickable(onClick = onSelectAllMusic)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = null,
                            tint = if (isSelected) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = "All Music",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${state.allTracks.size}",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                item(key = "header_folders") {
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "MUSIC FOLDERS",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                }

                if (state.enabledSources.isEmpty()) {
                    item(key = "empty_sources") {
                        Text(
                            text = "No folders configured yet.\nAdd a local or remote folder below.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                } else {
                    // Pending / errored sources that don't have a scanned tree yet
                    val unbuiltSources = state.enabledSources.filter { state.sourceTrees[it.id] == null }
                    items(unbuiltSources, key = { "unbuilt_${it.id}" }) { source ->
                        val syncState = state.syncStates[source.id] ?: SourceSyncState.Idle
                        UnbuiltSourceRow(
                            source = source,
                            syncState = syncState,
                            onRescan = { onRescanSource(source) }
                        )
                    }

                    // Flattened hierarchical folder tree rows
                    items(flattenedItems, key = { it.node.id }) { item ->
                        val isSelected = (state.selection as? SidebarSelection.Folder)?.nodeId == item.node.id
                        val isCollapsed = collapsedNodes[item.node.id] == true
                        val syncState = if (item.isSourceRoot) {
                            state.syncStates[item.source.id] ?: SourceSyncState.Idle
                        } else {
                            SourceSyncState.Idle
                        }

                        FolderTreeRow(
                            node = item.node,
                            source = item.source,
                            depth = item.depth,
                            isSourceRoot = item.isSourceRoot,
                            isSelected = isSelected,
                            isCollapsed = isCollapsed,
                            syncState = syncState,
                            onToggleExpand = {
                                collapsedNodes[item.node.id] = !isCollapsed
                            },
                            onSelect = { onSelectFolder(item.node.id) },
                            onPlayRecursive = { onPlayFolder(item.node, true) },
                            onPlayDirect = { onPlayFolder(item.node, false) },
                            onRescan = { onRescanSource(item.source) }
                        )
                    }
                }
            }

            HorizontalDivider()

            // Drawer Bottom Actions
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FilledTonalButton(
                        onClick = onAddLocalFolder,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            Icons.Filled.CreateNewFolder,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Local", maxLines = 1)
                    }

                    OutlinedButton(
                        onClick = onAddRemoteSource,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            Icons.Filled.CloudQueue,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Remote", maxLines = 1)
                    }
                }

                OutlinedButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        Icons.Filled.Settings,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Configure Sources & Settings")
                }
            }
        }
    }
}

@Composable
private fun UnbuiltSourceRow(
    source: MusicSource,
    syncState: SourceSyncState,
    onRescan: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onRescan)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = sourceTypeIcon(source.type),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = source.name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            when (syncState) {
                is SourceSyncState.Scanning -> Text(
                    text = "Scanning…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                is SourceSyncState.Error -> Text(
                    text = syncState.message,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                else -> Text(
                    text = "${source.type.shortLabel} • Tap to scan",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (syncState is SourceSyncState.Scanning) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
        }
    }
}

@Composable
private fun FolderTreeRow(
    node: FolderNode,
    source: MusicSource,
    depth: Int,
    isSourceRoot: Boolean,
    isSelected: Boolean,
    isCollapsed: Boolean,
    syncState: SourceSyncState,
    onToggleExpand: () -> Unit,
    onSelect: () -> Unit,
    onPlayRecursive: () -> Unit,
    onPlayDirect: () -> Unit,
    onRescan: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val indentDp = (depth.coerceAtMost(5) * 14).dp

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(
                if (isSelected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surface.copy(alpha = 0f)
            )
            .clickable(onClick = onSelect)
            .padding(start = 4.dp + indentDp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (node.subfolders.isNotEmpty()) {
            IconButton(
                onClick = onToggleExpand,
                modifier = Modifier.size(26.dp)
            ) {
                Icon(
                    imageVector = if (isCollapsed) Icons.AutoMirrored.Filled.KeyboardArrowRight
                    else Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (isCollapsed) "Expand" else "Collapse",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
        } else {
            Spacer(modifier = Modifier.width(26.dp))
        }

        Icon(
            imageVector = if (isSourceRoot) sourceTypeIcon(source.type)
            else if (isSelected) Icons.Filled.FolderOpen else Icons.Filled.Folder,
            contentDescription = null,
            tint = when {
                isSelected -> MaterialTheme.colorScheme.primary
                isSourceRoot -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.size(18.dp)
        )

        Spacer(modifier = Modifier.width(8.dp))

        Text(
            text = node.name,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (isSourceRoot || isSelected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
            else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )

        if (isSourceRoot && syncState is SourceSyncState.Scanning) {
            CircularProgressIndicator(
                modifier = Modifier
                    .padding(end = 4.dp)
                    .size(14.dp),
                strokeWidth = 2.dp
            )
        } else if (isSourceRoot && syncState is SourceSyncState.Error) {
            Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = syncState.message,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(end = 4.dp)
                    .size(15.dp)
            )
        }

        if (isSourceRoot && source.type != SourceType.LOCAL) {
            Box(
                modifier = Modifier
                    .padding(end = 4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                    .padding(horizontal = 5.dp, vertical = 1.dp)
            ) {
                Text(
                    text = source.type.shortLabel,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        Text(
            text = "${node.totalTrackCount}",
            style = MaterialTheme.typography.labelSmall,
            color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(end = 2.dp)
        )

        Box {
            IconButton(
                onClick = { menuExpanded = true },
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = "Folder actions",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false }
            ) {
                DropdownMenuItem(
                    text = { Text("Play Folder (Include Subfolders)") },
                    enabled = node.totalTrackCount > 0,
                    onClick = {
                        menuExpanded = false
                        onPlayRecursive()
                    }
                )
                DropdownMenuItem(
                    text = { Text("Play This Folder Only") },
                    enabled = node.directTrackCount > 0,
                    onClick = {
                        menuExpanded = false
                        onPlayDirect()
                    }
                )
                if (isSourceRoot) {
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = { Text("Rescan ${source.name}") },
                        onClick = {
                            menuExpanded = false
                            onRescan()
                        }
                    )
                }
            }
        }
    }
}
