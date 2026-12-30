package com.novogence.novobot.ui.chat

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PanTool
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.novogence.novobot.data.models.ChatAttachment
import com.novogence.novobot.data.models.ChatMessage
import com.novogence.novobot.data.models.SavedAutomation
import com.novogence.novobot.ui.components.AppBrandIcon
import com.novogence.novobot.ui.components.BottomAlertDialog
import com.novogence.novobot.ui.components.LinkUtils
import com.novogence.novobot.viewmodel.AppUiState
import com.novogence.novobot.viewmodel.AppViewModel
import com.novogence.novobot.viewmodel.HandsFreePhase
import com.novogence.novobot.viewmodel.PendingApprovalPrompt
import com.novogence.novobot.viewmodel.SettingsTab
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun ChatScreen(
    viewModel: AppViewModel,
    state: AppUiState,
    assistLaunchTrigger: Int = 0,
    scheduledAutomationTrigger: Pair<Long, String>? = null
) {
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val windowInfo = LocalWindowInfo.current
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val listState = rememberLazyListState()
    val composerFocusRequester = remember { FocusRequester() }
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var showModelPicker by remember { mutableStateOf(false) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var showToolsSheet by remember { mutableStateOf(false) }
    var showSkillsSheet by remember { mutableStateOf(false) }
    var showAutomationsSheet by remember { mutableStateOf(false) }
    var showA2ASheet by remember { mutableStateOf(false) }
    var saveAutomationMessage by remember { mutableStateOf<ChatMessage?>(null) }
    var renamingAutomation by remember { mutableStateOf<SavedAutomation?>(null) }
    var renameAutomationDraft by remember { mutableStateOf("") }
    var schedulingAutomation by remember { mutableStateOf<SavedAutomation?>(null) }
    var deletingAutomation by remember { mutableStateOf<SavedAutomation?>(null) }
    var previewAttachment by remember { mutableStateOf<ChatAttachment?>(null) }
    var pendingVoiceAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var wasGenerating by remember { mutableStateOf(state.isGenerating) }
    var pendingScrollAndFocus by remember { mutableStateOf(false) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val action = pendingVoiceAction
        pendingVoiceAction = null
        if (granted) {
            action?.invoke()
        } else {
            viewModel.showToast("Microphone permission is required for voice input")
        }
    }

    fun runWithMicPermission(action: () -> Unit) {
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            action()
        } else {
            pendingVoiceAction = action
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    LaunchedEffect(assistLaunchTrigger) {
        if (assistLaunchTrigger > 0) {
            runWithMicPermission { viewModel.startHandsFreeMode() }
        }
    }

    // Detect when streaming finishes (normal chat or phone-use) or returning from automation.
    LaunchedEffect(state.isGenerating) {
        if (wasGenerating && !state.isGenerating) {
            pendingScrollAndFocus = true
        }
        wasGenerating = state.isGenerating
    }

    LaunchedEffect(state.returnToChatEventCount) {
        if (state.returnToChatEventCount > 0) {
            pendingScrollAndFocus = true
        }
    }

    // Wait until the NovoBot window actually has focus so cursor focus & IME show reliably.
    LaunchedEffect(pendingScrollAndFocus, windowInfo.isWindowFocused, state.currentConversation.messages.size) {
        if (pendingScrollAndFocus && windowInfo.isWindowFocused) {
            delay(120)
            val msgCount = state.currentConversation.messages.size
            if (msgCount > 0) {
                // Index `msgCount` is the bottom anchor item, ensuring the very end of a tall message is visible.
                listState.animateScrollToItem(msgCount)
            }
            delay(60)
            runCatching { composerFocusRequester.requestFocus() }
            runCatching { keyboardController?.show() }
            pendingScrollAndFocus = false
        }
    }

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
                    if (state.handsFreePhase != HandsFreePhase.OFF) {
                        HandsFreeVoiceBar(
                            phase = state.handsFreePhase,
                            partialText = state.voicePartialText,
                            onToggleMute = { viewModel.toggleHandsFreeMute() },
                            onInterruptSpeak = { viewModel.interruptSpeechAndListen() },
                            onStop = { viewModel.stopHandsFreeMode() }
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
                        onOpenAutomationsSheet = { showAutomationsSheet = true },
                        onOpenA2ASheet = { showA2ASheet = true },
                        onVoiceInputClick = {
                            runWithMicPermission { viewModel.startSingleVoiceInput() }
                        },
                        onHandsFreeClick = {
                            if (state.handsFreePhase != HandsFreePhase.OFF) {
                                viewModel.stopHandsFreeMode()
                            } else {
                                runWithMicPermission { viewModel.startHandsFreeMode() }
                            }
                        },
                        onPreviewAttachment = { previewAttachment = it },
                        focusRequester = composerFocusRequester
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
                val doubleTapNewChatModifier = if (state.config.doubleTapNewChatEnabled) {
                    Modifier.pointerInput(true) {
                        detectTapGestures(
                            onDoubleTap = {
                                viewModel.startNewTemporaryChat()
                                viewModel.showToast("Started new temporary chat")
                            }
                        )
                    }
                } else {
                    Modifier
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .then(doubleTapNewChatModifier)
                ) {
                    if (state.currentConversation.messages.isEmpty()) {
                        WelcomeView(
                            state = state,
                            onConfigureServer = { viewModel.openSettings(SettingsTab.CONNECTIONS) },
                            onRunAutomation = { viewModel.runSavedAutomation(it) },
                            onScheduleAutomation = { schedulingAutomation = it },
                            onRenameAutomation = {
                                renameAutomationDraft = it.name
                                renamingAutomation = it
                            },
                            onDeleteAutomation = { deletingAutomation = it },
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        val messages = state.currentConversation.messages

                        LaunchedEffect(messages.size, messages.lastOrNull()?.content?.length, messages.lastOrNull()?.isStreaming) {
                            if (messages.isNotEmpty()) {
                                listState.animateScrollToItem(messages.size)
                            }
                        }

                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 16.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            itemsIndexed(messages, key = { _, msg -> msg.id }) { index, message ->
                                val isAssistant = message.role == com.novogence.novobot.data.models.MessageRole.assistant
                                val isLastAssistant = isAssistant && index == messages.lastIndex
                                MessageBubble(
                                    message = message,
                                    isLastAssistant = isLastAssistant,
                                    isSpeaking = state.isSpeakingTTS,
                                    onSpeak = { text -> viewModel.speakMessage(text) },
                                    onStopSpeaking = { viewModel.stopSpeaking() },
                                    canSaveAutomation = isAssistant && !message.isStreaming,
                                    onSaveAutomation = { saveAutomationMessage = message },
                                    onRegenerate = { viewModel.regenerateLastResponse() },
                                    onPreviewAttachment = { previewAttachment = it }
                                )
                            }
                            item(key = "chat_bottom_anchor") {
                                Spacer(modifier = Modifier.height(1.dp))
                            }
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

    if (showAutomationsSheet) {
        AutomationsBottomSheet(
            viewModel = viewModel,
            state = state,
            onDismiss = { showAutomationsSheet = false }
        )
    }

    if (showA2ASheet) {
        A2AAgentsQuickBottomSheet(
            viewModel = viewModel,
            state = state,
            onDismiss = { showA2ASheet = false }
        )
    }

    saveAutomationMessage?.let { msg ->
        val counts = viewModel.savableStepCounts(msg)
        SaveAutomationDialog(
            suggestedName = viewModel.suggestedAutomationName(msg),
            stepCount = counts.total,
            mcpStepCount = counts.mcpCount,
            a2aStepCount = counts.a2aCount,
            canGenerateTitle = state.selectedModelID.isNotBlank(),
            onGenerateTitle = { viewModel.generateAITitleForAutomation(msg) },
            onSave = { name -> viewModel.saveAutomationFromMessage(name, msg) },
            onDismiss = { saveAutomationMessage = null }
        )
    }

    state.pendingApproval?.takeIf { !it.showingInOverlay }?.let { approval ->
        ApprovalModalDialog(
            approval = approval,
            onApprove = { viewModel.resolveToolApproval(true) },
            onDecline = { viewModel.resolveToolApproval(false) }
        )
    }

    previewAttachment?.let { att ->
        AttachmentPreviewDialog(
            attachment = att,
            onDismiss = { previewAttachment = null }
        )
    }

    renamingAutomation?.let { target ->
        BottomAlertDialog(
            onDismissRequest = { renamingAutomation = null },
            title = { Text("Rename Automation") },
            text = {
                OutlinedTextField(
                    value = renameAutomationDraft,
                    onValueChange = { renameAutomationDraft = it },
                    label = { Text("Automation Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            dismissButton = {
                TextButton(onClick = { renamingAutomation = null }) { Text("Cancel") }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.renameAutomation(target.id, renameAutomationDraft)
                        renamingAutomation = null
                    },
                    enabled = renameAutomationDraft.trim().isNotEmpty()
                ) {
                    Text("Save")
                }
            }
        )
    }

    schedulingAutomation?.let { target ->
        ScheduleAutomationDialog(
            automation = target,
            onSave = { enabled, hour, minute, repeatDaily ->
                viewModel.scheduleAutomation(target.id, enabled, hour, minute, repeatDaily)
                schedulingAutomation = null
            },
            onDismiss = { schedulingAutomation = null }
        )
    }

    deletingAutomation?.let { target ->
        BottomAlertDialog(
            onDismissRequest = { deletingAutomation = null },
            title = { Text("Delete Automation?") },
            text = {
                Text(
                    text = "Delete \"${target.name}\" and cancel any active schedule?",
                    style = MaterialTheme.typography.bodyMedium
                )
            },
            dismissButton = {
                TextButton(onClick = { deletingAutomation = null }) { Text("Cancel") }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.deleteAutomation(target.id)
                        deletingAutomation = null
                    }
                ) {
                    Text("Delete")
                }
            }
        )
    }
}

@Composable
private fun WelcomeView(
    state: AppUiState,
    onConfigureServer: () -> Unit,
    onRunAutomation: (SavedAutomation) -> Unit,
    onScheduleAutomation: (SavedAutomation) -> Unit,
    onRenameAutomation: (SavedAutomation) -> Unit,
    onDeleteAutomation: (SavedAutomation) -> Unit,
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
                text = "Welcome to NovoBot",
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

        // 6 Feature Cards in an equal-height 2-column grid (matching macOS NovoBot's 6 welcome cards!)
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
                icon = Icons.Default.Smartphone,
                color = Color(0xFF0D9488),
                title = "Automated Phone-Use",
                subtitle = "Control apps, tap, scroll & run hands-free tasks locally"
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

        if (state.savedAutomations.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Saved Automations",
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface
                )
                state.savedAutomations.forEach { auto ->
                    WelcomeAutomationRow(
                        automation = auto,
                        onRun = { onRunAutomation(auto) },
                        onSchedule = { onScheduleAutomation(auto) },
                        onRename = { onRenameAutomation(auto) },
                        onDelete = { onDeleteAutomation(auto) }
                    )
                }
            }
        }
    }
}

@Composable
private fun WelcomeAutomationRow(
    automation: SavedAutomation,
    onRun: () -> Unit,
    onSchedule: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 4.dp)) {
            Text(
                text = automation.name,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            val schedLabel = automation.scheduleLabel
            val meta = buildString {
                if (automation.steps.isNotEmpty()) {
                    append("${automation.steps.size} step${if (automation.steps.size == 1) "" else "s"}")
                } else {
                    append("Prompt automation")
                }
                if (automation.skillIDs.isNotEmpty()) {
                    append(" · ${automation.skillIDs.size} skill${if (automation.skillIDs.size == 1) "" else "s"}")
                }
                if (automation.hasSavedRunContext && automation.webSearchEnabled) {
                    append(" · Web")
                }
                if (automation.activeMCPServerIDs.isNotEmpty()) {
                    append(" · ${automation.activeMCPServerIDs.size} MCP")
                }
                if (automation.activeA2AAgentIDs.isNotEmpty()) {
                    append(" · ${automation.activeA2AAgentIDs.size} A2A")
                } else if (automation.a2aStepCount > 0) {
                    append(" · ${automation.a2aStepCount} A2A")
                }
                if (schedLabel != null) {
                    append(" · $schedLabel")
                }
            }
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall,
                color = if (schedLabel != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = onRun, modifier = Modifier.size(34.dp)) {
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = "Run automation",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
        IconButton(onClick = onSchedule, modifier = Modifier.size(34.dp)) {
            Icon(
                imageVector = Icons.Default.Schedule,
                contentDescription = if (automation.scheduleEnabled) "Edit schedule" else "Schedule automation",
                tint = if (automation.scheduleEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
        IconButton(onClick = onRename, modifier = Modifier.size(34.dp)) {
            Icon(
                imageVector = Icons.Default.Edit,
                contentDescription = "Rename automation",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
        IconButton(onClick = onDelete, modifier = Modifier.size(34.dp)) {
            Icon(
                imageVector = Icons.Default.Delete,
                contentDescription = "Delete automation",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp)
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
private fun ApprovalModalDialog(
    approval: PendingApprovalPrompt,
    onApprove: () -> Unit,
    onDecline: () -> Unit
) {
    BottomAlertDialog(
        onDismissRequest = onDecline,
        icon = {
            Icon(
                imageVector = Icons.Default.PanTool,
                contentDescription = null,
                tint = Color(0xFFD97706)
            )
        },
        title = {
            Text(
                text = when {
                    approval.request.serverName == "Phone-Use" -> "Confirm Sensitive Phone Action?"
                    approval.request.serverName.startsWith("A2A") -> "Approve External Agent Action?"
                    else -> "Approve Tool Execution?"
                },
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
        },
        text = {
            val context = LocalContext.current
            val linkColor = MaterialTheme.colorScheme.primary
            val riskText = approval.request.riskSummary
            val argsText = approval.request.argumentsJSON.ifBlank { "{}" }
            val detectedUrls = remember(approval.request.serverName, approval.request.toolDisplayName, riskText, argsText) {
                LinkUtils.extractHttpUrls(
                    listOfNotNull(approval.request.toolDisplayName, riskText, argsText).joinToString("\n")
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "${approval.request.serverName} -> ${approval.request.toolDisplayName}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                riskText?.let { risk ->
                    Text(
                        text = LinkUtils.buildLinkifiedAnnotatedString(risk, linkColor) { url ->
                            LinkUtils.openHttpUrl(context, url)
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = Color(0xFFB45309),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color(0xFFF59E0B).copy(alpha = 0.14f))
                            .border(1.dp, Color(0xFFF59E0B).copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                            .padding(10.dp)
                    )
                }
                detectedUrls.take(3).forEach { url ->
                    val isAuth = LinkUtils.isOAuthOrAuthUrl(url)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(linkColor.copy(alpha = 0.08f))
                            .border(1.dp, linkColor.copy(alpha = 0.35f), RoundedCornerShape(10.dp))
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = LinkUtils.buildLinkifiedAnnotatedString(url, linkColor) { target ->
                                LinkUtils.openHttpUrl(context, target)
                            },
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { LinkUtils.openHttpUrl(context, url) }
                        )
                        Button(
                            onClick = { LinkUtils.openHttpUrl(context, url) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (isAuth) "Open OAuth Authentication Link" else "Open Link in Browser")
                        }
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 180.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .verticalScroll(rememberScrollState())
                        .padding(10.dp)
                ) {
                    Text(
                        text = LinkUtils.buildLinkifiedAnnotatedString(argsText, linkColor) { url ->
                            LinkUtils.openHttpUrl(context, url)
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                    )
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDecline) {
                Text("Decline")
            }
        },
        confirmButton = {
            Button(onClick = onApprove) {
                Text("Approve & Run")
            }
        }
    )
}

@Composable
private fun HandsFreeVoiceBar(
    phase: HandsFreePhase,
    partialText: String,
    onToggleMute: () -> Unit,
    onInterruptSpeak: () -> Unit,
    onStop: () -> Unit
) {
    val (accent, label, icon) = when (phase) {
        HandsFreePhase.LISTENING -> Triple(Color(0xFF16A34A), "Listening...", Icons.Default.Mic)
        HandsFreePhase.THINKING -> Triple(Color(0xFF2563EB), "Thinking...", Icons.Default.GraphicEq)
        HandsFreePhase.SPEAKING -> Triple(Color(0xFF0D9488), "Speaking...", Icons.Default.VolumeUp)
        HandsFreePhase.MUTED -> Triple(Color(0xFFD97706), "Muted — tap mic to resume", Icons.Default.MicOff)
        HandsFreePhase.OFF -> Triple(Color.Gray, "", Icons.Default.Mic)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(accent.copy(alpha = 0.14f))
            .border(1.dp, accent.copy(alpha = 0.4f), RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(accent),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(18.dp)
            )
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Hands-Free · $label",
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (partialText.isNotBlank()) {
                Text(
                    text = partialText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (phase == HandsFreePhase.SPEAKING) {
            IconButton(onClick = onInterruptSpeak, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Default.Mic,
                    contentDescription = "Interrupt and listen",
                    tint = accent,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        IconButton(onClick = onToggleMute, modifier = Modifier.size(32.dp)) {
            Icon(
                imageVector = if (phase == HandsFreePhase.MUTED) Icons.Default.Mic else Icons.Default.MicOff,
                contentDescription = if (phase == HandsFreePhase.MUTED) "Unmute" else "Mute",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }

        IconButton(onClick = onStop, modifier = Modifier.size(32.dp)) {
            Icon(
                imageVector = Icons.Default.Stop,
                contentDescription = "Stop Hands-Free Mode",
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
