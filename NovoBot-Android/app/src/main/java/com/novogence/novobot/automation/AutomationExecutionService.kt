package com.novogence.novobot.automation

import android.app.KeyguardManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.ServiceCompat
import com.novogence.novobot.data.models.AutomationA2AHelper
import com.novogence.novobot.data.models.AutomationMcpHelper
import com.novogence.novobot.data.models.ChatMessage
import com.novogence.novobot.data.models.Conversation
import com.novogence.novobot.data.models.EffectiveAutomationA2AContext
import com.novogence.novobot.data.models.EffectiveAutomationMcpContext
import com.novogence.novobot.data.models.MessageRole
import com.novogence.novobot.data.models.SavedAutomation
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
import com.novogence.novobot.services.OpenAIClient
import com.novogence.novobot.services.OrchestratorEvent
import com.novogence.novobot.services.SkillManager
import com.novogence.novobot.services.a2a.A2AManager
import com.novogence.novobot.services.mcp.MCPManager
import com.novogence.novobot.viewmodel.AppViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foreground service that executes scheduled automations reliably in the background
 * (including when NovoBot is not in the foreground or the screen is off),
 * persists the resulting chat conversation to SQLite, and posts a completion notification.
 */
class AutomationExecutionService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<String>(Channel.UNLIMITED)
    private val pendingCount = AtomicInteger(0)
    @Volatile
    private var currentTaskCancelled = false
    private var workerStarted = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must promote to foreground immediately on every startForegroundService call (5s Android deadline).
        promoteToForeground("NovoBot Scheduled Task", "Preparing scheduled automation...")

        val automationId = intent?.getStringExtra(EXTRA_AUTOMATION_ID)
        if (automationId.isNullOrBlank()) {
            if (pendingCount.get() <= 0) {
                stopSelf()
            }
            return START_NOT_STICKY
        }

        ensureWorkerStarted()
        pendingCount.incrementAndGet()
        queue.trySend(automationId)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        queue.close()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun ensureWorkerStarted() {
        if (workerStarted) return
        workerStarted = true
        serviceScope.launch {
            for (automationId in queue) {
                try {
                    executeScheduledAutomation(automationId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Unhandled error executing scheduled automation $automationId", e)
                } finally {
                    if (pendingCount.decrementAndGet() <= 0) {
                        stopSelf()
                    }
                }
            }
        }
    }

    private fun promoteToForeground(title: String, text: String) {
        val notification = AutomationNotificationHelper.buildRunningNotification(
            context = applicationContext,
            title = title,
            contentText = text
        )
        val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(
                this,
                AutomationNotificationHelper.FOREGROUND_NOTIFICATION_ID,
                notification,
                serviceType
            )
        }.onFailure { e ->
            Log.e(TAG, "Failed to enter foreground state", e)
        }
    }

    private suspend fun executeScheduledAutomation(automationId: String) {
        val appContext = applicationContext
        val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = runCatching {
            powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NovoBot:ScheduledAutomationRun")
                ?.apply {
                    setReferenceCounted(false)
                    acquire(WAKE_LOCK_TIMEOUT_MS)
                }
        }.getOrNull()

        val automationStore = AutomationStore(appContext)
        val configStore = ConfigStore(appContext)
        val secretStore = SecretStore(appContext)
        val database = DatabaseManager(appContext)
        val openAIClient = OpenAIClient()
        val mcpManager = MCPManager()
        val a2aManager = A2AManager()
        val phoneUseExecutor = PhoneUseToolExecutor(appContext)

        currentTaskCancelled = false

        try {
            val automation = automationStore.loadAll().firstOrNull { it.id == automationId }
            if (automation == null) {
                Log.w(TAG, "Scheduled automation $automationId not found in store")
                return
            }

            promoteToForeground("Running: ${automation.name}", "Starting scheduled automation...")

            val config = configStore.load()
            ScrollConfig.setFraction(config.scrollDistanceFraction)
            ManualFocusConfig.enabled = config.manualFocusDialogEnabled

            val provider = config.defaultProviderID?.let { id -> config.providers.firstOrNull { it.id == id } }
                ?: config.providers.firstOrNull()
            val apiKey = provider?.let { secretStore.loadAPIKey(it.id) }
            var modelID = config.defaultModelID.orEmpty().trim()
            if (modelID.isEmpty() && provider != null) {
                val fetched = runCatching {
                    withTimeoutOrNull(15_000L) { openAIClient.fetchModels(provider, apiKey) }
                }.getOrNull()
                modelID = fetched?.models?.firstOrNull()?.id
                    ?: provider.manualModelIDs.firstOrNull { it.isNotBlank() }.orEmpty()
            }

            val availableSkills = withContext(Dispatchers.IO) {
                SkillManager.loadSkills(appContext, config.additionalSkillTreeUris)
            }
            val resolvedSkills = if (automation.hasSavedRunContext) {
                val savedSet = automation.skillIDs.toSet()
                availableSkills.filter { it.id in savedSet }
            } else {
                availableSkills.filter { it.id in config.defaultEnabledSkillIDs }
            }
            val skillsFooter = "_${AppViewModel.formatSkillsUsedLine(resolvedSkills)}_"

            val resolvedWebSearch = if (automation.hasSavedRunContext) {
                automation.webSearchEnabled
            } else {
                config.webSearchEnabledByDefault
            }

            val defaultEnabledMcpIDs = config.mcpServers.filter { it.enabled }.map { it.id }.toSet()
            val mcpContext = AutomationMcpHelper.resolveEffectiveMcpContext(
                automation = automation,
                configuredServers = config.mcpServers,
                currentChatActiveServerIDs = defaultEnabledMcpIDs
            )

            val serversToConnect = mcpContext.effectiveServerConfigs.filter { it.id in mcpContext.activeServerIDs }
            if (serversToConnect.isNotEmpty()) {
                promoteToForeground("Running: ${automation.name}", "Connecting MCP tools...")
                withTimeoutOrNull(20_000L) {
                    runCatching { mcpManager.syncServers(serversToConnect) }
                }
            }

            val defaultEnabledA2aIDs = config.a2aAgents.filter { it.enabled }.map { it.id }.toSet()
            val a2aContext = AutomationA2AHelper.resolveEffectiveA2AContext(
                automation = automation,
                configuredAgents = config.a2aAgents,
                currentChatActiveAgentIDs = defaultEnabledA2aIDs
            )

            val agentsToConnect = a2aContext.effectiveAgentConfigs.filter { it.id in a2aContext.activeAgentIDs }
            if (agentsToConnect.isNotEmpty()) {
                promoteToForeground("Running: ${automation.name}", "Discovering A2A agents...")
                withTimeoutOrNull(20_000L) {
                    runCatching { a2aManager.syncAgents(agentsToConnect) }
                }
            }

            val localFileService = LocalFileService(
                context = appContext,
                sourceDirProvider = { config.defaultSourceDir },
                destinationDirProvider = { config.defaultDestinationDir },
                defaultDriveFolderProvider = { config.defaultDriveFolder },
                enableScannedPdfOcrProvider = { config.generation.enableScannedPDFOCR }
            )
            val orchestrator = ChatOrchestrator(
                openAIClient = openAIClient,
                mcpManager = mcpManager,
                a2aManager = a2aManager,
                phoneUseExecutor = phoneUseExecutor,
                localFileService = localFileService
            )

            // Guard against attempting phone-use UI replay while the screen is locked or Accessibility is disabled.
            // Pure MCP / A2A step automations can run cleanly in the background even while the screen is locked.
            if (automation.hasPhoneUseSteps) {
                val keyguard = appContext.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                val screenLocked = keyguard?.isKeyguardLocked == true
                val accessibilityLive = NovoBotAccessibilityService.instance?.isConnectionLive() == true
                if (!accessibilityLive || screenLocked) {
                    val reason = when {
                        !accessibilityLive -> "Accessibility Service is not enabled; tap to open NovoBot and run."
                        else -> "Device screen was locked during scheduled phone-use task; tap to run now."
                    }
                    recordRunResult(
                        store = automationStore,
                        automationId = automation.id,
                        status = reason,
                        conversationId = null
                    )
                    AutomationNotificationHelper.showTapToRunNotification(
                        context = appContext,
                        automationId = automation.id,
                        automationName = automation.name,
                        reason = reason
                    )
                    AutomationRunCoordinator.notifyDataUpdated()
                    return
                }
            }

            val runOutcome = if (automation.steps.isEmpty()) {
                runPromptAutomation(
                    automation = automation,
                    provider = provider,
                    apiKey = apiKey,
                    modelID = modelID,
                    config = config,
                    resolvedSkills = resolvedSkills,
                    skillsFooter = skillsFooter,
                    resolvedWebSearch = resolvedWebSearch,
                    mcpContext = mcpContext,
                    a2aContext = a2aContext,
                    orchestrator = orchestrator
                )
            } else {
                runStepAutomation(
                    automation = automation,
                    provider = provider,
                    apiKey = apiKey,
                    modelID = modelID,
                    config = config,
                    resolvedSkills = resolvedSkills,
                    skillsFooter = skillsFooter,
                    resolvedWebSearch = resolvedWebSearch,
                    mcpContext = mcpContext,
                    a2aContext = a2aContext,
                    mcpManager = mcpManager,
                    a2aManager = a2aManager,
                    phoneUseExecutor = phoneUseExecutor,
                    orchestrator = orchestrator
                )
            }

            val savedConversation = Conversation(
                title = "Scheduled: ${automation.name}".take(80),
                isTemporary = false,
                providerID = provider?.id,
                modelID = modelID.ifBlank { null },
                messages = runOutcome.messages
            )
            runCatching { database.saveConversation(savedConversation) }

            recordRunResult(
                store = automationStore,
                automationId = automation.id,
                status = if (runOutcome.succeeded) "Completed" else "Failed: ${runOutcome.summary.take(120)}",
                conversationId = savedConversation.id
            )
            AutomationRunCoordinator.notifyDataUpdated()

            if (runOutcome.succeeded) {
                playCompletionDing(appContext, config.completionSoundUri)
            }

            AutomationNotificationHelper.showResultNotification(
                context = appContext,
                automationId = automation.id,
                automationName = automation.name,
                succeeded = runOutcome.succeeded,
                summaryText = runOutcome.summary,
                conversationId = savedConversation.id
            )
        } finally {
            runCatching { mcpManager.disconnectAll() }
            runCatching { a2aManager.disconnectAll() }
            runCatching {
                if (wakeLock?.isHeld == true) wakeLock.release()
            }
        }
    }

    private data class RunOutcome(
        val succeeded: Boolean,
        val summary: String,
        val messages: List<ChatMessage>
    )

    private suspend fun runPromptAutomation(
        automation: SavedAutomation,
        provider: com.novogence.novobot.data.models.APIProviderConfig?,
        apiKey: String?,
        modelID: String,
        config: com.novogence.novobot.data.models.AppConfig,
        resolvedSkills: List<com.novogence.novobot.data.models.SkillDefinition>,
        skillsFooter: String,
        resolvedWebSearch: Boolean,
        mcpContext: EffectiveAutomationMcpContext,
        a2aContext: EffectiveAutomationA2AContext,
        orchestrator: ChatOrchestrator
    ): RunOutcome {
        val prompt = automation.prompt.trim()
        if (prompt.isEmpty()) {
            return RunOutcome(
                succeeded = false,
                summary = "Automation has no prompt or steps to execute.",
                messages = emptyList()
            )
        }
        val userMsg = ChatMessage(role = MessageRole.user, content = prompt)
        if (provider == null || modelID.isBlank()) {
            val err = if (provider == null) {
                "No API provider configured in Settings."
            } else {
                "No default model configured for ${provider.name}."
            }
            val assistantMsg = ChatMessage(role = MessageRole.assistant, content = "_Error: ${err}_")
            return RunOutcome(succeeded = false, summary = err, messages = listOf(userMsg, assistantMsg))
        }

        val slashMatch = SkillManager.extractSlashInvokedSkill(prompt, resolvedSkills)
        val effectivePrompt = slashMatch?.second?.takeIf { it.isNotEmpty() } ?: prompt
        val effectiveUserMsg = userMsg.copy(content = effectivePrompt)

        val runConfig = ChatRunConfiguration(
            provider = provider,
            apiKey = apiKey,
            modelID = modelID,
            generation = config.generation,
            phoneUseEnabled = config.phoneUseEnabledByDefault &&
                NovoBotAccessibilityService.instance?.isConnectionLive() == true,
            phoneUseVisionScreenshots = config.phoneUseVisionScreenshots,
            webSearchEnabled = resolvedWebSearch,
            mcpServerConfigs = mcpContext.effectiveServerConfigs,
            activeMCPServerIDs = mcpContext.activeServerIDs,
            a2aAgentConfigs = a2aContext.effectiveAgentConfigs,
            activeA2AAgentIDs = a2aContext.activeAgentIDs,
            activeSkills = resolvedSkills,
            defaultSourceDir = config.defaultSourceDir,
            defaultDestinationDir = config.defaultDestinationDir,
            defaultDriveFolder = config.defaultDriveFolder
        )

        return try {
            promoteToForeground("Running: ${automation.name}", "Executing prompt with $modelID...")
            val finalMsg = orchestrator.runAssistantTurn(
                history = listOf(effectiveUserMsg),
                config = runConfig,
                onEvent = { event ->
                    if (event is OrchestratorEvent.UpdateAssistantMessage) {
                        val activeTool = event.message.toolCalls.lastOrNull { it.status == ToolCallStatus.running }
                        if (activeTool != null) {
                            promoteToForeground("Running: ${automation.name}", "Tool: ${activeTool.displayName}")
                        }
                    }
                },
                onRequestApproval = { request ->
                    requestApprovalFromOverlayIfAvailable(
                        title = if (request.serverName == "Phone-Use") {
                            "Confirm Sensitive Phone Action?"
                        } else {
                            "Approve Tool Execution?"
                        },
                        subtitle = "${request.serverName} -> ${request.toolDisplayName}",
                        riskSummary = request.riskSummary,
                        argumentsJSON = request.argumentsJSON
                    )
                },
                onStopRequestedFromOverlay = {
                    currentTaskCancelled = true
                }
            )
            val withFooter = finalMsg.copy(
                content = AppViewModel.appendFooterOnce(finalMsg.content, skillsFooter),
                isStreaming = false
            )
            val succeeded = !currentTaskCancelled &&
                withFooter.content.isNotBlank() &&
                !withFooter.content.contains("Reached the maximum step limit")
            RunOutcome(
                succeeded = succeeded,
                summary = finalMsg.content.trim().ifBlank { "Completed." },
                messages = listOf(effectiveUserMsg, withFooter)
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val err = ApiErrorFormatter.formatThrowable(e)
            val assistantMsg = ChatMessage(
                role = MessageRole.assistant,
                content = "_Error: ${err}_\n\n$skillsFooter",
                isStreaming = false
            )
            RunOutcome(succeeded = false, summary = err, messages = listOf(effectiveUserMsg, assistantMsg))
        }
    }

    private suspend fun runStepAutomation(
        automation: SavedAutomation,
        provider: com.novogence.novobot.data.models.APIProviderConfig?,
        apiKey: String?,
        modelID: String,
        config: com.novogence.novobot.data.models.AppConfig,
        resolvedSkills: List<com.novogence.novobot.data.models.SkillDefinition>,
        skillsFooter: String,
        resolvedWebSearch: Boolean,
        mcpContext: EffectiveAutomationMcpContext,
        a2aContext: EffectiveAutomationA2AContext,
        mcpManager: MCPManager,
        a2aManager: A2AManager,
        phoneUseExecutor: PhoneUseToolExecutor,
        orchestrator: ChatOrchestrator
    ): RunOutcome {
        val hasPhoneSteps = automation.hasPhoneUseSteps
        if (hasPhoneSteps) {
            phoneUseExecutor.resetSession()
        }
        val overlay = if (hasPhoneSteps) NovoBotAccessibilityService.instance?.overlay else null
        if (overlay != null) {
            overlay.onStopRequested = { currentTaskCancelled = true }
            overlay.show("Scheduled: ${automation.name}")
        }

        val userMsg = ChatMessage(role = MessageRole.user, content = "Run scheduled automation: ${automation.name}")
        val toolCalls = mutableListOf<ToolCallRecord>()
        var completedCount = 0
        var failedStepNote: String? = null
        val replayedStepOutputs = mutableListOf<String>()
        var finalAssistantMsg: ChatMessage? = null
        var aiTurnSucceeded = false

        try {
            for ((idx, step) in automation.steps.withIndex()) {
                if (currentTaskCancelled) {
                    failedStepNote = "Stopped by user."
                    break
                }
                val callID = "sched_${automation.id.take(6)}_$idx"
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

                if (riskReason != null) {
                    val approved = requestApprovalFromOverlayIfAvailable(
                        title = when {
                            isA2aStep -> "Approve A2A Agent Delegation?"
                            isMcpStep -> "Approve MCP Automation Step?"
                            else -> "Confirm Sensitive Automation Step?"
                        },
                        subtitle = "${automation.name} -> ${step.displayName}",
                        riskSummary = riskReason,
                        argumentsJSON = step.argumentsJSON
                    )
                    if (!approved) {
                        toolCalls.add(
                            record.copy(
                                status = ToolCallStatus.rejected,
                                isError = true,
                                output = "Step requires approval (declined or screen unavailable)."
                            )
                        )
                        failedStepNote = "Stopped at step ${idx + 1} (${step.displayName}): approval required."
                        break
                    }
                }

                val start = System.currentTimeMillis()
                val statusLabel = "Step ${idx + 1}/${automation.steps.size}: ${step.displayName}"
                promoteToForeground("Running: ${automation.name}", statusLabel)
                overlay?.updateStatus(statusLabel)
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
                toolCalls.add(record)
                if (stepOutput.isNotBlank()) {
                    replayedStepOutputs.add("[Step ${idx + 1} - ${step.displayName} ($stepSource)]\n${stepOutput.take(3000)}")
                }
                if (stepIsError) {
                    failedStepNote = "Stopped at step ${idx + 1} (${step.displayName}): ${stepOutput.lineSequence().firstOrNull().orEmpty()}"
                    break
                }
                completedCount += 1
            }

            if (!currentTaskCancelled && automation.prompt.isNotBlank() && provider != null && modelID.isNotBlank()) {
                promoteToForeground("Running: ${automation.name}", "Completing with $modelID...")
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
                    appendLine()
                    if (failedStepNote != null) {
                        append("Recover from the failure using available tools if needed and complete the user's original request.")
                    } else {
                        append("Fulfill the user's original request now based on the replayed outputs above. Only call additional tools if further steps are still needed.")
                    }
                }
                val runConfig = ChatRunConfiguration(
                    provider = provider,
                    apiKey = apiKey,
                    modelID = modelID,
                    generation = config.generation,
                    phoneUseEnabled = hasPhoneSteps &&
                        NovoBotAccessibilityService.instance?.isConnectionLive() == true,
                    phoneUseVisionScreenshots = config.phoneUseVisionScreenshots,
                    webSearchEnabled = resolvedWebSearch,
                    mcpServerConfigs = mcpContext.effectiveServerConfigs,
                    activeMCPServerIDs = mcpContext.activeServerIDs,
                    a2aAgentConfigs = a2aContext.effectiveAgentConfigs,
                    activeA2AAgentIDs = a2aContext.activeAgentIDs,
                    activeSkills = resolvedSkills,
                    defaultSourceDir = config.defaultSourceDir,
                    defaultDestinationDir = config.defaultDestinationDir,
                    defaultDriveFolder = config.defaultDriveFolder
                )
                val finalMsg = orchestrator.runAssistantTurn(
                    history = listOf(ChatMessage(role = MessageRole.user, content = intentPrompt)),
                    config = runConfig,
                    onEvent = {},
                    onRequestApproval = { request ->
                        requestApprovalFromOverlayIfAvailable(
                            title = if (request.serverName == "Phone-Use") {
                                "Confirm Sensitive Phone Action?"
                            } else {
                                "Approve Tool Execution?"
                            },
                            subtitle = "${request.serverName} -> ${request.toolDisplayName}",
                            riskSummary = request.riskSummary,
                            argumentsJSON = request.argumentsJSON
                        )
                    },
                    onStopRequestedFromOverlay = { currentTaskCancelled = true }
                )
                aiTurnSucceeded = !currentTaskCancelled &&
                    !finalMsg.content.contains("Reached the maximum step limit")
                finalAssistantMsg = finalMsg.copy(
                    content = AppViewModel.appendFooterOnce(finalMsg.content, skillsFooter),
                    toolCalls = toolCalls + finalMsg.toolCalls,
                    isStreaming = false
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failedStepNote = "Error running automation: ${e.localizedMessage ?: e.message}"
        } finally {
            overlay?.hide()
        }

        val assistantMsg = finalAssistantMsg ?: ChatMessage(
            role = MessageRole.assistant,
            content = if (failedStepNote != null) {
                "Automation **${automation.name}** completed $completedCount/${automation.steps.size} steps.\n\n_${failedStepNote}_\n\n$skillsFooter"
            } else {
                "Automation **${automation.name}** finished ($completedCount/${automation.steps.size} steps completed).\n\n$skillsFooter"
            },
            toolCalls = toolCalls,
            isStreaming = false
        )
        val succeeded = if (finalAssistantMsg != null) aiTurnSucceeded else failedStepNote == null && !currentTaskCancelled
        val summary = if (finalAssistantMsg != null) {
            finalAssistantMsg.content.trim()
        } else {
            failedStepNote ?: "Completed $completedCount/${automation.steps.size} steps."
        }
        return RunOutcome(succeeded = succeeded, summary = summary, messages = listOf(userMsg, assistantMsg))
    }

    private suspend fun requestApprovalFromOverlayIfAvailable(
        title: String,
        subtitle: String,
        riskSummary: String?,
        argumentsJSON: String
    ): Boolean {
        val service = NovoBotAccessibilityService.instance
        if (service == null || !service.isConnectionLive()) return false
        val overlay = service.overlay ?: return false

        val deferred = CompletableDeferred<Boolean>()
        overlay.showApprovalModal(
            title = title,
            subtitle = subtitle,
            riskSummary = riskSummary,
            argumentsJSON = argumentsJSON,
            onResult = { approved -> deferred.complete(approved) },
            onDisplayFailed = { deferred.complete(false) }
        )
        return try {
            withTimeoutOrNull(APPROVAL_TIMEOUT_MS) { deferred.await() } ?: false
        } finally {
            overlay.hideApprovalModal()
        }
    }

    private suspend fun recordRunResult(
        store: AutomationStore,
        automationId: String,
        status: String,
        conversationId: String?
    ) {
        val now = System.currentTimeMillis()
        runCatching {
            store.updateAll { all ->
                all.map { item ->
                    if (item.id == automationId) {
                        item.copy(
                            lastRunEpochMs = now,
                            lastRunStatus = status,
                            lastRunConversationId = conversationId ?: item.lastRunConversationId
                        )
                    } else {
                        item
                    }
                }
            }
        }
    }

    private suspend fun playCompletionDing(context: Context, completionSoundUri: String?) {
        runCatching {
            if (completionSoundUri == AppViewModel.COMPLETION_SOUND_MUTED) return
            val defaultUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val chosenUri = if (!completionSoundUri.isNullOrBlank()) {
                runCatching { Uri.parse(completionSoundUri) }.getOrNull() ?: defaultUri
            } else {
                defaultUri
            }
            val ringtone = chosenUri?.let { RingtoneManager.getRingtone(context, it) }
                ?: defaultUri?.let { RingtoneManager.getRingtone(context, it) }
            if (ringtone != null) {
                ringtone.play()
            } else {
                val tone = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80)
                tone.startTone(ToneGenerator.TONE_PROP_ACK, 200)
                delay(350)
                runCatching { tone.release() }
            }
        }
    }

    companion object {
        private const val TAG = "AutomationExecService"
        const val EXTRA_AUTOMATION_ID = "com.novogence.novobot.EXTRA_SERVICE_AUTOMATION_ID"
        private const val WAKE_LOCK_TIMEOUT_MS = 15L * 60L * 1000L
        private const val APPROVAL_TIMEOUT_MS = 60L * 1000L

        fun createIntent(context: Context, automationId: String): Intent =
            Intent(context, AutomationExecutionService::class.java).apply {
                putExtra(EXTRA_AUTOMATION_ID, automationId)
            }
    }
}
