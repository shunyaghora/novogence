package com.novogence.lmstudioclient.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Eject
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.novogence.lmstudioclient.api.LmStudioModel
import com.novogence.lmstudioclient.ui.ActiveOperation
import com.novogence.lmstudioclient.ui.LmStudioUiState
import com.novogence.lmstudioclient.ui.theme.DefaultStarGold
import com.novogence.lmstudioclient.ui.theme.StatusLoadedGreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    uiState: LmStudioUiState,
    onSelectModel: (String) -> Unit,
    onLoadSelectedModel: () -> Unit,
    onUnloadCurrentModel: () -> Unit,
    onSetSelectedAsDefault: () -> Unit,
    onLoadDefaultModel: () -> Unit,
    onToggleUnloadPrevious: (Boolean) -> Unit,
    onRefreshClick: () -> Unit,
    onOpenSettingsClick: () -> Unit,
    onSnackbarShown: () -> Unit
) {
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.snackbarMessage) {
        val message = uiState.snackbarMessage
        if (message != null) {
            snackbarHostState.showSnackbar(message)
            onSnackbarShown()
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "LM Studio Client",
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (uiState.config.baseUrl.isNotBlank()) {
                            Text(
                                text = uiState.config.baseUrl,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    ConnectionStatusBadge(isConnected = uiState.isConnected)
                    IconButton(
                        onClick = onRefreshClick,
                        enabled = !uiState.isBusy && uiState.config.isConfigured
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh models"
                        )
                    }
                    IconButton(onClick = onOpenSettingsClick) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "Server settings"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (uiState.isBusy) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (uiState.errorMessage != null) {
                ErrorBannerCard(
                    message = uiState.errorMessage,
                    onOpenSettingsClick = onOpenSettingsClick,
                    onRetryClick = onRefreshClick
                )
            }

            // 1. Currently Loaded Model Card + Unload Button
            ActiveLoadedModelCard(
                loadedModel = uiState.activeLoadedModel,
                isUnloading = uiState.activeOperation == ActiveOperation.UNLOADING_MODEL,
                isBusy = uiState.isBusy,
                onUnloadClick = onUnloadCurrentModel
            )

            // 2. Default Model Quick Card (when a default model is saved)
            if (uiState.defaultModel != null) {
                DefaultModelCard(
                    defaultModel = uiState.defaultModel!!,
                    isBusy = uiState.isBusy,
                    onLoadDefaultClick = onLoadDefaultModel
                )
            }

            // 3. Model Selection Dropdown + Load / Set Default Controls
            ModelControlCard(
                uiState = uiState,
                onSelectModel = onSelectModel,
                onLoadSelectedModel = onLoadSelectedModel,
                onSetSelectedAsDefault = onSetSelectedAsDefault,
                onToggleUnloadPrevious = onToggleUnloadPrevious
            )

            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

@Composable
private fun ConnectionStatusBadge(isConnected: Boolean) {
    val tint = if (isConnected) StatusLoadedGreen else MaterialTheme.colorScheme.outline
    Surface(
        color = tint.copy(alpha = 0.14f),
        shape = RoundedCornerShape(50),
        modifier = Modifier.padding(end = 4.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = if (isConnected) Icons.Rounded.CloudDone else Icons.Rounded.CloudOff,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = if (isConnected) "Online" else "Offline",
                style = MaterialTheme.typography.labelSmall,
                color = tint,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActiveLoadedModelCard(
    loadedModel: LmStudioModel?,
    isUnloading: Boolean,
    isBusy: Boolean,
    onUnloadClick: () -> Unit
) {
    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = if (loadedModel != null) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
            }
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Memory,
                        contentDescription = null,
                        tint = if (loadedModel != null) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Text(
                        text = "ACTIVE MODEL",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (loadedModel != null) {
                        StatusLoadedGreen.copy(alpha = 0.16f)
                    } else {
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.15f)
                    }
                ) {
                    Text(
                        text = if (loadedModel != null) "LOADED" else "IDLE",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = if (loadedModel != null) {
                            StatusLoadedGreen
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (loadedModel != null) {
                Text(
                    text = loadedModel.displayName,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = loadedModel.key,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                val chips = buildList {
                    loadedModel.paramsString?.let { add(it) }
                    loadedModel.quantizationName?.let { add(it) }
                    if (loadedModel.formattedSize.isNotBlank()) add(loadedModel.formattedSize)
                    loadedModel.loadedInstances.firstOrNull()?.contextLength?.let {
                        add("${it} ctx")
                    }
                }

                if (chips.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        chips.forEach { label ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f)
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(18.dp))

                FilledTonalButton(
                    onClick = onUnloadClick,
                    enabled = !isBusy,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (isUnloading) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Unloading Model…")
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Eject,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Unload Current Model")
                    }
                }
            } else {
                Text(
                    text = "No model currently loaded",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Select a model below and tap Load Model to spin it up on your LM Studio server.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun DefaultModelCard(
    defaultModel: LmStudioModel,
    isBusy: Boolean,
    onLoadDefaultClick: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Star,
                    contentDescription = null,
                    tint = DefaultStarGold,
                    modifier = Modifier.size(24.dp)
                )
                Column {
                    Text(
                        text = "DEFAULT MODEL",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = defaultModel.displayName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (!defaultModel.isLoaded) {
                Spacer(modifier = Modifier.width(8.dp))
                AssistChip(
                    onClick = onLoadDefaultClick,
                    enabled = !isBusy,
                    label = { Text("Load Default") },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ModelControlCard(
    uiState: LmStudioUiState,
    onSelectModel: (String) -> Unit,
    onLoadSelectedModel: () -> Unit,
    onSetSelectedAsDefault: () -> Unit,
    onToggleUnloadPrevious: (Boolean) -> Unit
) {
    var dropdownExpanded by remember { mutableStateOf(false) }
    val selectedModel = uiState.selectedModel
    val isSelectedDefault = selectedModel != null &&
        selectedModel.key == uiState.config.defaultModelKey
    val isSelectedLoaded = selectedModel?.isLoaded == true

    ElevatedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Available Models",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )

            ExposedDropdownMenuBox(
                expanded = dropdownExpanded,
                onExpandedChange = {
                    if (uiState.models.isNotEmpty() && !uiState.isBusy) {
                        dropdownExpanded = !dropdownExpanded
                    }
                }
            ) {
                OutlinedTextField(
                    value = selectedModel?.displayName ?: if (uiState.models.isEmpty()) {
                        "No models available"
                    } else {
                        "Select a model"
                    },
                    onValueChange = {},
                    readOnly = true,
                    enabled = uiState.models.isNotEmpty() && !uiState.isBusy,
                    label = { Text("Model") },
                    supportingText = selectedModel?.metadataSummary?.takeIf { it.isNotBlank() }?.let {
                        { Text(it) }
                    },
                    trailingIcon = {
                        ExposedDropdownMenuDefaults.TrailingIcon(expanded = dropdownExpanded)
                    },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                )

                ExposedDropdownMenu(
                    expanded = dropdownExpanded,
                    onDismissRequest = { dropdownExpanded = false }
                ) {
                    uiState.models.forEach { model ->
                        val isDefault = model.key == uiState.config.defaultModelKey
                        DropdownMenuItem(
                            text = {
                                Column {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = model.displayName,
                                            fontWeight = if (model.isLoaded) {
                                                FontWeight.SemiBold
                                            } else {
                                                FontWeight.Normal
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (model.isLoaded) {
                                            Icon(
                                                imageVector = Icons.Rounded.CheckCircle,
                                                contentDescription = "Loaded",
                                                tint = StatusLoadedGreen,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                        if (isDefault) {
                                            Icon(
                                                imageVector = Icons.Rounded.Star,
                                                contentDescription = "Default",
                                                tint = DefaultStarGold,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                    if (model.metadataSummary.isNotBlank()) {
                                        Text(
                                            text = model.metadataSummary,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            },
                            onClick = {
                                onSelectModel(model.key)
                                dropdownExpanded = false
                            }
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(
                    onClick = onLoadSelectedModel,
                    enabled = selectedModel != null && !isSelectedLoaded && !uiState.isBusy,
                    modifier = Modifier.weight(1f)
                ) {
                    if (uiState.activeOperation == ActiveOperation.LOADING_MODEL) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Loading…")
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(if (isSelectedLoaded) "Model Loaded" else "Load Model")
                    }
                }

                OutlinedButton(
                    onClick = onSetSelectedAsDefault,
                    enabled = selectedModel != null && !isSelectedDefault && !uiState.isBusy,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = if (isSelectedDefault) {
                            Icons.Rounded.Star
                        } else {
                            Icons.Rounded.StarBorder
                        },
                        contentDescription = null,
                        tint = if (isSelectedDefault) DefaultStarGold else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (isSelectedDefault) "Default Model" else "Set Default")
                }
            }

            HorizontalDivider()

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Auto-unload previous model",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "Frees VRAM before loading a newly selected model",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = uiState.config.unloadPreviousOnLoad,
                    onCheckedChange = onToggleUnloadPrevious,
                    enabled = !uiState.isBusy
                )
            }
        }
    }
}

@Composable
private fun ErrorBannerCard(
    message: String,
    onOpenSettingsClick: () -> Unit,
    onRetryClick: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onRetryClick) {
                    Text("Retry")
                }
                OutlinedButton(onClick = onOpenSettingsClick) {
                    Text("Server Settings")
                }
            }
        }
    }
}
