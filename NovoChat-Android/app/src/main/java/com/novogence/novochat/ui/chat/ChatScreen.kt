package com.novogence.novochat.ui.chat

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.novogence.novochat.data.models.ChatAttachment
import com.novogence.novochat.ui.components.AppBrandIcon
import com.novogence.novochat.viewmodel.AppUiState
import com.novogence.novochat.viewmodel.AppViewModel
import com.novogence.novochat.viewmodel.PendingApprovalPrompt
import com.novogence.novochat.viewmodel.SettingsTab
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun ChatScreen(
    viewModel: AppViewModel,
    state: AppUiState
) {
    val context = LocalContext.current
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var showModelPicker by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var showToolsSheet by remember { mutableStateOf(false) }
    var showSkillsSheet by remember { mutableStateOf(false) }
    var previewAttachment by remember { mutableStateOf<ChatAttachment?>(null) }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.attachUris(uris)
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 5)
    ) { uris ->
        if (uris.isNotEmpty()) viewModel.attachUris(uris)
    }

    LaunchedEffect(state.statusToast) {
        val toast = state.statusToast
        if (toast != null) {
            snackbarHostState.showSnackbar(toast)
        }
    }

    fun shareExport(asJson: Boolean) {
        runCatching {
            val (filename, content) = viewModel.buildExportContent(asJson)
            val exportsDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val outFile = File(exportsDir, filename)
            outFile.writeText(content, Charsets.UTF_8)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = if (asJson) "application/json" else "text/markdown"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, filename)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Export $filename"))
        }.onFailure { err ->
            viewModel.showToast("Export failed: ${err.localizedMessage}")
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            SidebarDrawer(
                viewModel = viewModel,
                state = state,
                onCloseDrawer = { scope.launch { drawerState.close() } }
            )
        }
    ) {
        Scaffold(
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                ChatTopBar(
                    state = state,
                    onOpenDrawer = { scope.launch { drawerState.open() } },
                    onOpenModelPicker = { showModelPicker = true },
                    onOpenSaveChat = { showSaveDialog = true },
                    onExportMarkdown = { shareExport(asJson = false) },
                    onExportJson = { shareExport(asJson = true) },
                    onOpenTools = { showToolsSheet = true },
                    onOpenSettings = { viewModel.openSettings(SettingsTab.CONNECTIONS) }
                )
            },
            bottomBar = {
                Column {
                    state.pendingApproval?.let { approval ->
                        ApprovalBanner(
                            approval = approval,
                            onApprove = { viewModel.resolveToolApproval(true) },
                            onDecline = { viewModel.resolveToolApproval(false) }
                        )
                    }
                    ComposerBar(
                        viewModel = viewModel,
                        state = state,
                        onPickFiles = { filePickerLauncher.launch(arrayOf("*/*")) },
                        onPickPhotos = {
                            photoPickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        onOpenSkillsSheet = { showSkillsSheet = true },
                        onPreviewAttachment = { previewAttachment = it }
                    )
                }
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                // Error Banner
                state.errorBanner?.let { error ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.errorContainer)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { viewModel.dismissError() },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Dismiss error",
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    HorizontalDivider()
                }

                // Messages or Welcome Screen
                if (state.currentConversation.messages.isEmpty()) {
                    WelcomeView(
                        state = state,
                        onConfigureServer = { viewModel.openSettings(SettingsTab.CONNECTIONS) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    )
                } else {
                    val listState = rememberLazyListState()
                    val messages = state.currentConversation.messages

                    LaunchedEffect(messages.size, messages.lastOrNull()?.content?.length) {
                        if (messages.isNotEmpty()) {
                            listState.animateScrollToItem(messages.lastIndex)
                        }
                    }

                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        itemsIndexed(messages, key = { _, msg -> msg.id }) { index, message ->
                            val isLastAssistant = message.role == com.novogence.novochat.data.models.MessageRole.assistant &&
                                index == messages.lastIndex
                            MessageBubble(
                                message = message,
                                isLastAssistant = isLastAssistant,
                                onRegenerate = { viewModel.regenerateLastResponse() },
                                onPreviewAttachment = { previewAttachment = it }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showModelPicker) {
        ModelPickerBottomSheet(
            viewModel = viewModel,
            state = state,
            onDismiss = { showModelPicker = false }
        )
    }

    if (showSaveDialog) {
        SaveChatDialog(
            viewModel = viewModel,
            state = state,
            onDismiss = { showSaveDialog = false }
        )
    }

    if (showToolsSheet) {
        ToolsQuickBottomSheet(
            viewModel = viewModel,
            state = state,
            onDismiss = { showToolsSheet = false }
        )
    }

    if (showSkillsSheet) {
        SkillsQuickBottomSheet(
            viewModel = viewModel,
            state = state,
            onDismiss = { showSkillsSheet = false }
        )
    }

    previewAttachment?.let { att ->
        AttachmentPreviewDialog(
            attachment = att,
            onDismiss = { previewAttachment = null }
        )
    }
}

@Composable
private fun WelcomeView(
    state: AppUiState,
    onConfigureServer: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        AppBrandIcon(size = 64.dp, cornerRadius = 16.dp)

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "Welcome to NovoChat",
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
            )
            Text(
                text = "Temporary Mode is active — conversations are not saved until you tap Save Chat.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }

        if (state.selectedModelID.isBlank()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFFF59E0B).copy(alpha = 0.12f))
                    .border(1.dp, Color(0xFFF59E0B).copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Dns, contentDescription = null, tint = Color(0xFFD97706))
                    Text(
                        text = "Connect your remote LM Studio or OpenAI-compatible server to start chatting.",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Button(onClick = onConfigureServer, modifier = Modifier.fillMaxWidth()) {
                    Text("Configure Server")
                }
            }
        }

        // 6 Feature Cards in an equal-height 2-column grid (matching macOS NovoChat's 6 welcome cards!)
        EqualHeightTwoColumnGrid(
            horizontalSpacing = 10.dp,
            verticalSpacing = 10.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            FeatureCard(
                icon = Icons.Default.Description,
                color = Color(0xFF2563EB),
                title = "Local Docs & Vision",
                subtitle = "Attach PDFs, DOCX, XLSX, CSV, code, or photos"
            )
            FeatureCard(
                icon = Icons.Default.Public,
                color = Color(0xFF0D9488),
                title = "DuckDuckGo Search",
                subtitle = "Built-in local web search with zero API keys"
            )
            FeatureCard(
                icon = Icons.Default.Extension,
                color = Color(0xFF7C3AED),
                title = "MCP Servers",
                subtitle = "Connect remote HTTP/SSE or local MCP tools"
            )
            FeatureCard(
                icon = Icons.Default.AutoAwesome,
                color = Color(0xFF4F46E5),
                title = "Markdown Skills",
                subtitle = "Load .md skill files or invoke inline with /skill"
            )
            FeatureCard(
                icon = Icons.Default.VisibilityOff,
                color = Color(0xFFD97706),
                title = "Private Chats",
                subtitle = "Temporary by default; save locally only when you choose"
            )
            FeatureCard(
                icon = Icons.Default.Dns,
                color = Color(0xFF16A34A),
                title = "Connect to Local LLM",
                subtitle = "Chat with LM Studio or any OpenAI-compatible API"
            )
        }
    }
}

@Composable
private fun EqualHeightTwoColumnGrid(
    horizontalSpacing: Dp,
    verticalSpacing: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Layout(
        content = content,
        modifier = modifier
    ) { measurables, constraints ->
        val hSpacePx = horizontalSpacing.roundToPx()
        val vSpacePx = verticalSpacing.roundToPx()
        val colWidth = ((constraints.maxWidth - hSpacePx) / 2).coerceAtLeast(0)
        val uniformHeight = measurables.maxOfOrNull { it.maxIntrinsicHeight(colWidth) } ?: 0
        val childConstraints = Constraints.fixed(width = colWidth, height = uniformHeight)
        val placeables = measurables.map { it.measure(childConstraints) }

        val rowCount = (placeables.size + 1) / 2
        val totalHeight = if (rowCount == 0) 0 else rowCount * uniformHeight + (rowCount - 1) * vSpacePx

        layout(constraints.maxWidth, totalHeight) {
            placeables.forEachIndexed { index, placeable ->
                val row = index / 2
                val col = index % 2
                val x = col * (colWidth + hSpacePx)
                val y = row * (uniformHeight + vSpacePx)
                placeable.placeRelative(x, y)
            }
        }
    }
}

@Composable
private fun FeatureCard(
    icon: ImageVector,
    color: Color,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(22.dp)
        )
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ApprovalBanner(
    approval: PendingApprovalPrompt,
    onApprove: () -> Unit,
    onDecline: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFFF59E0B).copy(alpha = 0.14f))
            .border(1.dp, Color(0xFFF59E0B).copy(alpha = 0.4f), RoundedCornerShape(12.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Default.PanTool, contentDescription = null, tint = Color(0xFFD97706))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Approve MCP Tool Execution?",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                )
                Text(
                    text = "${approval.request.serverName} → ${approval.request.toolDisplayName}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Text(
            text = approval.request.argumentsJSON,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surface)
                .padding(8.dp)
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            OutlinedButton(onClick = onDecline) {
                Text("Decline")
            }
            Spacer(modifier = Modifier.width(8.dp))
            Button(onClick = onApprove) {
                Text("Approve & Run")
            }
        }
    }
}
