package com.novogence.novobot.viewmodel

import android.app.Application
import android.content.Intent
import android.media.AudioManager
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.novogence.novobot.automation.AutomationRunCoordinator
import com.novogence.novobot.automation.AutomationScheduler
import com.novogence.novobot.data.models.A2AAgentConfig
import com.novogence.novobot.data.models.A2AAgentSnapshot
import com.novogence.novobot.data.models.APIProviderConfig
import com.novogence.novobot.data.models.AppConfig
import com.novogence.novobot.data.models.AutomationA2AHelper
import com.novogence.novobot.data.models.AutomationMcpHelper
import com.novogence.novobot.data.models.ChatAttachment
import com.novogence.novobot.data.models.ChatMessage
import com.novogence.novobot.data.models.Conversation
import com.novogence.novobot.data.models.ConversationSummary
import com.novogence.novobot.data.models.MCPServerConfig
import com.novogence.novobot.data.models.MCPServerSnapshot
import com.novogence.novobot.data.models.MessageRole
import com.novogence.novobot.data.models.ModelInfo
import com.novogence.novobot.data.models.ReasoningLevel
import com.novogence.novobot.data.models.SavedAutomation
import com.novogence.novobot.data.models.SavedAutomationStep
import com.novogence.novobot.data.models.SkillDefinition
import com.novogence.novobot.data.models.ToolCallRecord
import com.novogence.novobot.data.models.ToolCallStatus
import com.novogence.novobot.data.storage.AutomationStore
import com.novogence.novobot.data.storage.ConfigStore
import com.novogence.novobot.data.storage.DatabaseManager
import com.novogence.novobot.data.storage.SecretStore
import com.novogence.novobot.phoneuse.agent.PhoneUseToolExecutor
import com.novogence.novobot.phoneuse.service.ManualFocusConfig
import com.novogence.novobot.phoneuse.service.NovoBotAccessibilityService
import com.novogence.novobot.phoneuse.service.ScrollConfig
import com.novogence.novobot.services.ApiErrorFormatter
import com.novogence.novobot.services.ChatOrchestrator
import com.novogence.novobot.services.ChatRunConfiguration
import com.novogence.novobot.services.LocalFileService
import com.novogence.novobot.services.ModelFetchResult
import com.novogence.novobot.services.OpenAIClient
import com.novogence.novobot.services.OrchestratorEvent
import com.novogence.novobot.services.SkillManager
import com.novogence.novobot.services.ToolApprovalRequest
import com.novogence.novobot.services.a2a.A2AManager
import com.novogence.novobot.services.mcp.MCPManager
import com.novogence.novobot.services.parsers.AttachmentProcessingOptions
import com.novogence.novobot.services.parsers.AttachmentProcessor
import com.novogence.novobot.voice.ReadAloudManager
import com.novogence.novobot.voice.VoiceSpeechRecognizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class SettingsTab(val label: String) {
    CONNECTIONS("Connections"),
    PHONE_USE("Phone-Use & Voice"),
    AUTOMATIONS("Automations"),
    SKILLS("Skills"),
    MCP("MCP"),
    A2A("A2A"),
    TOOLS("Tools & Parsing"),
    ABOUT("About")
}

enum class HandsFreePhase {
    OFF,
    LISTENING,
    THINKING,
    SPEAKING,
    MUTED
}

data class PendingApprovalPrompt(
    val request: ToolApprovalRequest,
    val deferred: CompletableDeferred<Boolean>,
    val showingInOverlay: Boolean = false
)

data class SavableStepCounts(
    val phoneUseCount: Int = 0,
    val mcpCount: Int = 0,
    val a2aCount: Int = 0
) {
    val total: Int get() = phoneUseCount + mcpCount + a2aCount
}

data class AppUiState(
    val config: AppConfig = AppConfig().normalized(),
    val apiKeys: Map<String, String> = emptyMap(),
    val selectedProviderID: String? = null,
    val selectedModelID: String = "",
    val modelsByProvider: Map<String, List<ModelInfo>> = emptyMap(),
    val isFetchingModels: Boolean = false,
    val lastModelFetchError: String? = null,
    val currentConversation: Conversation = Conversation(title = "Temporary Chat", isTemporary = true),
    val savedConversations: List<ConversationSummary> = emptyList(),
    val sidebarSearchQuery: String = "",
    val composerText: String = "",
    val pendingAttachments: List<ChatAttachment> = emptyList(),
    val isProcessingAttachment: Boolean = false,
    val webSearchEnabled: Boolean = false,
    val phoneUseEnabled: Boolean = true,
    val accessibilityConnected: Boolean = false,
    val handsFreePhase: HandsFreePhase = HandsFreePhase.OFF,
    val isListeningVoice: Boolean = false,
    val voicePartialText: String = "",
    val isSpeakingTTS: Boolean = false,
    val activeMCPServerIDs: Set<String> = emptySet(),
    val mcpSnapshots: Map<String, MCPServerSnapshot> = emptyMap(),
    val activeA2AAgentIDs: Set<String> = emptySet(),
    val a2aSnapshots: Map<String, A2AAgentSnapshot> = emptyMap(),
    val availableSkills: List<SkillDefinition> = emptyList(),
    val activeSkillIDs: Set<String> = emptySet(),
    val savedAutomations: List<SavedAutomation> = emptyList(),
    val sessionReasoningLevel: ReasoningLevel? = null,
    val isGenerating: Boolean = false,
    val returnToChatEventCount: Int = 0,
    val pendingApproval: PendingApprovalPrompt? = null,
    val showingSettings: Boolean = false,
    val settingsSelectedTab: SettingsTab = SettingsTab.CONNECTIONS,
    val errorBanner: String? = null,
    val statusToast: String? = null
) {
    val activeProvider: APIProviderConfig?
        get() = selectedProviderID?.let { id -> config.providers.firstOrNull { it.id == id } }
            ?: config.providers.firstOrNull()

    val availableModelsForActiveProvider: List<ModelInfo>
        get() {
            val provider = activeProvider ?: return emptyList()
            val fetched = modelsByProvider[provider.id].orEmpty()
            val combined = fetched.toMutableList()
            for (manual in provider.manualModelIDs) {
                if (manual.isNotBlank() && combined.none { it.id == manual }) {
                    combined.add(ModelInfo(id = manual, ownedBy = "manual"))
                }
            }
            return combined
        }

    val activeMCPToolCount: Int
        get() {
            var count = 0
            for (server in config.mcpServers) {
                if (server.enabled && server.id in activeMCPServerIDs) {
                    val snap = mcpSnapshots[server.id] ?: continue
                    count += snap.tools.count { it.name !in server.disabledTools }
                }
            }
            return count
        }

    val activeA2AAgentCount: Int
        get() = config.a2aAgents.count { it.enabled && it.url.isNotBlank() && it.id in activeA2AAgentIDs }

    val activeSkills: List<SkillDefinition>
        get() = availableSkills.filter { it.id in activeSkillIDs }

    val effectiveReasoningLevel: ReasoningLevel
        get() = sessionReasoningLevel ?: config.generation.reasoningLevel
}

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val configStore = ConfigStore(appContext)
    private val secretStore = SecretStore(appContext)
    private val automationStore = AutomationStore(appContext)
    private val openAIClient = OpenAIClient()
    val mcpManager = MCPManager()
    val a2aManager = A2AManager()
    private val phoneUseExecutor = PhoneUseToolExecutor(appContext)
    private val localFileService = LocalFileService(
        context = appContext,
        sourceDirProvider = { _uiState.value.config.defaultSourceDir },
        destinationDirProvider = { _uiState.value.config.defaultDestinationDir },
        defaultDriveFolderProvider = { _uiState.value.config.defaultDriveFolder },
        enableScannedPdfOcrProvider = { _uiState.value.config.generation.enableScannedPDFOCR }
    )
    private val database = DatabaseManager(appContext)
    private val orchestrator = ChatOrchestrator(
        openAIClient = openAIClient,
        mcpManager = mcpManager,
        a2aManager = a2aManager,
        phoneUseExecutor = phoneUseExecutor,
        localFileService = localFileService
    )
    private val readAloud = ReadAloudManager(appContext)
    private val speechRecognizer = VoiceSpeechRecognizer(
        appContext = appContext,
        onFinalTranscript = { transcript -> handleVoiceTranscript(transcript) },
        onListenError = { msg -> handleVoiceError(msg) }
    )

    private val _uiState = MutableStateFlow(AppUiState())
    val uiState: StateFlow<AppUiState> = _uiState.asStateFlow()

    private var generationJob: Job? = null
    private var toastJob: Job? = null
    private var modelRefreshJob: Job? = null
    private var mcpSyncJob: Job? = null
    private var a2aSyncJob: Job? = null
    private val bootstrapCompleted = CompletableDeferred<Unit>()
    private val pendingScheduledAutomationIds = ArrayDeque<String>()
    private var activeScheduledAutomationId: String? = null
    private var pendingChatToolRestore: ChatToolSettingsSnapshot? = null
    private val temporarilyConnectedDisabledMcpIds = mutableSetOf<String>()
    private val temporarilyConnectedDisabledA2aIds = mutableSetOf<String>()

    private data class ChatToolSettingsSnapshot(
        val activeSkillIDs: Set<String>,
        val webSearchEnabled: Boolean,
        val phoneUseEnabled: Boolean,
        val activeMCPServerIDs: Set<String>,
        val activeA2AAgentIDs: Set<String>
    )

    init {
        viewModelScope.launch {
            NovoBotAccessibilityService.connected.collect { connected ->
                _uiState.update { it.copy(accessibilityConnected = connected) }
            }
        }
        viewModelScope.launch {
            speechRecognizer.state.collect { vs ->
                _uiState.update { cur ->
                    val nextPhase = when {
                        cur.handsFreePhase == HandsFreePhase.OFF -> HandsFreePhase.OFF
                        cur.handsFreePhase == HandsFreePhase.MUTED -> HandsFreePhase.MUTED
                        vs.isListening -> HandsFreePhase.LISTENING
                        else -> cur.handsFreePhase
                    }
                    cur.copy(
                        isListeningVoice = vs.isListening,
                        voicePartialText = vs.partialText,
                        handsFreePhase = nextPhase
                    )
                }
            }
        }
        viewModelScope.launch {
            readAloud.isSpeaking.collect { speaking ->
                _uiState.update { cur ->
                    cur.copy(
                        isSpeakingTTS = speaking,
                        handsFreePhase = if (speaking && cur.handsFreePhase != HandsFreePhase.OFF) {
                            HandsFreePhase.SPEAKING
                        } else cur.handsFreePhase
                    )
                }
            }
        }
        viewModelScope.launch {
            AutomationRunCoordinator.foregroundTriggers.collect { autoId ->
                runSavedAutomationById(autoId)
            }
        }
        viewModelScope.launch {
            AutomationRunCoordinator.dataRefreshEvents.collect {
                reloadAutomations()
                reloadSidebar()
            }
        }
        viewModelScope.launch {
            bootstrap()
        }
    }

    private suspend fun bootstrap() {
        try {
            val loaded = configStore.load()
            secretStore.setUseKeystore(loaded.useKeystoreForSecrets)
            ScrollConfig.setFraction(loaded.scrollDistanceFraction)
            ManualFocusConfig.enabled = loaded.manualFocusDialogEnabled

            val keys = mutableMapOf<String, String>()
            for (provider in loaded.providers) {
                secretStore.loadAPIKey(provider.id)?.let { keys[provider.id] = it }
            }

            val defaultProviderID = loaded.defaultProviderID ?: loaded.providers.firstOrNull()?.id
            val defaultModelID = loaded.defaultModelID.orEmpty()
            val enabledMCP = loaded.mcpServers.filter { it.enabled }.map { it.id }.toSet()
            val enabledA2A = loaded.a2aAgents.filter { it.enabled }.map { it.id }.toSet()

            _uiState.update {
                it.copy(
                    config = loaded,
                    apiKeys = keys,
                    selectedProviderID = defaultProviderID,
                    selectedModelID = defaultModelID,
                    webSearchEnabled = loaded.webSearchEnabledByDefault,
                    phoneUseEnabled = loaded.phoneUseEnabledByDefault,
                    activeMCPServerIDs = enabledMCP,
                    activeA2AAgentIDs = enabledA2A
                )
            }

            reloadSkillsSuspend()
            reloadAutomationsSuspend(rearmSchedules = true)
            startNewTemporaryChat()
            reloadSidebar()

            uiState.value.activeProvider?.let { provider ->
                modelRefreshJob = viewModelScope.launch { refreshModels(provider, silent = true) }
            }

            if (loaded.mcpServers.isNotEmpty()) {
                mcpSyncJob = viewModelScope.launch { syncMCPServers() }
            }
            if (loaded.a2aAgents.isNotEmpty()) {
                a2aSyncJob = viewModelScope.launch { syncA2AAgents() }
            }
        } finally {
            bootstrapCompleted.complete(Unit)
        }
    }

    override fun onCleared() {
        super.onCleared()
        generationJob?.cancel()
        speechRecognizer.destroy()
        readAloud.shutdown()
        kotlinx.coroutines.runBlocking {
            runCatching { mcpManager.disconnectAll() }
            runCatching { a2aManager.disconnectAll() }
        }
    }

    // MARK: - Config & Secrets

    fun updateConfig(transform: (AppConfig) -> AppConfig) {
        val updated = transform(_uiState.value.config).normalized()
        ScrollConfig.setFraction(updated.scrollDistanceFraction)
        ManualFocusConfig.enabled = updated.manualFocusDialogEnabled
        _uiState.update { it.copy(config = updated) }
        viewModelScope.launch {
            try {
                secretStore.setUseKeystore(updated.useKeystoreForSecrets)
                configStore.save(updated)
            } catch (e: Exception) {
                setError("Failed to save settings: ${e.localizedMessage ?: e.message}")
            }
        }
    }

    fun updateAPIKey(providerID: String, key: String) {
        _uiState.update { it.copy(apiKeys = it.apiKeys + (providerID to key)) }
        viewModelScope.launch {
            try {
                secretStore.saveAPIKey(key, providerID)
            } catch (e: Exception) {
                setError("Failed to save API key: ${e.localizedMessage ?: e.message}")
            }
        }
    }

    fun openSettings(tab: SettingsTab = SettingsTab.CONNECTIONS) {
        _uiState.update { it.copy(showingSettings = true, settingsSelectedTab = tab) }
    }

    fun closeSettings() {
        _uiState.update { it.copy(showingSettings = false) }
    }

    fun selectSettingsTab(tab: SettingsTab) {
        _uiState.update { it.copy(settingsSelectedTab = tab) }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorBanner = null) }
    }

    private fun setError(msg: String) {
        _uiState.update { it.copy(errorBanner = msg) }
    }

    fun showToast(message: String) {
        toastJob?.cancel()
        _uiState.update { it.copy(statusToast = message) }
        toastJob = viewModelScope.launch {
            delay(2500)
            _uiState.update { if (it.statusToast == message) it.copy(statusToast = null) else it }
        }
    }

    // MARK: - Providers & Models

    fun selectProvider(providerID: String) {
        _uiState.update { it.copy(selectedProviderID = providerID) }
        val provider = _uiState.value.config.providers.firstOrNull { it.id == providerID } ?: return
        launchRefreshModels(provider, silent = true)
    }

    fun selectModel(providerID: String, modelID: String) {
        _uiState.update { state ->
            state.copy(
                selectedProviderID = providerID,
                selectedModelID = modelID,
                currentConversation = state.currentConversation.copy(
                    providerID = providerID,
                    modelID = modelID
                )
            )
        }
    }

    fun setDefaultModel(providerID: String, modelID: String) {
        updateConfig { it.copy(defaultProviderID = providerID, defaultModelID = modelID) }
        selectModel(providerID, modelID)
        showToast("Default model set to $modelID")
    }

    fun launchRefreshModels(provider: APIProviderConfig, silent: Boolean = false) {
        viewModelScope.launch {
            refreshModels(provider, silent)
        }
    }

    suspend fun refreshModels(provider: APIProviderConfig, silent: Boolean = false) {
        _uiState.update { it.copy(isFetchingModels = true, lastModelFetchError = null) }
        val key = _uiState.value.apiKeys[provider.id]
        try {
            val result = openAIClient.fetchModels(provider, key)
            _uiState.update { state ->
                val newMap = state.modelsByProvider + (provider.id to result.models)
                var selModel = state.selectedModelID
                var conv = state.currentConversation
                if (state.selectedProviderID == provider.id && selModel.isEmpty() && result.models.isNotEmpty()) {
                    selModel = result.models.first().id
                    conv = conv.copy(modelID = selModel)
                }
                state.copy(
                    modelsByProvider = newMap,
                    selectedModelID = selModel,
                    currentConversation = conv,
                    isFetchingModels = false,
                    lastModelFetchError = null
                )
            }
            if (!silent) {
                val n = result.models.size
                showToast("Loaded $n model${if (n == 1) "" else "s"} (${result.latencyMs} ms)")
            }
        } catch (e: Exception) {
            val errMsg = ApiErrorFormatter.formatThrowable(e)
            _uiState.update { it.copy(isFetchingModels = false, lastModelFetchError = errMsg) }
            if (!silent) {
                setError("Could not load models from ${provider.name}: $errMsg")
            }
        }
    }

    suspend fun testConnection(provider: APIProviderConfig): Result<ModelFetchResult> {
        val key = _uiState.value.apiKeys[provider.id]
        return try {
            val res = openAIClient.fetchModels(provider, key)
            _uiState.update { state ->
                val newMap = state.modelsByProvider + (provider.id to res.models)
                var selModel = state.selectedModelID
                if (state.selectedProviderID == provider.id && selModel.isEmpty() && res.models.isNotEmpty()) {
                    selModel = res.models.first().id
                }
                state.copy(modelsByProvider = newMap, selectedModelID = selModel)
            }
            Result.success(res)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // MARK: - Conversations (Temporary by default, Explicit Save)

    fun startNewTemporaryChat() {
        stopGeneration()
        val state = _uiState.value
        val defaultProvider = state.config.defaultProviderID ?: state.config.providers.firstOrNull()?.id
        val providerModels = defaultProvider?.let { pid ->
            val fetched = state.modelsByProvider[pid].orEmpty()
            val manual = state.config.providers.firstOrNull { it.id == pid }?.manualModelIDs.orEmpty()
            fetched.map { it.id } + manual
        }.orEmpty()
        val defaultModel = state.config.defaultModelID?.takeIf { it.isNotBlank() }
            ?: providerModels.firstOrNull().orEmpty()
        val validSkillIDs = state.availableSkills.map { it.id }.toSet()

        _uiState.update {
            it.copy(
                selectedProviderID = defaultProvider,
                selectedModelID = defaultModel,
                currentConversation = Conversation(
                    title = "Temporary Chat",
                    isTemporary = true,
                    isPinned = false,
                    providerID = defaultProvider,
                    modelID = defaultModel.ifBlank { null },
                    messages = emptyList()
                ),
                pendingAttachments = emptyList(),
                composerText = "",
                errorBanner = null,
                sessionReasoningLevel = null,
                activeSkillIDs = it.config.defaultEnabledSkillIDs.intersect(validSkillIDs)
            )
        }
    }

    fun updateSidebarSearch(query: String) {
        _uiState.update { it.copy(sidebarSearchQuery = query) }
        viewModelScope.launch { reloadSidebar() }
    }

    suspend fun reloadSidebar() {
        try {
            val list = database.listConversationSummaries(_uiState.value.sidebarSearchQuery)
            _uiState.update { it.copy(savedConversations = list) }
        } catch (e: Exception) {
            setError("Failed to load saved chats: ${e.localizedMessage ?: e.message}")
        }
    }

    fun selectSavedConversation(id: String) {
        stopGeneration()
        viewModelScope.launch {
            try {
                val loaded = database.loadConversation(id) ?: return@launch
                _uiState.update { state ->
                    val newPid = loaded.providerID?.takeIf { pid ->
                        state.config.providers.any { it.id == pid }
                    } ?: state.selectedProviderID
                    val newMid = loaded.modelID?.takeIf { it.isNotBlank() } ?: state.selectedModelID
                    state.copy(
                        currentConversation = loaded,
                        selectedProviderID = newPid,
                        selectedModelID = newMid,
                        pendingAttachments = emptyList(),
                        sessionReasoningLevel = null,
                        errorBanner = null
                    )
                }
            } catch (e: Exception) {
                setError("Failed to open chat: ${e.localizedMessage ?: e.message}")
            }
        }
    }

    fun openSavedConversationById(id: String) {
        viewModelScope.launch {
            bootstrapCompleted.await()
            reloadSidebar()
            _uiState.update { it.copy(showingSettings = false) }
            selectSavedConversation(id)
        }
    }

    fun saveCurrentConversation(title: String) {
        val cleaned = title.trim()
        if (cleaned.isEmpty()) return
        viewModelScope.launch {
            val state = _uiState.value
            val updated = state.currentConversation.copy(
                title = cleaned,
                isTemporary = false,
                providerID = state.selectedProviderID,
                modelID = state.selectedModelID.ifBlank { state.currentConversation.modelID },
                updatedAtEpochMs = System.currentTimeMillis()
            )
            _uiState.update { it.copy(currentConversation = updated) }
            persistCurrentIfSaved()
            reloadSidebar()
            showToast("Saved chat \"$cleaned\"")
        }
    }

    suspend fun generateAITitleForCurrentChat(): String {
        val state = _uiState.value
        val provider = state.activeProvider ?: return state.currentConversation.suggestedTitle
        val model = state.selectedModelID
        val firstUser = state.currentConversation.messages.firstOrNull { it.role == MessageRole.user }
            ?: return state.currentConversation.suggestedTitle
        if (model.isBlank()) return state.currentConversation.suggestedTitle
        val firstAssistant = state.currentConversation.messages
            .firstOrNull { it.role == MessageRole.assistant && it.content.isNotBlank() }
            ?.content
            .orEmpty()
        return try {
            val generated = openAIClient.generateTitle(
                provider = provider,
                apiKey = state.apiKeys[provider.id],
                modelID = model,
                userPrompt = firstUser.content,
                assistantReply = firstAssistant
            )
            generated ?: state.currentConversation.suggestedTitle
        } catch (_: Exception) {
            state.currentConversation.suggestedTitle
        }
    }

    fun renameConversation(id: String, newTitle: String) {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch {
            try {
                database.renameConversation(id, trimmed)
                _uiState.update { state ->
                    if (state.currentConversation.id == id) {
                        state.copy(currentConversation = state.currentConversation.copy(title = trimmed))
                    } else state
                }
                reloadSidebar()
            } catch (e: Exception) {
                setError("Rename failed: ${e.localizedMessage ?: e.message}")
            }
        }
    }

    fun togglePinConversation(id: String, currentPinned: Boolean) {
        viewModelScope.launch {
            try {
                database.setPinned(id, !currentPinned)
                _uiState.update { state ->
                    if (state.currentConversation.id == id) {
                        state.copy(currentConversation = state.currentConversation.copy(isPinned = !currentPinned))
                    } else state
                }
                reloadSidebar()
            } catch (e: Exception) {
                setError("Pin toggle failed: ${e.localizedMessage ?: e.message}")
            }
        }
    }

    fun deleteConversation(id: String) {
        viewModelScope.launch {
            try {
                database.deleteConversation(id)
                if (_uiState.value.currentConversation.id == id) {
                    startNewTemporaryChat()
                }
                reloadSidebar()
            } catch (e: Exception) {
                setError("Delete failed: ${e.localizedMessage ?: e.message}")
            }
        }
    }

    fun buildExportContent(asJSON: Boolean): Pair<String, String> {
        val conv = _uiState.value.currentConversation
        val safeName = conv.title.replace("/", "-").replace(":", "-").ifBlank { "NovoBot" }
        return if (asJSON) {
            "$safeName.json" to DatabaseManager.exportJSON(conv)
        } else {
            "$safeName.md" to DatabaseManager.exportMarkdown(conv)
        }
    }

    private suspend fun persistCurrentIfSaved() {
        val conv = _uiState.value.currentConversation
        if (conv.isTemporary) return
        try {
            database.saveConversation(conv)
        } catch (e: Exception) {
            setError("Failed to auto-save chat: ${e.localizedMessage ?: e.message}")
        }
    }

    // MARK: - Composer & Attachments

    fun updateComposerText(text: String) {
        _uiState.update { it.copy(composerText = text) }
    }

    fun toggleWebSearch() {
        _uiState.update { it.copy(webSearchEnabled = !it.webSearchEnabled) }
    }

    fun setWebSearchEnabled(enabled: Boolean) {
        _uiState.update { it.copy(webSearchEnabled = enabled) }
    }

    fun togglePhoneUse() {
        _uiState.update { it.copy(phoneUseEnabled = !it.phoneUseEnabled) }
    }

    fun setPhoneUseEnabled(enabled: Boolean) {
        _uiState.update { it.copy(phoneUseEnabled = enabled) }
    }

    fun setReasoningLevel(level: ReasoningLevel) {
        updateConfig { it.copy(generation = it.generation.copy(reasoningLevel = level)) }
        showToast("Reasoning level: ${level.label}")
    }

    fun setSessionReasoningLevel(level: ReasoningLevel) {
        val defaultLevel = _uiState.value.config.generation.reasoningLevel
        val override = if (level == defaultLevel) null else level
        _uiState.update { it.copy(sessionReasoningLevel = override) }
        if (override == null) {
            showToast("Session reasoning: ${defaultLevel.label} (default)")
        } else {
            showToast("Session reasoning: ${override.label} (temporary)")
        }
    }

    // MARK: - Voice Exchange & Hands-Free Mode

    fun startSingleVoiceInput() {
        readAloud.stop()
        if (_uiState.value.isListeningVoice) {
            speechRecognizer.stopListening()
            return
        }
        speechRecognizer.startListening()
    }

    fun startHandsFreeMode() {
        readAloud.stop()
        _uiState.update { it.copy(showingSettings = false, handsFreePhase = HandsFreePhase.LISTENING, errorBanner = null) }
        speechRecognizer.startListening()
    }

    fun stopHandsFreeMode() {
        speechRecognizer.stopListening()
        readAloud.stop()
        _uiState.update { it.copy(handsFreePhase = HandsFreePhase.OFF, voicePartialText = "") }
    }

    fun toggleHandsFreeMute() {
        val current = _uiState.value.handsFreePhase
        if (current == HandsFreePhase.OFF) return
        if (current == HandsFreePhase.MUTED) {
            _uiState.update { it.copy(handsFreePhase = HandsFreePhase.LISTENING) }
            speechRecognizer.startListening()
        } else {
            speechRecognizer.stopListening()
            readAloud.stop()
            _uiState.update { it.copy(handsFreePhase = HandsFreePhase.MUTED, voicePartialText = "") }
        }
    }

    fun interruptSpeechAndListen() {
        readAloud.stop()
        if (_uiState.value.handsFreePhase != HandsFreePhase.OFF && _uiState.value.handsFreePhase != HandsFreePhase.MUTED) {
            _uiState.update { it.copy(handsFreePhase = HandsFreePhase.LISTENING) }
            speechRecognizer.startListening()
        }
    }

    fun speakMessage(text: String) {
        if (text.isBlank()) return
        readAloud.speak(text)
    }

    fun stopSpeaking() {
        readAloud.stop()
    }

    private fun handleVoiceTranscript(transcript: String) {
        val cleaned = transcript.trim()
        if (cleaned.isEmpty()) return
        val inHandsFree = _uiState.value.handsFreePhase != HandsFreePhase.OFF
        if (inHandsFree) {
            _uiState.update { it.copy(composerText = cleaned, handsFreePhase = HandsFreePhase.THINKING) }
            sendMessage()
        } else {
            _uiState.update { cur ->
                val prefix = cur.composerText.trim()
                val combined = if (prefix.isEmpty()) cleaned else "$prefix $cleaned"
                cur.copy(composerText = combined)
            }
        }
    }

    private fun handleVoiceError(message: String) {
        val phase = _uiState.value.handsFreePhase
        if (phase == HandsFreePhase.LISTENING) {
            // In Hands-Free mode, gently retry listening after a short pause on silence, timeout, reset, or busy state.
            val recoverable = message.contains("No speech", ignoreCase = true) ||
                message.contains("timed out", ignoreCase = true) ||
                message.contains("reset", ignoreCase = true) ||
                message.contains("busy", ignoreCase = true)
            if (recoverable) {
                viewModelScope.launch {
                    delay(500)
                    if (_uiState.value.handsFreePhase == HandsFreePhase.LISTENING && !_uiState.value.isGenerating) {
                        speechRecognizer.startListening()
                    }
                }
            } else {
                _uiState.update { it.copy(handsFreePhase = HandsFreePhase.MUTED, errorBanner = message) }
            }
        } else if (!message.contains("No speech", ignoreCase = true)) {
            showToast(message)
        }
    }

    fun attachUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val gen = _uiState.value.config.generation
        val options = AttachmentProcessingOptions(
            maxDocumentCharacters = gen.maxDocumentCharacters,
            enableImageOCR = gen.enableImageOCR,
            enableScannedPDFOCR = gen.enableScannedPDFOCR
        )
        _uiState.update { it.copy(isProcessingAttachment = true) }
        viewModelScope.launch {
            val added = mutableListOf<ChatAttachment>()
            val errors = mutableListOf<String>()
            for (uri in uris) {
                try {
                    val att = AttachmentProcessor.processUri(appContext, uri, options)
                    added.add(att)
                } catch (e: Exception) {
                    errors.add(e.localizedMessage ?: e.message ?: "Failed to parse attachment")
                }
            }
            _uiState.update { state ->
                state.copy(
                    pendingAttachments = state.pendingAttachments + added,
                    isProcessingAttachment = false,
                    errorBanner = if (errors.isNotEmpty()) errors.joinToString("\n") else state.errorBanner
                )
            }
        }
    }

    fun removePendingAttachment(id: String) {
        _uiState.update { state ->
            state.copy(pendingAttachments = state.pendingAttachments.filterNot { it.id == id })
        }
    }

    // MARK: - Sending & Tool Orchestration

    fun sendMessage() = sendMessageInternal(responseFooter = null)

    private fun sendMessageInternal(
        responseFooter: String?,
        mcpServerConfigsOverride: List<MCPServerConfig>? = null,
        ensureMcpServerIDs: Set<String> = emptySet(),
        a2aAgentConfigsOverride: List<A2AAgentConfig>? = null,
        ensureA2aAgentIDs: Set<String> = emptySet()
    ) {
        val state = _uiState.value
        val text = state.composerText.trim()
        if (text.isEmpty() && state.pendingAttachments.isEmpty()) return
        if (state.isGenerating) return

        val provider = state.activeProvider
        if (provider == null) {
            setError("Please add an API provider in Settings.")
            openSettings(SettingsTab.CONNECTIONS)
            return
        }
        val model = state.selectedModelID.trim()
        if (model.isEmpty()) {
            setError("Please select a model (or configure your LM Studio server in Settings).")
            return
        }

        // Detect optional `/skill-slug` prefix invocation
        var finalText = text
        var turnExtraSkill: SkillDefinition? = null
        val slashMatch = SkillManager.extractSlashInvokedSkill(text, state.availableSkills)
        if (slashMatch != null) {
            turnExtraSkill = slashMatch.first
            _uiState.update { it.copy(activeSkillIDs = it.activeSkillIDs + slashMatch.first.id) }
            if (slashMatch.second.isNotEmpty()) {
                finalText = slashMatch.second
            }
        }

        val userMessage = ChatMessage(
            role = MessageRole.user,
            content = finalText,
            attachments = state.pendingAttachments
        )

        _uiState.update {
            it.copy(
                composerText = "",
                pendingAttachments = emptyList(),
                errorBanner = null,
                currentConversation = it.currentConversation.copy(
                    messages = it.currentConversation.messages + userMessage,
                    providerID = provider.id,
                    modelID = model,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
        }

        startAssistantGeneration(
            provider = provider,
            modelID = model,
            extraSkill = turnExtraSkill,
            responseFooter = responseFooter,
            mcpServerConfigsOverride = mcpServerConfigsOverride,
            ensureMcpServerIDs = ensureMcpServerIDs,
            a2aAgentConfigsOverride = a2aAgentConfigsOverride,
            ensureA2aAgentIDs = ensureA2aAgentIDs
        )
    }

    fun regenerateLastResponse() {
        val state = _uiState.value
        if (state.isGenerating) return
        val provider = state.activeProvider ?: return
        val model = state.selectedModelID
        if (model.isBlank()) return

        var msgs = state.currentConversation.messages
        if (msgs.lastOrNull()?.role == MessageRole.assistant) {
            msgs = msgs.dropLast(1)
        }
        if (msgs.none { it.role == MessageRole.user }) return

        _uiState.update {
            it.copy(
                currentConversation = it.currentConversation.copy(messages = msgs)
            )
        }
        startAssistantGeneration(provider, model)
    }

    fun stopGeneration() {
        NovoBotAccessibilityService.instance?.overlay?.hideApprovalModal()
        _uiState.value.pendingApproval?.deferred?.complete(false)
        generationJob?.cancel()
        generationJob = null
        _uiState.update { state ->
            val msgs = state.currentConversation.messages.map {
                if (it.isStreaming) it.copy(isStreaming = false) else it
            }
            state.copy(
                isGenerating = false,
                pendingApproval = null,
                currentConversation = state.currentConversation.copy(messages = msgs)
            )
        }
        restoreChatToolSettingsSynchronously()
    }

    private fun captureChatToolSettingsSnapshot(): ChatToolSettingsSnapshot {
        val cur = _uiState.value
        return ChatToolSettingsSnapshot(
            activeSkillIDs = cur.activeSkillIDs,
            webSearchEnabled = cur.webSearchEnabled,
            phoneUseEnabled = cur.phoneUseEnabled,
            activeMCPServerIDs = cur.activeMCPServerIDs,
            activeA2AAgentIDs = cur.activeA2AAgentIDs
        )
    }

    private fun restoreChatToolSettingsSynchronously() {
        val snapshot = pendingChatToolRestore ?: return
        pendingChatToolRestore = null
        _uiState.update { cur ->
            cur.copy(
                activeSkillIDs = snapshot.activeSkillIDs,
                webSearchEnabled = snapshot.webSearchEnabled,
                phoneUseEnabled = snapshot.phoneUseEnabled,
                activeMCPServerIDs = snapshot.activeMCPServerIDs,
                activeA2AAgentIDs = snapshot.activeA2AAgentIDs
            )
        }
    }

    private suspend fun cleanupTemporarilyConnectedMcpServers() {
        val toDisconnectMcp = temporarilyConnectedDisabledMcpIds.toList()
        if (toDisconnectMcp.isNotEmpty()) {
            temporarilyConnectedDisabledMcpIds.clear()
            for (id in toDisconnectMcp) {
                runCatching { mcpManager.disconnectServer(id) }
            }
            val snapshots = runCatching {
                mcpManager.allSnapshots(_uiState.value.config.mcpServers.map { it.id })
            }.getOrNull()
            if (snapshots != null) {
                _uiState.update { it.copy(mcpSnapshots = snapshots) }
            }
        }
        val toDisconnectA2a = temporarilyConnectedDisabledA2aIds.toList()
        if (toDisconnectA2a.isNotEmpty()) {
            temporarilyConnectedDisabledA2aIds.clear()
            for (id in toDisconnectA2a) {
                runCatching { a2aManager.disconnectAgent(id) }
            }
            val snapshots = runCatching {
                a2aManager.allSnapshots(_uiState.value.config.a2aAgents.map { it.id })
            }.getOrNull()
            if (snapshots != null) {
                _uiState.update { it.copy(a2aSnapshots = snapshots) }
            }
        }
    }

    private suspend fun ensureMcpServersConnectedForRun(
        serverIDs: Set<String>,
        effectiveServerConfigs: List<MCPServerConfig>
    ) {
        if (serverIDs.isEmpty()) return
        val persistedConfigById = _uiState.value.config.mcpServers.associateBy { it.id }
        val effectiveById = effectiveServerConfigs.associateBy { it.id }
        val updatedSnapshots = _uiState.value.mcpSnapshots.toMutableMap()
        var changed = false

        for (id in serverIDs) {
            val effectiveCfg = effectiveById[id] ?: continue
            if (mcpManager.isServerConnected(id)) continue
            val wasDisabledInSettings = persistedConfigById[id]?.enabled == false
            val snap = withTimeoutOrNull(15_000L) {
                runCatching { mcpManager.connectServer(effectiveCfg) }.getOrNull()
            }
            if (snap != null) {
                updatedSnapshots[id] = snap
                changed = true
                if (wasDisabledInSettings) {
                    temporarilyConnectedDisabledMcpIds.add(id)
                }
            }
        }
        if (changed) {
            _uiState.update { it.copy(mcpSnapshots = updatedSnapshots) }
        }
    }

    private suspend fun ensureA2aAgentsConnectedForRun(
        agentIDs: Set<String>,
        effectiveAgentConfigs: List<A2AAgentConfig>
    ) {
        if (agentIDs.isEmpty()) return
        val persistedById = _uiState.value.config.a2aAgents.associateBy { it.id }
        val effectiveById = effectiveAgentConfigs.associateBy { it.id }
        val updatedSnapshots = _uiState.value.a2aSnapshots.toMutableMap()
        var changed = false

        for (id in agentIDs) {
            val effectiveCfg = effectiveById[id] ?: continue
            if (a2aManager.isAgentConnected(id)) continue
            val wasDisabledInSettings = persistedById[id]?.enabled == false
            val snap = withTimeoutOrNull(15_000L) {
                runCatching { a2aManager.connectAgent(effectiveCfg) }.getOrNull()
            }
            if (snap != null) {
                updatedSnapshots[id] = snap
                changed = true
                if (wasDisabledInSettings) {
                    temporarilyConnectedDisabledA2aIds.add(id)
                }
            }
        }
        if (changed) {
            _uiState.update { it.copy(a2aSnapshots = updatedSnapshots) }
        }
    }

    fun resolveToolApproval(approved: Boolean) {
        NovoBotAccessibilityService.instance?.overlay?.hideApprovalModal()
        val pending = _uiState.value.pendingApproval ?: return
        _uiState.update { it.copy(pendingApproval = null) }
        pending.deferred.complete(approved)
    }

    private fun startAssistantGeneration(
        provider: APIProviderConfig,
        modelID: String,
        extraSkill: SkillDefinition? = null,
        responseFooter: String? = null,
        mcpServerConfigsOverride: List<MCPServerConfig>? = null,
        ensureMcpServerIDs: Set<String> = emptySet(),
        a2aAgentConfigsOverride: List<A2AAgentConfig>? = null,
        ensureA2aAgentIDs: Set<String> = emptySet()
    ) {
        val state = _uiState.value
        val history = state.currentConversation.messages
        val skillsForTurn = state.activeSkills.toMutableList()
        if (extraSkill != null && skillsForTurn.none { it.id == extraSkill.id }) {
            skillsForTurn.add(extraSkill)
        }
        val effectiveMcpConfigs = mcpServerConfigsOverride ?: state.config.mcpServers
        val effectiveA2aConfigs = a2aAgentConfigsOverride ?: state.config.a2aAgents

        val runConfig = ChatRunConfiguration(
            provider = provider,
            apiKey = state.apiKeys[provider.id],
            modelID = modelID,
            generation = state.config.generation.copy(reasoningLevel = state.effectiveReasoningLevel),
            phoneUseEnabled = state.phoneUseEnabled,
            phoneUseVisionScreenshots = state.config.phoneUseVisionScreenshots,
            webSearchEnabled = state.webSearchEnabled,
            mcpServerConfigs = effectiveMcpConfigs,
            activeMCPServerIDs = state.activeMCPServerIDs,
            a2aAgentConfigs = effectiveA2aConfigs,
            activeA2AAgentIDs = state.activeA2AAgentIDs,
            activeSkills = skillsForTurn,
            defaultSourceDir = state.config.defaultSourceDir,
            defaultDestinationDir = state.config.defaultDestinationDir,
            defaultDriveFolder = state.config.defaultDriveFolder
        )

        _uiState.update {
            it.copy(
                isGenerating = true,
                handsFreePhase = if (it.handsFreePhase != HandsFreePhase.OFF && it.handsFreePhase != HandsFreePhase.MUTED) {
                    HandsFreePhase.THINKING
                } else it.handsFreePhase
            )
        }

        generationJob = viewModelScope.launch {
            persistCurrentIfSaved()
            var assistantMessageID: String? = null
            var finalAssistantReply = ""
            var ranPhoneTool = false
            var wasCancelled = false

            try {
                if (ensureMcpServerIDs.isNotEmpty()) {
                    ensureMcpServersConnectedForRun(ensureMcpServerIDs, effectiveMcpConfigs)
                }
                if (ensureA2aAgentIDs.isNotEmpty()) {
                    ensureA2aAgentsConnectedForRun(ensureA2aAgentIDs, effectiveA2aConfigs)
                }
                val finalMsg = orchestrator.runAssistantTurn(
                    history = history,
                    config = runConfig,
                    onEvent = { event ->
                        val baseMsg = when (event) {
                            is OrchestratorEvent.UpdateAssistantMessage -> event.message
                            is OrchestratorEvent.FinishedAssistantMessage -> event.message
                        }
                        val updated = if (!responseFooter.isNullOrBlank()) {
                            baseMsg.copy(content = appendFooterOnce(baseMsg.content, responseFooter))
                        } else {
                            baseMsg
                        }
                        if (!ranPhoneTool && updated.toolCalls.any { phoneUseExecutor.isPhoneUseTool(it.toolName) }) {
                            ranPhoneTool = true
                        }
                        _uiState.update { cur ->
                            val existingId = assistantMessageID
                            val newMsgs = if (existingId != null && cur.currentConversation.messages.any { it.id == existingId }) {
                                cur.currentConversation.messages.map { if (it.id == existingId) updated else it }
                            } else {
                                assistantMessageID = updated.id
                                cur.currentConversation.messages + updated
                            }
                            cur.copy(
                                currentConversation = cur.currentConversation.copy(
                                    messages = newMsgs,
                                    updatedAtEpochMs = System.currentTimeMillis()
                                )
                            )
                        }
                    },
                    onRequestApproval = { request ->
                        val deferred = CompletableDeferred<Boolean>()
                        val overlay = NovoBotAccessibilityService.instance?.overlay
                        val useOverlay = overlay != null && NovoBotAccessibilityService.instance?.isConnectionLive() == true
                        _uiState.update {
                            it.copy(
                                pendingApproval = PendingApprovalPrompt(
                                    request = request,
                                    deferred = deferred,
                                    showingInOverlay = useOverlay
                                )
                            )
                        }
                        if (useOverlay) {
                            val title = if (request.serverName == "Phone-Use") {
                                "Confirm Sensitive Phone Action?"
                            } else {
                                "Approve Tool Execution?"
                            }
                            overlay.showApprovalModal(
                                title = title,
                                subtitle = "${request.serverName} -> ${request.toolDisplayName}",
                                riskSummary = request.riskSummary,
                                argumentsJSON = request.argumentsJSON,
                                onResult = { approved ->
                                    _uiState.update { cur ->
                                        if (cur.pendingApproval?.request?.toolCallID == request.toolCallID) {
                                            cur.copy(pendingApproval = null)
                                        } else cur
                                    }
                                    deferred.complete(approved)
                                },
                                onDisplayFailed = {
                                    _uiState.update { cur ->
                                        val pending = cur.pendingApproval
                                        if (pending?.request?.toolCallID == request.toolCallID) {
                                            cur.copy(pendingApproval = pending.copy(showingInOverlay = false))
                                        } else cur
                                    }
                                }
                            )
                        }
                        try {
                            deferred.await()
                        } finally {
                            if (useOverlay) {
                                overlay?.hideApprovalModal()
                            }
                        }
                    },
                    onStopRequestedFromOverlay = {
                        stopGeneration()
                    }
                )
                finalAssistantReply = finalMsg.content.trim()
                val isHandsFreeActive = _uiState.value.handsFreePhase == HandsFreePhase.THINKING
                if (!isHandsFreeActive && finalAssistantReply.isNotEmpty() &&
                    !finalAssistantReply.contains("Reached the maximum step limit")
                ) {
                    playCompletionDing()
                }
            } catch (e: CancellationException) {
                wasCancelled = true
                throw e
            } catch (e: Exception) {
                val errText = ApiErrorFormatter.formatThrowable(e)
                _uiState.update { cur ->
                    val id = assistantMessageID
                    val newMsgs = if (id != null) {
                        cur.currentConversation.messages.map { msg ->
                            if (msg.id == id) {
                                msg.copy(
                                    isStreaming = false,
                                    content = msg.content.ifEmpty { "_Error: ${errText}_" }
                                )
                            } else msg
                        }
                    } else cur.currentConversation.messages
                    cur.copy(
                        errorBanner = errText,
                        currentConversation = cur.currentConversation.copy(messages = newMsgs)
                    )
                }
            } finally {
                _uiState.update { cur ->
                    cur.copy(
                        isGenerating = false,
                        pendingApproval = null,
                        returnToChatEventCount = if (ranPhoneTool && !wasCancelled) {
                            cur.returnToChatEventCount + 1
                        } else {
                            cur.returnToChatEventCount
                        }
                    )
                }
                generationJob = null
                restoreChatToolSettingsSynchronously()
                cleanupTemporarilyConnectedMcpServers()
                persistCurrentIfSaved()
                if (!_uiState.value.currentConversation.isTemporary) {
                    reloadSidebar()
                }
                val finishedScheduledId = activeScheduledAutomationId
                if (finishedScheduledId != null) {
                    activeScheduledAutomationId = null
                    val errBanner = _uiState.value.errorBanner
                    val statusText = when {
                        wasCancelled -> "Cancelled"
                        !errBanner.isNullOrBlank() -> "Failed: ${errBanner.take(120)}"
                        else -> "Completed"
                    }
                    recordScheduledRunStatus(finishedScheduledId, statusText)
                }
                val activeHandsFree = _uiState.value.handsFreePhase
                if (activeHandsFree == HandsFreePhase.THINKING) {
                    if (finalAssistantReply.isNotBlank()) {
                        _uiState.update { it.copy(handsFreePhase = HandsFreePhase.SPEAKING) }
                        readAloud.speak(finalAssistantReply) {
                            if (_uiState.value.handsFreePhase == HandsFreePhase.SPEAKING) {
                                _uiState.update { it.copy(handsFreePhase = HandsFreePhase.LISTENING) }
                                speechRecognizer.startListening()
                            }
                        }
                    } else {
                        _uiState.update { it.copy(handsFreePhase = HandsFreePhase.LISTENING) }
                        speechRecognizer.startListening()
                    }
                }
                drainNextPendingScheduledAutomation()
            }
        }
    }

    // MARK: - MCP Management

    suspend fun syncMCPServers() {
        val servers = _uiState.value.config.mcpServers
        val snapshots = mcpManager.syncServers(servers)
        val enabledIDs = servers.filter { it.enabled }.map { it.id }.toSet()
        _uiState.update { state ->
            val kept = state.activeMCPServerIDs.intersect(enabledIDs)
            state.copy(
                mcpSnapshots = snapshots,
                activeMCPServerIDs = kept + enabledIDs
            )
        }
    }

    fun launchSyncMCPServers() {
        viewModelScope.launch { syncMCPServers() }
    }

    fun reconnectMCPServer(server: MCPServerConfig) {
        viewModelScope.launch {
            val snap = mcpManager.connectServer(server)
            _uiState.update { state ->
                state.copy(
                    mcpSnapshots = state.mcpSnapshots + (server.id to snap),
                    activeMCPServerIDs = if (server.enabled) state.activeMCPServerIDs + server.id else state.activeMCPServerIDs
                )
            }
        }
    }

    fun removeMCPServer(id: String) {
        updateConfig { cfg -> cfg.copy(mcpServers = cfg.mcpServers.filterNot { it.id == id }) }
        _uiState.update { state ->
            state.copy(
                activeMCPServerIDs = state.activeMCPServerIDs - id,
                mcpSnapshots = state.mcpSnapshots - id
            )
        }
        viewModelScope.launch { mcpManager.disconnectServer(id) }
    }

    fun toggleMCPServerForChat(serverID: String, enabled: Boolean) {
        _uiState.update { state ->
            val next = if (enabled) state.activeMCPServerIDs + serverID else state.activeMCPServerIDs - serverID
            state.copy(activeMCPServerIDs = next)
        }
    }

    // MARK: - A2A (Agent2Agent) Management

    suspend fun syncA2AAgents() {
        val agents = _uiState.value.config.a2aAgents
        val snapshots = a2aManager.syncAgents(agents)
        val enabledIDs = agents.filter { it.enabled }.map { it.id }.toSet()
        _uiState.update { state ->
            val kept = state.activeA2AAgentIDs.intersect(enabledIDs)
            state.copy(
                a2aSnapshots = snapshots,
                activeA2AAgentIDs = kept + enabledIDs
            )
        }
    }

    fun launchSyncA2AAgents() {
        viewModelScope.launch { syncA2AAgents() }
    }

    fun reconnectA2AAgent(agent: A2AAgentConfig) {
        viewModelScope.launch {
            val snap = a2aManager.connectAgent(agent)
            _uiState.update { state ->
                state.copy(
                    a2aSnapshots = state.a2aSnapshots + (agent.id to snap),
                    activeA2AAgentIDs = if (agent.enabled) state.activeA2AAgentIDs + agent.id else state.activeA2AAgentIDs
                )
            }
        }
    }

    fun removeA2AAgent(id: String) {
        updateConfig { cfg -> cfg.copy(a2aAgents = cfg.a2aAgents.filterNot { it.id == id }) }
        _uiState.update { state ->
            state.copy(
                activeA2AAgentIDs = state.activeA2AAgentIDs - id,
                a2aSnapshots = state.a2aSnapshots - id
            )
        }
        viewModelScope.launch { a2aManager.disconnectAgent(id) }
    }

    fun toggleA2AAgentForChat(agentID: String, enabled: Boolean) {
        _uiState.update { state ->
            val next = if (enabled) state.activeA2AAgentIDs + agentID else state.activeA2AAgentIDs - agentID
            state.copy(activeA2AAgentIDs = next)
        }
    }

    /**
     * Directly invokes/delegates a prompt from the chat window to a specific external A2A agent
     * without requiring the local LLM to decide on tool calling first.
     */
    fun invokeA2AAgentDirectly(agent: A2AAgentConfig, prompt: String, skill: String? = null) {
        val cleaned = prompt.trim()
        if (cleaned.isEmpty()) return
        if (_uiState.value.isGenerating) {
            showToast("Another task is currently running")
            return
        }

        val argsJSON = kotlinx.serialization.json.buildJsonObject {
            put("message", kotlinx.serialization.json.JsonPrimitive(cleaned))
            if (!skill.isNullOrBlank()) {
                put("skill", kotlinx.serialization.json.JsonPrimitive(skill))
            }
        }.toString()
        val callID = "a2a_direct_${System.currentTimeMillis()}"
        val userMsg = ChatMessage(
            role = MessageRole.user,
            content = cleaned
        )
        var record = ToolCallRecord(
            id = callID,
            toolName = agent.qualifiedToolName,
            displayName = agent.name,
            source = "A2A",
            argumentsJSON = argsJSON,
            status = ToolCallStatus.running
        )
        var assistantMsg = ChatMessage(
            role = MessageRole.assistant,
            content = "",
            toolCalls = listOf(record),
            isStreaming = true
        )

        _uiState.update { cur ->
            cur.copy(
                showingSettings = false,
                isGenerating = true,
                errorBanner = null,
                currentConversation = cur.currentConversation.copy(
                    messages = cur.currentConversation.messages + userMsg + assistantMsg,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
        }

        generationJob = viewModelScope.launch {
            var wasCancelled = false
            try {
                val start = System.currentTimeMillis()
                val effectiveAgent = agent.copy(enabled = true)
                val res = a2aManager.invokeTool(
                    toolName = agent.qualifiedToolName,
                    argumentsJSON = argsJSON,
                    configs = listOf(effectiveAgent),
                    preferredAgentID = agent.id
                )
                record = record.copy(
                    output = res.output,
                    isError = res.isError,
                    status = if (res.isError) ToolCallStatus.failed else ToolCallStatus.completed,
                    durationMs = (System.currentTimeMillis() - start).toInt()
                )
                assistantMsg = assistantMsg.copy(
                    content = if (res.isError) "_${res.output}_" else res.output,
                    toolCalls = listOf(record),
                    isStreaming = false
                )
                updateAssistantMessageInState(assistantMsg)
                if (!res.isError) {
                    playCompletionDing()
                }
            } catch (e: CancellationException) {
                wasCancelled = true
                throw e
            } catch (e: Exception) {
                val errMsg = ApiErrorFormatter.formatThrowable(e)
                record = record.copy(
                    output = errMsg,
                    isError = true,
                    status = ToolCallStatus.failed
                )
                assistantMsg = assistantMsg.copy(
                    content = "_Error invoking A2A agent ${agent.name}: ${errMsg}_",
                    toolCalls = listOf(record),
                    isStreaming = false
                )
                updateAssistantMessageInState(assistantMsg)
            } finally {
                _uiState.update { cur ->
                    cur.copy(
                        isGenerating = false,
                        returnToChatEventCount = if (!wasCancelled) cur.returnToChatEventCount + 1 else cur.returnToChatEventCount
                    )
                }
                generationJob = null
                persistCurrentIfSaved()
                drainNextPendingScheduledAutomation()
            }
        }
    }

    // MARK: - Skills (.md) Management

    fun reloadSkills() {
        viewModelScope.launch { reloadSkillsSuspend() }
    }

    private suspend fun reloadSkillsSuspend() {
        val treeUris = _uiState.value.config.additionalSkillTreeUris
        val loaded = withContext(Dispatchers.IO) {
            SkillManager.loadSkills(appContext, treeUris)
        }
        val validIDs = loaded.map { it.id }.toSet()
        _uiState.update { state ->
            var active = state.activeSkillIDs.intersect(validIDs)
            if (state.currentConversation.messages.isEmpty()) {
                active = active + state.config.defaultEnabledSkillIDs.intersect(validIDs)
            }
            state.copy(availableSkills = loaded, activeSkillIDs = active)
        }
    }

    fun toggleSkillForCurrentChat(id: String) {
        _uiState.update { state ->
            val next = if (id in state.activeSkillIDs) state.activeSkillIDs - id else state.activeSkillIDs + id
            state.copy(activeSkillIDs = next)
        }
    }

    fun activateSkillForCurrentChat(skill: SkillDefinition) {
        _uiState.update { state ->
            state.copy(
                activeSkillIDs = state.activeSkillIDs + skill.id,
                composerText = ""
            )
        }
        showToast("Activated skill: ${skill.name}")
    }

    fun toggleDefaultSkill(id: String) {
        val isCurrentlyDefault = id in _uiState.value.config.defaultEnabledSkillIDs
        updateConfig { cfg ->
            val next = if (isCurrentlyDefault) cfg.defaultEnabledSkillIDs - id else cfg.defaultEnabledSkillIDs + id
            cfg.copy(defaultEnabledSkillIDs = next)
        }
        if (!isCurrentlyDefault) {
            _uiState.update { it.copy(activeSkillIDs = it.activeSkillIDs + id) }
        }
    }

    fun importSkillUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            try {
                val imported = withContext(Dispatchers.IO) {
                    SkillManager.importSkillUris(appContext, uris)
                }
                reloadSkills()
                if (imported.isNotEmpty()) {
                    showToast("Imported ${imported.size} skill${if (imported.size == 1) "" else "s"}")
                }
            } catch (e: Exception) {
                setError("Skill import failed: ${e.localizedMessage ?: e.message}")
            }
        }
    }

    fun saveManagedSkill(
        existingFilePath: String? = null,
        name: String,
        description: String,
        instructions: String,
        onSaved: (SkillDefinition) -> Unit = {}
    ) {
        viewModelScope.launch {
            try {
                val saved = withContext(Dispatchers.IO) {
                    SkillManager.saveManagedSkill(appContext, existingFilePath, name, description, instructions)
                }
                reloadSkills()
                showToast("Saved skill \"${saved.name}\"")
                onSaved(saved)
            } catch (e: Exception) {
                setError("Failed to save skill: ${e.localizedMessage ?: e.message}")
            }
        }
    }

    fun deleteSkill(skill: SkillDefinition) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    SkillManager.deleteManagedSkill(skill)
                }
                _uiState.update { it.copy(activeSkillIDs = it.activeSkillIDs - skill.id) }
                updateConfig { it.copy(defaultEnabledSkillIDs = it.defaultEnabledSkillIDs - skill.id) }
                reloadSkills()
                showToast("Deleted skill \"${skill.name}\"")
            } catch (e: Exception) {
                setError(e.localizedMessage ?: e.message ?: "Delete failed")
            }
        }
    }

    fun addSkillTreeUri(uri: Uri) {
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        val uriStr = uri.toString()
        if (uriStr in _uiState.value.config.additionalSkillTreeUris) return
        updateConfig { it.copy(additionalSkillTreeUris = it.additionalSkillTreeUris + uriStr) }
        reloadSkills()
    }

    fun removeSkillTreeUri(uriStr: String) {
        updateConfig { it.copy(additionalSkillTreeUris = it.additionalSkillTreeUris - uriStr) }
        reloadSkills()
    }

    // MARK: - Saved Automations (Direct Replay & Management)

    fun reloadAutomations() {
        viewModelScope.launch { reloadAutomationsSuspend(rearmSchedules = false) }
    }

    private suspend fun reloadAutomationsSuspend(rearmSchedules: Boolean) {
        val loaded = if (rearmSchedules) {
            runCatching { AutomationScheduler.rescheduleAll(appContext) }
                .getOrElse { automationStore.loadAll() }
        } else {
            automationStore.loadAll()
        }
        _uiState.update { it.copy(savedAutomations = loaded) }
    }

    fun isPhoneUseToolName(toolName: String): Boolean = phoneUseExecutor.isPhoneUseTool(toolName)

    fun savableStepCounts(message: ChatMessage): SavableStepCounts {
        val state = _uiState.value
        var phoneCount = 0
        var mcpCount = 0
        var a2aCount = 0
        for (call in message.toolCalls) {
            if (phoneUseExecutor.isPhoneUseTool(call.toolName)) {
                phoneCount += 1
            } else if (AutomationA2AHelper.isA2aToolCall(
                    call = call,
                    isPhoneUseTool = { phoneUseExecutor.isPhoneUseTool(it) },
                    a2aAgents = state.config.a2aAgents
                )
            ) {
                a2aCount += 1
            } else if (AutomationMcpHelper.isMcpToolCall(
                    call = call,
                    isPhoneUseTool = { phoneUseExecutor.isPhoneUseTool(it) },
                    mcpServers = state.config.mcpServers,
                    mcpSnapshots = state.mcpSnapshots
                )
            ) {
                mcpCount += 1
            }
        }
        return SavableStepCounts(phoneUseCount = phoneCount, mcpCount = mcpCount, a2aCount = a2aCount)
    }

    private fun originalPromptForMessage(message: ChatMessage): String {
        val msgs = _uiState.value.currentConversation.messages
        val idx = msgs.indexOfFirst { it.id == message.id }
        return if (idx > 0) {
            msgs.take(idx).lastOrNull { it.role == MessageRole.user }?.content?.trim().orEmpty()
        } else {
            msgs.lastOrNull { it.role == MessageRole.user }?.content?.trim().orEmpty()
        }
    }

    fun suggestedAutomationName(message: ChatMessage): String {
        val precedingUser = originalPromptForMessage(message)
        return if (precedingUser.isNotBlank()) {
            precedingUser.replace("\n", " ").take(42).trim()
        } else {
            "Saved Automation"
        }
    }

    suspend fun generateAITitleForAutomation(message: ChatMessage): String {
        val state = _uiState.value
        val fallback = suggestedAutomationName(message)
        val provider = state.activeProvider ?: return fallback
        val model = state.selectedModelID
        if (model.isBlank()) return fallback
        val userPrompt = originalPromptForMessage(message)
        val stepsSummary = message.toolCalls
            .filter { call ->
                phoneUseExecutor.isPhoneUseTool(call.toolName) ||
                    AutomationA2AHelper.isA2aToolCall(
                        call = call,
                        isPhoneUseTool = { phoneUseExecutor.isPhoneUseTool(it) },
                        a2aAgents = state.config.a2aAgents
                    ) ||
                    AutomationMcpHelper.isMcpToolCall(
                        call = call,
                        isPhoneUseTool = { phoneUseExecutor.isPhoneUseTool(it) },
                        mcpServers = state.config.mcpServers,
                        mcpSnapshots = state.mcpSnapshots
                    )
            }
            .joinToString("; ") { call ->
                if (phoneUseExecutor.isPhoneUseTool(call.toolName)) {
                    call.displayName.ifBlank { phoneUseExecutor.displayNameFor(call.toolName) }
                } else if (call.toolName.startsWith("a2a_") || call.source.startsWith("A2A", ignoreCase = true)) {
                    "A2A:${call.displayName.ifBlank { call.toolName }}"
                } else {
                    call.displayName.ifBlank { AutomationMcpHelper.extractRawMcpToolName(call.toolName) }
                }
            }
        val promptText = buildString {
            append("Automation task: ")
            append(userPrompt.ifBlank { fallback })
            if (stepsSummary.isNotBlank()) {
                append("\nSteps: ")
                append(stepsSummary.take(400))
            }
        }
        return try {
            val generated = openAIClient.generateTitle(
                provider = provider,
                apiKey = state.apiKeys[provider.id],
                modelID = model,
                userPrompt = promptText,
                assistantReply = message.content.take(400)
            )
            generated?.takeIf { it.isNotBlank() } ?: fallback
        } catch (_: Exception) {
            fallback
        }
    }

    fun saveAutomationFromMessage(name: String, message: ChatMessage) {
        val cleaned = name.trim()
        if (cleaned.isEmpty()) return
        val curState = _uiState.value
        val savedSteps = mutableListOf<SavedAutomationStep>()
        val usedMcpServerIDs = linkedSetOf<String>()
        val usedMcpToolNames = linkedSetOf<String>()
        val usedA2aAgentIDs = linkedSetOf<String>()
        val usedA2aToolNames = linkedSetOf<String>()

        for (call in message.toolCalls) {
            if (phoneUseExecutor.isPhoneUseTool(call.toolName)) {
                savedSteps.add(
                    SavedAutomationStep(
                        toolName = call.toolName,
                        displayName = call.displayName.ifBlank { phoneUseExecutor.displayNameFor(call.toolName) },
                        argumentsJSON = call.replayArgumentsJSON ?: call.argumentsJSON,
                        source = "Phone-Use",
                        mcpServerID = null,
                        a2aAgentID = null
                    )
                )
            } else if (AutomationA2AHelper.isA2aToolCall(
                    call = call,
                    isPhoneUseTool = { phoneUseExecutor.isPhoneUseTool(it) },
                    a2aAgents = curState.config.a2aAgents
                )
            ) {
                val resolvedAgentId = AutomationA2AHelper.resolveAgentIdForToolCall(
                    call = call,
                    a2aAgents = curState.config.a2aAgents
                )
                if (resolvedAgentId != null) {
                    usedA2aAgentIDs.add(resolvedAgentId)
                }
                usedA2aToolNames.add(call.toolName)
                savedSteps.add(
                    SavedAutomationStep(
                        toolName = call.toolName,
                        displayName = call.displayName.ifBlank { call.toolName },
                        argumentsJSON = call.replayArgumentsJSON ?: call.argumentsJSON,
                        source = "A2A",
                        mcpServerID = null,
                        a2aAgentID = resolvedAgentId
                    )
                )
            } else if (AutomationMcpHelper.isMcpToolCall(
                    call = call,
                    isPhoneUseTool = { phoneUseExecutor.isPhoneUseTool(it) },
                    mcpServers = curState.config.mcpServers,
                    mcpSnapshots = curState.mcpSnapshots
                )
            ) {
                val resolvedServerId = AutomationMcpHelper.resolveServerIdForToolCall(
                    call = call,
                    mcpServers = curState.config.mcpServers,
                    mcpSnapshots = curState.mcpSnapshots
                )
                if (resolvedServerId != null) {
                    usedMcpServerIDs.add(resolvedServerId)
                }
                usedMcpToolNames.add(call.toolName)
                savedSteps.add(
                    SavedAutomationStep(
                        toolName = call.toolName,
                        displayName = call.displayName.ifBlank {
                            AutomationMcpHelper.extractRawMcpToolName(call.toolName)
                        },
                        argumentsJSON = call.replayArgumentsJSON ?: call.argumentsJSON,
                        source = call.source.ifBlank { "MCP" },
                        mcpServerID = resolvedServerId,
                        a2aAgentID = null
                    )
                )
            }
        }

        val fullPrompt = originalPromptForMessage(message)
        if (savedSteps.isEmpty() && fullPrompt.isBlank()) {
            showToast("No prompt or steps found to save")
            return
        }
        val combinedMcpServerIDs = (usedMcpServerIDs + curState.activeMCPServerIDs).distinct()
        val combinedA2aAgentIDs = (usedA2aAgentIDs + curState.activeA2AAgentIDs).distinct()
        val item = SavedAutomation(
            name = cleaned,
            prompt = fullPrompt,
            steps = savedSteps,
            skillIDs = curState.activeSkillIDs.toList(),
            webSearchEnabled = curState.webSearchEnabled,
            activeMCPServerIDs = combinedMcpServerIDs,
            mcpToolNames = usedMcpToolNames.toList(),
            activeA2AAgentIDs = combinedA2aAgentIDs,
            a2aToolNames = usedA2aToolNames.toList(),
            hasSavedRunContext = true
        )
        viewModelScope.launch {
            val toastLabel = if (savedSteps.isNotEmpty()) {
                val tags = buildList {
                    val mcpCount = savedSteps.count { it.isMcpTool }
                    val a2aCount = savedSteps.count { it.isA2aTool }
                    if (mcpCount > 0) add("$mcpCount MCP")
                    if (a2aCount > 0) add("$a2aCount A2A")
                }
                val suffix = if (tags.isNotEmpty()) " (${savedSteps.size} steps, ${tags.joinToString(", ")})"
                else " (${savedSteps.size} steps)"
                "Saved automation \"$cleaned\"$suffix"
            } else {
                "Saved automation \"$cleaned\""
            }
            runCatching {
                automationStore.updateAll { current -> listOf(item) + current }
            }.onSuccess { updated ->
                _uiState.update { it.copy(savedAutomations = updated) }
                showToast(toastLabel)
            }.onFailure { setError("Failed to save automation: ${it.localizedMessage ?: it.message}") }
        }
    }

    fun renameAutomation(id: String, newName: String) {
        val cleaned = newName.trim()
        if (cleaned.isEmpty()) return
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            runCatching {
                automationStore.updateAll { current ->
                    current.map {
                        if (it.id == id) it.copy(name = cleaned, updatedAtEpochMs = now) else it
                    }.sortedByDescending { it.updatedAtEpochMs }
                }
            }.onSuccess { updated ->
                _uiState.update { it.copy(savedAutomations = updated) }
                showToast("Renamed automation to \"$cleaned\"")
            }.onFailure { setError("Rename failed: ${it.localizedMessage ?: it.message}") }
        }
    }

    fun deleteAutomation(id: String) {
        AutomationScheduler.cancel(appContext, id)
        viewModelScope.launch {
            runCatching {
                automationStore.updateAll { current -> current.filterNot { it.id == id } }
            }.onSuccess { updated ->
                _uiState.update { it.copy(savedAutomations = updated) }
                showToast("Deleted automation")
            }.onFailure { setError("Delete failed: ${it.localizedMessage ?: it.message}") }
        }
    }

    fun scheduleAutomation(
        id: String,
        enabled: Boolean,
        hour: Int,
        minute: Int,
        repeatDaily: Boolean
    ) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            runCatching {
                automationStore.updateAll { current ->
                    current.map { item ->
                        if (item.id != id) {
                            item
                        } else {
                            val draft = item.copy(
                                scheduleEnabled = enabled,
                                scheduleHour = hour.coerceIn(0, 23),
                                scheduleMinute = minute.coerceIn(0, 59),
                                scheduleRepeatDaily = repeatDaily,
                                updatedAtEpochMs = now
                            )
                            val nextRun = if (enabled) {
                                AutomationScheduler.schedule(appContext, draft)
                            } else {
                                AutomationScheduler.cancel(appContext, draft.id)
                                null
                            }
                            draft.copy(nextRunEpochMs = nextRun)
                        }
                    }.sortedByDescending { it.updatedAtEpochMs }
                }
            }.onSuccess { updated ->
                _uiState.update { it.copy(savedAutomations = updated) }
                val target = updated.firstOrNull { it.id == id }
                val msg = target?.scheduleLabel?.let { label ->
                    if (!AutomationScheduler.canScheduleExactAlarms(appContext)) {
                        "Scheduled: $label (grant Alarms & reminders for exact timing)"
                    } else {
                        "Scheduled: $label"
                    }
                } ?: "Schedule cleared"
                showToast(msg)
            }.onFailure { setError("Failed to save schedule: ${it.localizedMessage ?: it.message}") }
        }
    }

    fun runSavedAutomationById(id: String) {
        viewModelScope.launch {
            bootstrapCompleted.await()
            val freshList = automationStore.loadAll()
            _uiState.update { it.copy(savedAutomations = freshList) }
            val existing = freshList.firstOrNull { it.id == id }
            if (existing == null) {
                showToast("Scheduled automation not found")
                return@launch
            }
            if (_uiState.value.isGenerating) {
                if (id !in pendingScheduledAutomationIds) {
                    pendingScheduledAutomationIds.addLast(id)
                }
                showToast("Queued scheduled automation: ${existing.name}")
                return@launch
            }

            // Ensure default/active model is resolved on cold start before launching the run.
            if (_uiState.value.selectedModelID.isBlank()) {
                withTimeoutOrNull(15_000L) { modelRefreshJob?.join() }
                if (_uiState.value.selectedModelID.isBlank()) {
                    _uiState.value.activeProvider?.let { provider ->
                        withTimeoutOrNull(15_000L) { refreshModels(provider, silent = true) }
                    }
                }
            }

            // Ensure required MCP servers and A2A agents are connected on cold start.
            val mcpContext = AutomationMcpHelper.resolveEffectiveMcpContext(
                automation = existing,
                configuredServers = _uiState.value.config.mcpServers,
                currentChatActiveServerIDs = _uiState.value.activeMCPServerIDs
            )
            if (mcpContext.activeServerIDs.isNotEmpty() &&
                mcpContext.activeServerIDs.any { !mcpManager.isServerConnected(it) }
            ) {
                withTimeoutOrNull(15_000L) { mcpSyncJob?.join() }
            }
            val a2aContext = AutomationA2AHelper.resolveEffectiveA2AContext(
                automation = existing,
                configuredAgents = _uiState.value.config.a2aAgents,
                currentChatActiveAgentIDs = _uiState.value.activeA2AAgentIDs
            )
            if (a2aContext.activeAgentIDs.isNotEmpty() &&
                a2aContext.activeAgentIDs.any { !a2aManager.isAgentConnected(it) }
            ) {
                withTimeoutOrNull(15_000L) { a2aSyncJob?.join() }
            }

            runSavedAutomation(existing, fromSchedule = true)
        }
    }

    private fun recordScheduledRunStatus(automationId: String, status: String) {
        val now = System.currentTimeMillis()
        viewModelScope.launch {
            runCatching {
                automationStore.updateAll { current ->
                    current.map { item ->
                        if (item.id == automationId) {
                            item.copy(lastRunEpochMs = now, lastRunStatus = status)
                        } else item
                    }
                }
            }.onSuccess { updated ->
                _uiState.update { it.copy(savedAutomations = updated) }
            }
        }
    }

    private fun drainNextPendingScheduledAutomation() {
        val nextId = pendingScheduledAutomationIds.removeFirstOrNull() ?: return
        runSavedAutomationById(nextId)
    }

    fun runSavedAutomation(automation: SavedAutomation, fromSchedule: Boolean = false) {
        if (_uiState.value.isGenerating) {
            showToast("Another task is currently running")
            return
        }
        val initialState = _uiState.value
        val mcpContext = AutomationMcpHelper.resolveEffectiveMcpContext(
            automation = automation,
            configuredServers = initialState.config.mcpServers,
            currentChatActiveServerIDs = initialState.activeMCPServerIDs
        )
        val a2aContext = AutomationA2AHelper.resolveEffectiveA2AContext(
            automation = automation,
            configuredAgents = initialState.config.a2aAgents,
            currentChatActiveAgentIDs = initialState.activeA2AAgentIDs
        )
        val savedSkillIDSet = automation.skillIDs.toSet()
        val resolvedSkillIDs = if (automation.hasSavedRunContext) {
            initialState.availableSkills.map { it.id }.filter { it in savedSkillIDSet }.toSet()
        } else {
            initialState.activeSkillIDs
        }
        val resolvedSkills = initialState.availableSkills.filter { it.id in resolvedSkillIDs }
        val resolvedWebSearch = if (automation.hasSavedRunContext) {
            automation.webSearchEnabled
        } else {
            initialState.webSearchEnabled
        }

        if (automation.steps.isEmpty()) {
            if (automation.prompt.isNotBlank()) {
                pendingChatToolRestore = captureChatToolSettingsSnapshot()
                _uiState.update { cur ->
                    cur.copy(
                        composerText = automation.prompt,
                        activeSkillIDs = resolvedSkillIDs,
                        webSearchEnabled = resolvedWebSearch,
                        activeMCPServerIDs = mcpContext.activeServerIDs,
                        activeA2AAgentIDs = a2aContext.activeAgentIDs,
                        showingSettings = false
                    )
                }
                activeScheduledAutomationId = if (fromSchedule) automation.id else null
                sendMessageInternal(
                    responseFooter = "_${formatSkillsUsedLine(resolvedSkills)}_",
                    mcpServerConfigsOverride = mcpContext.effectiveServerConfigs,
                    ensureMcpServerIDs = mcpContext.activeServerIDs,
                    a2aAgentConfigsOverride = a2aContext.effectiveAgentConfigs,
                    ensureA2aAgentIDs = a2aContext.activeAgentIDs
                )
                if (!_uiState.value.isGenerating) {
                    restoreChatToolSettingsSynchronously()
                    if (fromSchedule && activeScheduledAutomationId == automation.id) {
                        activeScheduledAutomationId = null
                        val err = _uiState.value.errorBanner ?: "Unable to start task (check provider/model)"
                        recordScheduledRunStatus(automation.id, "Failed: ${err.take(120)}")
                        drainNextPendingScheduledAutomation()
                    }
                }
            }
            return
        }

        pendingChatToolRestore = captureChatToolSettingsSnapshot()
        val skillsFooter = "_${formatSkillsUsedLine(resolvedSkills)}_"
        val hasPhoneSteps = automation.hasPhoneUseSteps

        val userMsg = ChatMessage(
            role = MessageRole.user,
            content = "Run automation: ${automation.name}"
        )
        var assistantMsg = ChatMessage(
            role = MessageRole.assistant,
            content = "Running saved automation **${automation.name}** (${automation.steps.size} steps)...\n\n$skillsFooter",
            toolCalls = emptyList(),
            isStreaming = true
        )

        _uiState.update { cur ->
            cur.copy(
                showingSettings = false,
                isGenerating = true,
                errorBanner = null,
                activeSkillIDs = resolvedSkillIDs,
                webSearchEnabled = resolvedWebSearch,
                activeMCPServerIDs = mcpContext.activeServerIDs,
                activeA2AAgentIDs = a2aContext.activeAgentIDs,
                currentConversation = cur.currentConversation.copy(
                    messages = cur.currentConversation.messages + userMsg + assistantMsg,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
        }

        generationJob = viewModelScope.launch {
            if (hasPhoneSteps) {
                phoneUseExecutor.resetSession()
            }
            val overlay = if (hasPhoneSteps) NovoBotAccessibilityService.instance?.overlay else null
            if (overlay != null) {
                overlay.onStopRequested = { stopGeneration() }
                overlay.show("Automation: ${automation.name}")
            }
            var completedCount = 0
            var failedStepNote: String? = null
            var wasCancelled = false
            val replayedStepOutputs = mutableListOf<String>()
            var aiTurnRan = false
            var aiTurnSucceeded = false
            val replayedToolCalls = mutableListOf<ToolCallRecord>()

            try {
                if (mcpContext.activeServerIDs.isNotEmpty()) {
                    ensureMcpServersConnectedForRun(mcpContext.activeServerIDs, mcpContext.effectiveServerConfigs)
                }
                if (a2aContext.activeAgentIDs.isNotEmpty()) {
                    ensureA2aAgentsConnectedForRun(a2aContext.activeAgentIDs, a2aContext.effectiveAgentConfigs)
                }

                for ((idx, step) in automation.steps.withIndex()) {
                    val callID = "auto_${automation.id.take(6)}_$idx"
                    val isA2aStep = step.isA2aTool
                    val isMcpStep = step.isMcpTool
                    val effectiveA2aAgent = if (isA2aStep) {
                        a2aManager.resolveAgentConfig(
                            toolName = step.toolName,
                            configs = a2aContext.effectiveAgentConfigs,
                            preferredAgentID = step.a2aAgentID
                        )
                    } else null
                    val effectiveServerCfg = if (isMcpStep) {
                        val prefixMatch = mcpContext.effectiveServerConfigs.firstOrNull { srv ->
                            step.toolName.startsWith("mcp_${srv.sanitizedKey}__")
                        }
                        step.mcpServerID?.let { sid ->
                            mcpContext.effectiveServerConfigs.firstOrNull { it.id == sid }
                        } ?: prefixMatch ?: mcpContext.effectiveServerConfigs.firstOrNull {
                            it.name.equals(step.source, ignoreCase = true)
                        }
                    } else null

                    val riskReason = when {
                        isA2aStep -> if (effectiveA2aAgent?.requireApproval == true) {
                            "A2A agent \"${effectiveA2aAgent.name}\" requires approval before delegation."
                        } else null
                        isMcpStep -> if (effectiveServerCfg?.requireApproval == true) {
                            "MCP server \"${effectiveServerCfg.name}\" requires approval before running ${step.displayName}."
                        } else null
                        else -> phoneUseExecutor.checkRisk(step.toolName, step.argumentsJSON)
                    }
                    val stepSource = when {
                        isA2aStep -> "A2A"
                        isMcpStep -> effectiveServerCfg?.name ?: step.source.ifBlank { "MCP" }
                        else -> "Automation"
                    }

                    var record = ToolCallRecord(
                        id = callID,
                        toolName = step.toolName,
                        displayName = step.displayName,
                        source = stepSource,
                        argumentsJSON = step.argumentsJSON,
                        status = if (riskReason != null) ToolCallStatus.pendingApproval else ToolCallStatus.running
                    )
                    assistantMsg = assistantMsg.copy(toolCalls = assistantMsg.toolCalls + record)
                    updateAssistantMessageInState(assistantMsg)

                    if (riskReason != null) {
                        val deferred = CompletableDeferred<Boolean>()
                        val useOverlay = overlay != null && NovoBotAccessibilityService.instance?.isConnectionLive() == true
                        _uiState.update {
                            it.copy(
                                pendingApproval = PendingApprovalPrompt(
                                    request = ToolApprovalRequest(
                                        toolCallID = callID,
                                        toolDisplayName = step.displayName,
                                        serverName = stepSource,
                                        argumentsJSON = step.argumentsJSON,
                                        riskSummary = riskReason
                                    ),
                                    deferred = deferred,
                                    showingInOverlay = useOverlay
                                )
                            )
                        }
                        if (useOverlay) {
                            overlay.showApprovalModal(
                                title = when {
                                    isA2aStep -> "Approve A2A Agent Delegation?"
                                    isMcpStep -> "Approve MCP Automation Step?"
                                    else -> "Confirm Sensitive Automation Step?"
                                },
                                subtitle = "${automation.name} -> ${step.displayName}",
                                riskSummary = riskReason,
                                argumentsJSON = step.argumentsJSON,
                                onResult = { approved ->
                                    _uiState.update { cur ->
                                        if (cur.pendingApproval?.request?.toolCallID == callID) {
                                            cur.copy(pendingApproval = null)
                                        } else cur
                                    }
                                    deferred.complete(approved)
                                },
                                onDisplayFailed = {
                                    _uiState.update { cur ->
                                        val pending = cur.pendingApproval
                                        if (pending?.request?.toolCallID == callID) {
                                            cur.copy(pendingApproval = pending.copy(showingInOverlay = false))
                                        } else cur
                                    }
                                }
                            )
                        }
                        val approved = try {
                            deferred.await()
                        } finally {
                            if (useOverlay) overlay.hideApprovalModal()
                        }
                        if (!approved) {
                            record = record.copy(
                                status = ToolCallStatus.rejected,
                                isError = true,
                                output = "Step declined by user."
                            )
                            assistantMsg = assistantMsg.copy(
                                toolCalls = assistantMsg.toolCalls.map { if (it.id == callID) record else it }
                            )
                            updateAssistantMessageInState(assistantMsg)
                            failedStepNote = "Stopped at step ${idx + 1} (${step.displayName}): declined by user."
                            break
                        }
                        record = record.copy(status = ToolCallStatus.running)
                        assistantMsg = assistantMsg.copy(
                            toolCalls = assistantMsg.toolCalls.map { if (it.id == callID) record else it }
                        )
                        updateAssistantMessageInState(assistantMsg)
                    }

                    val start = System.currentTimeMillis()
                    overlay?.updateStatus("Step ${idx + 1}/${automation.steps.size}: ${step.displayName}")
                    val (stepOutput, stepIsError) = when {
                        isA2aStep -> {
                            val a2aRes = a2aManager.invokeTool(
                                toolName = step.toolName,
                                argumentsJSON = step.argumentsJSON,
                                configs = a2aContext.effectiveAgentConfigs,
                                preferredAgentID = step.a2aAgentID ?: effectiveA2aAgent?.id
                            )
                            a2aRes.output to a2aRes.isError
                        }
                        isMcpStep -> {
                            val mcpRes = mcpManager.executeToolWithFallback(
                                qualifiedName = step.toolName,
                                fallbackToolName = step.displayName,
                                serverID = step.mcpServerID ?: effectiveServerCfg?.id,
                                argumentsJSON = step.argumentsJSON
                            )
                            mcpRes.output to mcpRes.isError
                        }
                        else -> {
                            val res = phoneUseExecutor.execute(
                                name = step.toolName,
                                argumentsJSON = step.argumentsJSON,
                                includeVisionScreenshots = false,
                                onStatusUpdate = { s -> overlay?.updateStatus("Step ${idx + 1}/${automation.steps.size}: $s") }
                            )
                            res.output to res.isError
                        }
                    }
                    record = record.copy(
                        output = stepOutput,
                        isError = stepIsError,
                        status = if (stepIsError) ToolCallStatus.failed else ToolCallStatus.completed,
                        durationMs = (System.currentTimeMillis() - start).toInt()
                    )
                    if (stepOutput.isNotBlank()) {
                        replayedStepOutputs.add("[Step ${idx + 1} - ${step.displayName} ($stepSource)]\n${stepOutput.take(3000)}")
                    }
                    replayedToolCalls.add(record)
                    assistantMsg = assistantMsg.copy(
                        toolCalls = assistantMsg.toolCalls.map { if (it.id == callID) record else it }
                    )
                    updateAssistantMessageInState(assistantMsg)

                    if (stepIsError) {
                        failedStepNote = "Stopped at step ${idx + 1} (${step.displayName}): ${stepOutput.lineSequence().firstOrNull().orEmpty()}"
                        break
                    }
                    completedCount += 1
                }

                // After replaying the saved steps, also execute the saved original request/intent
                // with the LLM so it can summarize/answer/verify or recover if a step failed.
                val curState = _uiState.value
                val provider = curState.activeProvider
                val modelID = curState.selectedModelID
                if (automation.prompt.isNotBlank() && provider != null && modelID.isNotBlank()) {
                    aiTurnRan = true
                    overlay?.updateStatus("Completing: ${automation.name}")
                    val stepStatusLine = if (failedStepNote != null) {
                        "Replayed $completedCount/${automation.steps.size} saved steps before hitting an issue: $failedStepNote"
                    } else {
                        "All $completedCount/${automation.steps.size} saved steps completed successfully."
                    }
                    val combinedOutputs = replayedStepOutputs.joinToString("\n\n").take(8000)
                    val intentPrompt = buildString {
                        appendLine("You are completing a saved automation named \"${automation.name}\".")
                        appendLine("Original user request / intent:")
                        appendLine(automation.prompt)
                        appendLine()
                        appendLine("Step replay status: $stepStatusLine")
                        if (combinedOutputs.isNotBlank()) {
                            appendLine()
                            appendLine("Replayed step / tool outputs:")
                            appendLine(combinedOutputs)
                        }
                        if (hasPhoneSteps) {
                            appendLine()
                            appendLine("Full-list rule: Whenever the request involves a list or multiple items (listing, collecting, counting, comparing, summarizing all entries, or finding cheapest/highest/best), ALWAYS call `scroll_and_collect` with `direction=\"down\"` (never `\"up\"` when reading down a list; `\"down\"` reveals items below, not finger swipe direction) to scroll the entire page/screen all the way to the end—do NOT stop at the initial screen just because one or more items are already visible.")
                        }
                        appendLine()
                        if (failedStepNote != null) {
                            append("Recover from the failure using available tools if needed and complete the user's original request.")
                        } else {
                            append("Fulfill the user's original request now based on the replayed outputs above. Only call additional tools if further steps are still needed.")
                        }
                    }
                    val runConfig = ChatRunConfiguration(
                        provider = provider,
                        apiKey = curState.apiKeys[provider.id],
                        modelID = modelID,
                        generation = curState.config.generation.copy(reasoningLevel = curState.effectiveReasoningLevel),
                        phoneUseEnabled = hasPhoneSteps || initialState.phoneUseEnabled,
                        phoneUseVisionScreenshots = curState.config.phoneUseVisionScreenshots,
                        webSearchEnabled = resolvedWebSearch,
                        mcpServerConfigs = mcpContext.effectiveServerConfigs,
                        activeMCPServerIDs = mcpContext.activeServerIDs,
                        a2aAgentConfigs = a2aContext.effectiveAgentConfigs,
                        activeA2AAgentIDs = a2aContext.activeAgentIDs,
                        activeSkills = resolvedSkills,
                        defaultSourceDir = curState.config.defaultSourceDir,
                        defaultDestinationDir = curState.config.defaultDestinationDir,
                        defaultDriveFolder = curState.config.defaultDriveFolder
                    )
                    val baseCalls = assistantMsg.toolCalls
                    val finalMsg = orchestrator.runAssistantTurn(
                        history = listOf(ChatMessage(role = MessageRole.user, content = intentPrompt)),
                        config = runConfig,
                        onEvent = { event ->
                            val updated = when (event) {
                                is OrchestratorEvent.UpdateAssistantMessage -> event.message
                                is OrchestratorEvent.FinishedAssistantMessage -> event.message
                            }
                            assistantMsg = assistantMsg.copy(
                                content = appendFooterOnce(updated.content, skillsFooter),
                                reasoning = updated.reasoning,
                                toolCalls = baseCalls + updated.toolCalls,
                                modelID = updated.modelID,
                                stats = updated.stats,
                                isStreaming = updated.isStreaming
                            )
                            updateAssistantMessageInState(assistantMsg)
                        },
                        onRequestApproval = { request ->
                            val deferred = CompletableDeferred<Boolean>()
                            val useOverlay = overlay != null && NovoBotAccessibilityService.instance?.isConnectionLive() == true
                            _uiState.update {
                                it.copy(
                                    pendingApproval = PendingApprovalPrompt(
                                        request = request,
                                        deferred = deferred,
                                        showingInOverlay = useOverlay
                                    )
                                )
                            }
                            if (useOverlay) {
                                overlay.showApprovalModal(
                                    title = if (request.serverName == "Phone-Use") {
                                        "Confirm Sensitive Phone Action?"
                                    } else {
                                        "Approve Tool Execution?"
                                    },
                                    subtitle = "${request.serverName} -> ${request.toolDisplayName}",
                                    riskSummary = request.riskSummary,
                                    argumentsJSON = request.argumentsJSON,
                                    onResult = { approved ->
                                        _uiState.update { cur ->
                                            if (cur.pendingApproval?.request?.toolCallID == request.toolCallID) {
                                                cur.copy(pendingApproval = null)
                                            } else cur
                                        }
                                        deferred.complete(approved)
                                    },
                                    onDisplayFailed = {
                                        _uiState.update { cur ->
                                            val pending = cur.pendingApproval
                                            if (pending?.request?.toolCallID == request.toolCallID) {
                                                cur.copy(pendingApproval = pending.copy(showingInOverlay = false))
                                            } else cur
                                        }
                                    }
                                )
                            }
                            try {
                                deferred.await()
                            } finally {
                                if (useOverlay) overlay.hideApprovalModal()
                            }
                        },
                        onStopRequestedFromOverlay = { stopGeneration() }
                    )
                    aiTurnSucceeded = !finalMsg.content.contains("Reached the maximum step limit")
                    assistantMsg = assistantMsg.copy(
                        content = appendFooterOnce(finalMsg.content, skillsFooter),
                        reasoning = finalMsg.reasoning,
                        toolCalls = baseCalls + finalMsg.toolCalls,
                        stats = finalMsg.stats,
                        isStreaming = false
                    )
                    updateAssistantMessageInState(assistantMsg)
                }
            } catch (e: CancellationException) {
                wasCancelled = true
                throw e
            } catch (e: Exception) {
                failedStepNote = "Error running automation: ${e.localizedMessage ?: e.message}"
            } finally {
                overlay?.hide()
                if (!aiTurnRan) {
                    val summary = if (failedStepNote != null) {
                        "Automation **${automation.name}** completed $completedCount/${automation.steps.size} steps.\n\n_${failedStepNote}_\n\n$skillsFooter"
                    } else {
                        "Automation **${automation.name}** finished ($completedCount/${automation.steps.size} steps completed).\n\n$skillsFooter"
                    }
                    assistantMsg = assistantMsg.copy(
                        content = summary,
                        isStreaming = false
                    )
                    updateAssistantMessageInState(assistantMsg)
                } else {
                    assistantMsg = assistantMsg.copy(isStreaming = false)
                    updateAssistantMessageInState(assistantMsg)
                }
                val succeeded = if (aiTurnRan) aiTurnSucceeded && !wasCancelled else failedStepNote == null && !wasCancelled
                if (!wasCancelled) {
                    if (succeeded) {
                        playCompletionDing()
                    }
                    if (hasPhoneSteps) {
                        overlay?.bringNovoBotToFront()
                    }
                }
                _uiState.update { cur ->
                    cur.copy(
                        isGenerating = false,
                        pendingApproval = null,
                        returnToChatEventCount = if (!wasCancelled) cur.returnToChatEventCount + 1 else cur.returnToChatEventCount
                    )
                }
                generationJob = null
                restoreChatToolSettingsSynchronously()
                cleanupTemporarilyConnectedMcpServers()
                persistCurrentIfSaved()
                if (fromSchedule) {
                    val statusText = when {
                        wasCancelled -> "Cancelled"
                        succeeded -> "Completed"
                        else -> "Failed: ${(failedStepNote ?: "Did not complete").take(120)}"
                    }
                    recordScheduledRunStatus(automation.id, statusText)
                }
                drainNextPendingScheduledAutomation()
            }
        }
    }

    fun setCompletionSound(uri: String?, title: String?) {
        updateConfig { it.copy(completionSoundUri = uri, completionSoundTitle = title) }
    }

    fun playCompletionDing() {
        runCatching {
            val saved = _uiState.value.config.completionSoundUri
            if (saved == COMPLETION_SOUND_MUTED) return
            val defaultUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val chosenUri = if (!saved.isNullOrBlank()) {
                runCatching { Uri.parse(saved) }.getOrNull() ?: defaultUri
            } else {
                defaultUri
            }
            val ringtone = chosenUri?.let { RingtoneManager.getRingtone(appContext, it) }
                ?: defaultUri?.let { RingtoneManager.getRingtone(appContext, it) }
            if (ringtone != null) {
                ringtone.play()
            } else {
                val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80)
                tone.startTone(ToneGenerator.TONE_PROP_ACK, 200)
                viewModelScope.launch {
                    kotlinx.coroutines.delay(350)
                    runCatching { tone.release() }
                }
            }
        }
    }

    private fun updateAssistantMessageInState(updated: ChatMessage) {
        _uiState.update { cur ->
            val newMsgs = cur.currentConversation.messages.map {
                if (it.id == updated.id) updated else it
            }
            cur.copy(
                currentConversation = cur.currentConversation.copy(
                    messages = newMsgs,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
        }
    }

    companion object {
        const val COMPLETION_SOUND_MUTED = "none"

        internal fun formatSkillsUsedLine(skills: List<SkillDefinition>): String =
            if (skills.isEmpty()) "Skills used: None"
            else "Skills used: ${skills.joinToString(", ") { it.name }}"

        internal fun appendFooterOnce(content: String, footer: String): String {
            if (footer.isBlank()) return content
            if (content.contains(footer)) return content
            return if (content.isBlank()) footer else "$content\n\n$footer"
        }
    }
}
