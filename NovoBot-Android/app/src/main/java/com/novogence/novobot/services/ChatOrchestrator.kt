package com.novogence.novobot.services

import com.novogence.novobot.data.models.A2AAgentConfig
import com.novogence.novobot.data.models.APIProviderConfig
import com.novogence.novobot.data.models.AppConfig
import com.novogence.novobot.data.models.ChatMessage
import com.novogence.novobot.data.models.GenerationSettings
import com.novogence.novobot.data.models.MCPServerConfig
import com.novogence.novobot.data.models.MessageRole
import com.novogence.novobot.data.models.MessageStats
import com.novogence.novobot.data.models.ReasoningLevel
import com.novogence.novobot.data.models.SkillDefinition
import com.novogence.novobot.data.models.ToolCallRecord
import com.novogence.novobot.data.models.ToolCallStatus
import com.novogence.novobot.phoneuse.agent.PhoneUsePrompt
import com.novogence.novobot.phoneuse.agent.PhoneUseToolExecutor
import com.novogence.novobot.phoneuse.service.NovoBotAccessibilityService
import com.novogence.novobot.services.a2a.A2AApprovalRequest
import com.novogence.novobot.services.a2a.A2AManager
import com.novogence.novobot.services.mcp.MCPManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

data class ToolApprovalRequest(
    val toolCallID: String,
    val toolDisplayName: String,
    val serverName: String,
    val argumentsJSON: String,
    val riskSummary: String? = null
)

sealed class OrchestratorEvent {
    data class UpdateAssistantMessage(val message: ChatMessage) : OrchestratorEvent()
    data class FinishedAssistantMessage(val message: ChatMessage) : OrchestratorEvent()
}

data class ChatRunConfiguration(
    val provider: APIProviderConfig,
    val apiKey: String?,
    val modelID: String,
    val generation: GenerationSettings,
    val phoneUseEnabled: Boolean,
    val phoneUseVisionScreenshots: Boolean = true,
    val webSearchEnabled: Boolean = false,
    val mcpServerConfigs: List<MCPServerConfig>,
    val activeMCPServerIDs: Set<String>,
    val a2aAgentConfigs: List<A2AAgentConfig> = emptyList(),
    val activeA2AAgentIDs: Set<String> = emptySet(),
    val activeSkills: List<SkillDefinition> = emptyList(),
    val defaultSourceDir: String = AppConfig.DEFAULT_SOURCE_DIR,
    val defaultDestinationDir: String = AppConfig.DEFAULT_DESTINATION_DIR,
    val defaultDriveFolder: String = AppConfig.DEFAULT_DRIVE_FOLDER
)

private data class ToolExecResult(
    val output: String,
    val isError: Boolean,
    val screenshotBase64: String? = null,
    val replayArgumentsJSON: String? = null,
    val fileRef: LocalFileReference? = null
)

internal data class PartialToolCall(
    var id: String = "",
    var name: String = "",
    var arguments: String = ""
)

class ChatOrchestrator(
    private val openAIClient: OpenAIClient = OpenAIClient(),
    private val mcpManager: MCPManager = MCPManager(),
    private val a2aManager: A2AManager = A2AManager(),
    private val phoneUseExecutor: PhoneUseToolExecutor? = null,
    private val searchService: DuckDuckGoSearchService = DuckDuckGoSearchService(),
    private val localFileService: LocalFileService? = null
) {
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    suspend fun runAssistantTurn(
        history: List<ChatMessage>,
        config: ChatRunConfiguration,
        onEvent: suspend (OrchestratorEvent) -> Unit,
        onRequestApproval: suspend (ToolApprovalRequest) -> Boolean,
        onStopRequestedFromOverlay: (() -> Unit)? = null
    ): ChatMessage {
        var assistantMessage = ChatMessage(
            role = MessageRole.assistant,
            content = "",
            reasoning = "",
            toolCalls = emptyList(),
            modelID = config.modelID,
            isStreaming = true
        )
        onEvent(OrchestratorEvent.UpdateAssistantMessage(assistantMessage))

        val tools = mutableListOf<OpenAIToolSchema>()
        if (config.webSearchEnabled) {
            tools.addAll(DuckDuckGoSearchService.toolSchemas)
        }
        if (localFileService != null) {
            tools.addAll(LocalFileUtils.toolSchemas)
        }
        val phoneUseActive = config.phoneUseEnabled && phoneUseExecutor != null
        if (phoneUseActive) {
            phoneUseExecutor?.resetSession()
            // Preserve OAuth/auth URLs returned by MCP tools in recent history messages so a
            // follow-up `request_user_login` call still displays a clickable link.
            history.takeLast(4).forEach { msg ->
                msg.toolCalls.forEach { tc ->
                    tc.output?.takeIf { it.isNotBlank() }?.let { out ->
                        phoneUseExecutor?.recordObservedAuthUrlsFromText(out, includeAnyHttpUrl = false)
                    }
                }
                if (msg.role == MessageRole.assistant && msg.content.isNotBlank()) {
                    phoneUseExecutor?.recordObservedAuthUrlsFromText(msg.content, includeAnyHttpUrl = false)
                }
            }
            tools.addAll(PhoneUseToolExecutor.toolSchemas)
        }
        val mcpTools = mcpManager.enabledToolDefinitions(
            configs = config.mcpServerConfigs,
            selectedServerIDs = config.activeMCPServerIDs
        )
        for (mcpTool in mcpTools) {
            if (localFileService != null &&
                (DriveDownloadUtils.isRemoteDriveDownloadTool(mcpTool.name) ||
                    DriveDownloadUtils.isGetDriveDownloadUrlTool(mcpTool.name))
            ) {
                continue
            }
            tools.add(
                OpenAIToolSchema(
                    name = mcpTool.qualifiedName,
                    description = "[${mcpTool.serverName}] ${mcpTool.description}",
                    parameters = mcpTool.inputSchema
                )
            )
        }
        val a2aTools = a2aManager.enabledToolDefinitions(
            configs = config.a2aAgentConfigs,
            selectedAgentIDs = config.activeA2AAgentIDs
        )
        for (a2aTool in a2aTools) {
            tools.add(a2aTool.schema)
        }

        val dateTimeContext = formatCurrentDateTimeContext()
        val skillsContext = SkillManager.formatSkillsForSystemPrompt(config.activeSkills)
        val a2aContext = A2AManager.formatA2ASystemContext(a2aTools)
        val localFilesContext = if (localFileService != null) {
            LocalFileUtils.buildRoutingInstructions(
                defaultSourceDir = localFileService.resolveSourceDir(),
                defaultDestinationDir = localFileService.resolveDestinationDir(),
                allFilesAccessGranted = localFileService.hasAllFilesAccess(),
                defaultDriveFolder = localFileService.resolveDriveFolder()
            )
        } else {
            null
        }
        val phoneContext = if (phoneUseActive) PhoneUsePrompt.INSTRUCTIONS else null
        val combinedExtra = listOfNotNull(dateTimeContext, skillsContext, a2aContext, localFilesContext, phoneContext)
            .joinToString("\n\n").ifBlank { null }

        val apiMessages = OpenAIClient.buildAPIMessages(
            messages = history,
            systemPrompt = config.generation.systemPrompt,
            extraSystemContext = combinedExtra
        ).toMutableList()

        var useTools = tools.isNotEmpty()
        var useVision = config.phoneUseVisionScreenshots
        var includeStreamOptions = true
        var activeGeneration = config.generation
        val maxIterations = config.generation.maxToolIterations.coerceAtLeast(1)
        var showedOverlay = false
        var lastVisionMsgIndex: Int? = null
        var retryBudget = MAX_COMPAT_RETRIES
        var emptyOrTruncatedNudges = 0
        var ranPhoneToolThisRun = false
        var finishedNormally = false
        var lastKnownUserGoogleEmail: String? = history.asReversed()
            .flatMap { it.toolCalls.asReversed() }
            .firstNotNullOfOrNull { LocalFileUtils.extractUserGoogleEmailFromJson(it.argumentsJSON) }
        var totalPromptTokens = 0
        var sawPromptTokens = false
        var totalCompletionTokens = 0
        var sawCompletionTokens = false
        var totalReasoningTokens = 0
        var totalOutputTokens = 0
        var anyTokensEstimated = false
        var latestPrefillTps: Double? = null
        var latestDecodeTps: Double? = null
        var latestTtftMs: Long? = null

        val overlay = NovoBotAccessibilityService.instance?.overlay
        if (overlay != null && onStopRequestedFromOverlay != null) {
            overlay.onStopRequested = onStopRequestedFromOverlay
        }

        try {
            var iteration = 0
            while (iteration < maxIterations) {
                if (!currentCoroutineContext().isActive) break

                val turnContent = StringBuilder()
                val turnReasoning = StringBuilder()
                val thinkSplitter = ThinkTagStreamSplitter()
                val partialCalls = linkedMapOf<Int, PartialToolCall>()
                var lastFinishReason: String? = null

                val contentPrefix = if (assistantMessage.content.isEmpty()) "" else assistantMessage.content + "\n\n"
                val reasoningPrefix = if (assistantMessage.reasoning.isEmpty()) "" else assistantMessage.reasoning + "\n\n"

                var shouldRetry = false
                val turnStartNs = System.nanoTime()
                var firstTokenNs: Long? = null
                var lastTokenNs: Long? = null
                var turnUsage: StreamUsageStats? = null
                try {
                    openAIClient.streamChatCompletion(
                        provider = config.provider,
                        apiKey = config.apiKey,
                        modelID = config.modelID,
                        apiMessages = apiMessages,
                        tools = if (useTools) tools else emptyList(),
                        generation = activeGeneration,
                        includeStreamOptions = includeStreamOptions
                    ).collect { delta ->
                        if (!currentCoroutineContext().isActive) return@collect
                        val hasToken = !delta.content.isNullOrEmpty() || !delta.reasoning.isNullOrEmpty() || delta.toolCalls.isNotEmpty()
                        if (hasToken) {
                            val nowNs = System.nanoTime()
                            if (firstTokenNs == null) firstTokenNs = nowNs
                            lastTokenNs = nowNs
                        }
                        delta.usageStats?.let { u ->
                            turnUsage = StreamUsageStats(
                                promptTokens = u.promptTokens ?: turnUsage?.promptTokens,
                                completionTokens = u.completionTokens ?: turnUsage?.completionTokens,
                                reasoningTokens = u.reasoningTokens ?: turnUsage?.reasoningTokens,
                                prefillTokensPerSec = u.prefillTokensPerSec ?: turnUsage?.prefillTokensPerSec,
                                decodeTokensPerSec = u.decodeTokensPerSec ?: turnUsage?.decodeTokensPerSec,
                                timeToFirstTokenMs = u.timeToFirstTokenMs ?: turnUsage?.timeToFirstTokenMs
                            )
                        }
                        delta.finishReason?.takeIf { it.isNotEmpty() }?.let {
                            lastFinishReason = it
                        }
                        delta.reasoning?.takeIf { it.isNotEmpty() }?.let {
                            turnReasoning.append(it)
                        }
                        delta.content?.takeIf { it.isNotEmpty() }?.let { c ->
                            val (splitContent, splitReasoning) = thinkSplitter.append(c)
                            turnContent.append(splitContent)
                            turnReasoning.append(splitReasoning)
                        }
                        for (tc in delta.toolCalls) {
                            val current = partialCalls[tc.index]
                            if (current != null && !tc.id.isNullOrEmpty() && current.id.isNotEmpty() && tc.id != current.id) {
                                // Some local OpenAI-compatible servers reuse index=0 for sequential calls with new ids.
                                val nextKey = (partialCalls.keys.maxOrNull() ?: 0) + 1
                                partialCalls[nextKey] = PartialToolCall(
                                    id = tc.id,
                                    name = tc.name.orEmpty(),
                                    arguments = tc.argumentsChunk.orEmpty()
                                )
                            } else {
                                val target = partialCalls.getOrPut(tc.index) { PartialToolCall() }
                                tc.id?.takeIf { it.isNotEmpty() }?.let { target.id = it }
                                tc.name?.takeIf { it.isNotEmpty() }?.let { chunk ->
                                    if (target.name.isEmpty() || chunk != target.name) {
                                        target.name += chunk
                                    }
                                }
                                tc.argumentsChunk?.takeIf { it.isNotEmpty() }?.let { target.arguments += it }
                            }
                        }
                        val rawDisplay = contentPrefix + turnContent.toString()
                        assistantMessage = assistantMessage.copy(
                            content = stripToolCallTags(rawDisplay),
                            reasoning = reasoningPrefix + turnReasoning.toString()
                        )
                        onEvent(OrchestratorEvent.UpdateAssistantMessage(assistantMessage))
                    }

                    val (flushedContent, flushedReasoning) = thinkSplitter.flush()
                    turnContent.append(flushedContent)
                    turnReasoning.append(flushedReasoning)

                    // Accumulate per-turn token counts & prefill/decode speeds (server-reported first,
                    // with wall-clock TTFT/decode fallbacks when only `usage` counts are returned).
                    val u = turnUsage
                    val ttftMs = u?.timeToFirstTokenMs ?: firstTokenNs?.let { (it - turnStartNs) / 1_000_000L }
                    val decodeMs = if (firstTokenNs != null && lastTokenNs != null && lastTokenNs!! > firstTokenNs!!) {
                        (lastTokenNs!! - firstTokenNs!!) / 1_000_000L
                    } else null
                    if (ttftMs != null && ttftMs >= 0L) latestTtftMs = ttftMs

                    val turnPrompt = u?.promptTokens
                    val turnCompletion = u?.completionTokens
                    if (turnPrompt != null && turnPrompt > 0) {
                        sawPromptTokens = true
                        totalPromptTokens += turnPrompt
                    }
                    if (turnCompletion != null && turnCompletion > 0) {
                        sawCompletionTokens = true
                        totalCompletionTokens += turnCompletion
                        if (u.reasoningTokens != null) {
                            val rTok = u.reasoningTokens.coerceIn(0, turnCompletion)
                            totalReasoningTokens += rTok
                            totalOutputTokens += (turnCompletion - rTok).coerceAtLeast(0)
                        } else if (turnReasoning.isNotEmpty()) {
                            val rLen = turnReasoning.length
                            val toolLen = partialCalls.values.sumOf { it.name.length + it.arguments.length }
                            val oLen = turnContent.length + toolLen
                            val totalLen = (rLen + oLen).coerceAtLeast(1)
                            val estR = Math.round(turnCompletion * (rLen.toDouble() / totalLen)).toInt().coerceIn(0, turnCompletion)
                            totalReasoningTokens += estR
                            totalOutputTokens += (turnCompletion - estR).coerceAtLeast(0)
                            anyTokensEstimated = true
                        } else {
                            totalOutputTokens += turnCompletion
                        }
                    }

                    val turnPrefillTps = u?.prefillTokensPerSec
                        ?: if (turnPrompt != null && turnPrompt > 0 && ttftMs != null && ttftMs >= 10L) {
                            turnPrompt / (ttftMs / 1000.0)
                        } else null
                    val turnDecodeTps = u?.decodeTokensPerSec
                        ?: if (turnCompletion != null && turnCompletion > 0 && decodeMs != null && decodeMs >= 50L) {
                            turnCompletion / (decodeMs / 1000.0)
                        } else null
                    if (turnPrefillTps != null && turnPrefillTps.isFinite() && turnPrefillTps > 0.0) {
                        latestPrefillTps = turnPrefillTps
                    }
                    if (turnDecodeTps != null && turnDecodeTps.isFinite() && turnDecodeTps > 0.0) {
                        latestDecodeTps = turnDecodeTps
                    }

                    val currentStats = if (sawPromptTokens || sawCompletionTokens || latestPrefillTps != null || latestDecodeTps != null) {
                        MessageStats(
                            promptTokens = if (sawPromptTokens) totalPromptTokens else null,
                            reasoningTokens = if (sawCompletionTokens) totalReasoningTokens else null,
                            outputTokens = if (sawCompletionTokens) totalOutputTokens else null,
                            completionTokens = if (sawCompletionTokens) totalCompletionTokens else null,
                            prefillTokensPerSec = latestPrefillTps,
                            decodeTokensPerSec = latestDecodeTps,
                            timeToFirstTokenMs = latestTtftMs,
                            tokensEstimated = anyTokensEstimated
                        )
                    } else {
                        null
                    }

                    assistantMessage = assistantMessage.copy(
                        content = stripToolCallTags(contentPrefix + turnContent.toString()),
                        reasoning = reasoningPrefix + turnReasoning.toString(),
                        stats = currentStats
                    )
                    onEvent(OrchestratorEvent.UpdateAssistantMessage(assistantMessage))
                } catch (err: OpenAIClientException.HttpError) {
                    if (retryBudget > 0 && includeStreamOptions && err.looksLikeUnsupportedStreamOptionsError) {
                        retryBudget -= 1
                        includeStreamOptions = false
                        shouldRetry = true
                    } else if (retryBudget > 0 && activeGeneration.reasoningLevel != ReasoningLevel.AUTO && err.looksLikeUnsupportedReasoningError) {
                        retryBudget -= 1
                        activeGeneration = activeGeneration.copy(reasoningLevel = ReasoningLevel.AUTO)
                        shouldRetry = true
                    } else if (retryBudget > 0 && useVision && err.looksLikeUnsupportedImageError) {
                        // Local model is likely text-only: strip image attachments and continue seamlessly.
                        retryBudget -= 1
                        useVision = false
                        stripScreenshotMessages(apiMessages)
                        lastVisionMsgIndex = null
                        shouldRetry = true
                    } else if (retryBudget > 0 && useTools && err.looksLikeUnsupportedToolsError && iteration == 0) {
                        retryBudget -= 1
                        useTools = false
                        shouldRetry = true
                        if (config.webSearchEnabled && config.generation.preFetchWebSearchFallback) {
                            val latestPrompt = history.lastOrNull { it.role == MessageRole.user }?.content?.trim().orEmpty()
                            if (latestPrompt.isNotEmpty()) {
                                val callID = "fallback_web_search_${UUID.randomUUID().toString().take(8)}"
                                val query = latestPrompt.take(240)
                                val argsJSON = buildJsonObject { put("query", JsonPrimitive(query)) }.toString()
                                var record = ToolCallRecord(
                                    id = callID,
                                    toolName = DuckDuckGoSearchService.SEARCH_TOOL_NAME,
                                    displayName = "web_search (auto-fallback)",
                                    source = "DuckDuckGo",
                                    argumentsJSON = argsJSON,
                                    status = ToolCallStatus.running
                                )
                                assistantMessage = assistantMessage.copy(toolCalls = assistantMessage.toolCalls + record)
                                onEvent(OrchestratorEvent.UpdateAssistantMessage(assistantMessage))
                                val start = System.currentTimeMillis()
                                try {
                                    val results = searchService.search(query, maxResults = 5)
                                    val formatted = searchService.formatSearchResults(results, query)
                                    record = record.copy(
                                        output = formatted,
                                        status = ToolCallStatus.completed,
                                        durationMs = (System.currentTimeMillis() - start).toInt()
                                    )
                                    val webContext = "Use the following up-to-date DuckDuckGo web search results to answer accurately and cite URLs when helpful:\n\n$formatted"
                                    val mergedExtra = listOfNotNull(combinedExtra, webContext).joinToString("\n\n")
                                    val rebuilt = OpenAIClient.buildAPIMessages(
                                        messages = history,
                                        systemPrompt = config.generation.systemPrompt,
                                        extraSystemContext = mergedExtra
                                    )
                                    apiMessages.clear()
                                    apiMessages.addAll(rebuilt)
                                } catch (searchErr: Exception) {
                                    record = record.copy(
                                        output = "Web search failed: ${searchErr.localizedMessage ?: searchErr.message}",
                                        isError = true,
                                        status = ToolCallStatus.failed,
                                        durationMs = (System.currentTimeMillis() - start).toInt()
                                    )
                                }
                                assistantMessage = assistantMessage.copy(
                                    toolCalls = assistantMessage.toolCalls.map { if (it.id == callID) record else it }
                                )
                                onEvent(OrchestratorEvent.UpdateAssistantMessage(assistantMessage))
                            }
                        }
                    } else {
                        throw err
                    }
                }

                if (shouldRetry) {
                    // Do not burn a step iteration slot on automatic compatibility retries.
                    continue
                }

                if (!currentCoroutineContext().isActive) break

                val nativeCalls = partialCalls.keys.sorted()
                    .mapNotNull { partialCalls[it] }
                    .filter { it.name.isNotEmpty() }
                val rawTurnText = turnContent.toString()
                val recoveredCalls = if (nativeCalls.isEmpty() && rawTurnText.contains("<tool_call", ignoreCase = true)) {
                    extractXmlToolCalls(rawTurnText)
                } else {
                    emptyList()
                }
                val orderedCalls = nativeCalls.ifEmpty { recoveredCalls }
                val cleanTurnText = stripToolCallTags(rawTurnText)
                if (orderedCalls.isEmpty()) {
                    val emptyReply = cleanTurnText.isBlank()
                    val truncated = lastFinishReason.equals("length", ignoreCase = true)
                    if (ranPhoneToolThisRun && (emptyReply || truncated) && emptyOrTruncatedNudges < MAX_NUDGES) {
                        emptyOrTruncatedNudges += 1
                        val nudge = if (truncated) {
                            "Your previous response was cut off before completing. Continue with the next required tool call, or summarize if every step is already done."
                        } else {
                            "Continue executing the remaining steps of the user's request using the phone-use tools, or summarize if every step is already complete."
                        }
                        if (cleanTurnText.isNotEmpty()) {
                            apiMessages.add(buildJsonObject {
                                put("role", JsonPrimitive("assistant"))
                                put("content", JsonPrimitive(cleanTurnText))
                            })
                        }
                        apiMessages.add(buildJsonObject {
                            put("role", JsonPrimitive("user"))
                            put("content", JsonPrimitive(nudge))
                        })
                        iteration += 1
                        continue
                    }
                    finishedNormally = true
                    break
                }

                val resolvedCalls = orderedCalls.mapIndexed { idx, raw ->
                    val callID = raw.id.ifEmpty { "call_${iteration}_${idx}_${UUID.randomUUID().toString().take(6)}" }
                    val args = raw.arguments.trim().ifEmpty { "{}" }
                    Triple(callID, raw.name, args)
                }

                apiMessages.add(buildJsonObject {
                    put("role", JsonPrimitive("assistant"))
                    if (cleanTurnText.isEmpty()) {
                        put("content", JsonNull)
                    } else {
                        put("content", JsonPrimitive(cleanTurnText))
                    }
                    put("tool_calls", buildJsonArray {
                        for ((callID, name, args) in resolvedCalls) {
                            add(buildJsonObject {
                                put("id", JsonPrimitive(callID))
                                put("type", JsonPrimitive("function"))
                                put("function", buildJsonObject {
                                    put("name", JsonPrimitive(name))
                                    put("arguments", JsonPrimitive(args))
                                })
                            })
                        }
                    })
                })

                var latestScreenshotBase64: String? = null
                val anyScreenToolInTurn = resolvedCalls.any { (_, name, _) ->
                    name in SCREEN_RETURNING_TOOLS
                }
                if (anyScreenToolInTurn) {
                    compactOlderScreenToolMessages(apiMessages)
                }

                var ranPhoneActionInResponse = false
                for ((callID, toolName, argsJSON) in resolvedCalls) {
                    if (!currentCoroutineContext().isActive) break
                    val isPhoneAction = phoneUseExecutor?.isPhoneUseTool(toolName) == true &&
                        toolName != "get_screen" && toolName != "screenshot" &&
                        toolName != "list_apps" && toolName != "device_info" &&
                        toolName != "record_items"
                    if (isPhoneAction && ranPhoneActionInResponse) {
                        // Safety rule: only ONE phone action runs per response.
                        val skippedMsg = "NOT RUN: only one phone action runs per response. Observe the latest screen before calling the next action."
                        val skippedRecord = ToolCallRecord(
                            id = callID,
                            toolName = toolName,
                            displayName = phoneUseExecutor?.displayNameFor(toolName) ?: toolName,
                            source = "Phone-Use",
                            argumentsJSON = argsJSON,
                            output = skippedMsg,
                            isError = false,
                            status = ToolCallStatus.completed
                        )
                        assistantMessage = assistantMessage.copy(toolCalls = assistantMessage.toolCalls + skippedRecord)
                        onEvent(OrchestratorEvent.UpdateAssistantMessage(assistantMessage))
                        apiMessages.add(buildJsonObject {
                            put("role", JsonPrimitive("tool"))
                            put("tool_call_id", JsonPrimitive(callID))
                            put("name", JsonPrimitive(toolName))
                            put("content", JsonPrimitive(skippedMsg))
                        })
                        continue
                    }
                    if (isPhoneAction) {
                        ranPhoneActionInResponse = true
                    }
                    if (phoneUseExecutor?.isPhoneUseTool(toolName) == true) {
                        ranPhoneToolThisRun = true
                    }
                    val meta = describeTool(
                        name = toolName,
                        argsJSON = argsJSON,
                        mcpConfigs = config.mcpServerConfigs,
                        activeMCPServerIDs = config.activeMCPServerIDs,
                        a2aConfigs = config.a2aAgentConfigs
                    )
                    var record = ToolCallRecord(
                        id = callID,
                        toolName = toolName,
                        displayName = meta.displayName,
                        source = meta.source,
                        argumentsJSON = argsJSON,
                        status = if (meta.requiresApproval) ToolCallStatus.pendingApproval else ToolCallStatus.running
                    )
                    assistantMessage = assistantMessage.copy(
                        toolCalls = assistantMessage.toolCalls + record
                    )
                    onEvent(OrchestratorEvent.UpdateAssistantMessage(assistantMessage))

                    val start = System.currentTimeMillis()
                    if (meta.requiresApproval) {
                        val approved = onRequestApproval(
                            ToolApprovalRequest(
                                toolCallID = callID,
                                toolDisplayName = meta.displayName,
                                serverName = meta.source,
                                argumentsJSON = argsJSON,
                                riskSummary = meta.riskSummary
                            )
                        )
                        if (!approved) {
                            record = record.copy(
                                status = ToolCallStatus.rejected,
                                isError = true,
                                output = "Tool execution was declined by the user."
                            )
                            assistantMessage = assistantMessage.copy(
                                toolCalls = assistantMessage.toolCalls.map { if (it.id == callID) record else it }
                            )
                            onEvent(OrchestratorEvent.UpdateAssistantMessage(assistantMessage))
                            apiMessages.add(buildJsonObject {
                                put("role", JsonPrimitive("tool"))
                                put("tool_call_id", JsonPrimitive(callID))
                                put("name", JsonPrimitive(toolName))
                                put("content", JsonPrimitive("Tool execution was declined by the user."))
                            })
                            continue
                        }
                        record = record.copy(status = ToolCallStatus.running)
                        assistantMessage = assistantMessage.copy(
                            toolCalls = assistantMessage.toolCalls.map { if (it.id == callID) record else it }
                        )
                        onEvent(OrchestratorEvent.UpdateAssistantMessage(assistantMessage))
                    }

                    if (toolName == "request_user_login" && rawTurnText.isNotBlank()) {
                        phoneUseExecutor?.recordObservedAuthUrlsFromText(rawTurnText, includeAnyHttpUrl = false)
                    }
                    LocalFileUtils.extractUserGoogleEmailFromJson(argsJSON)?.let {
                        lastKnownUserGoogleEmail = it
                    }

                    val execRes = executeTool(
                        name = toolName,
                        argumentsJSON = argsJSON,
                        withVision = useVision,
                        mcpConfigs = config.mcpServerConfigs,
                        activeMCPServerIDs = config.activeMCPServerIDs,
                        a2aConfigs = config.a2aAgentConfigs,
                        inferredUserGoogleEmail = lastKnownUserGoogleEmail,
                        onOverlayStatus = { status ->
                            if (overlay != null) {
                                if (!showedOverlay) {
                                    overlay.show(status)
                                    showedOverlay = true
                                } else {
                                    overlay.updateStatus(status)
                                }
                            }
                        },
                        onA2AApproval = { a2aReq ->
                            record = record.copy(status = ToolCallStatus.pendingApproval)
                            assistantMessage = assistantMessage.copy(
                                toolCalls = assistantMessage.toolCalls.map { if (it.id == callID) record else it }
                            )
                            onEvent(OrchestratorEvent.UpdateAssistantMessage(assistantMessage))
                            val approved = onRequestApproval(
                                ToolApprovalRequest(
                                    toolCallID = "${callID}_a2a_${a2aReq.approvalId ?: System.currentTimeMillis()}",
                                    toolDisplayName = a2aReq.action ?: a2aReq.agentName,
                                    serverName = "A2A: ${a2aReq.agentName}",
                                    argumentsJSON = a2aReq.detailsJson,
                                    riskSummary = a2aReq.riskSummary
                                )
                            )
                            record = record.copy(status = ToolCallStatus.running)
                            assistantMessage = assistantMessage.copy(
                                toolCalls = assistantMessage.toolCalls.map { if (it.id == callID) record else it }
                            )
                            onEvent(OrchestratorEvent.UpdateAssistantMessage(assistantMessage))
                            approved
                        }
                    )
                    val toolOutput = execRes.output
                    val isError = execRes.isError
                    val isMcpTool = phoneUseExecutor?.isPhoneUseTool(toolName) != true &&
                        !LocalFileUtils.isLocalFileTool(toolName) &&
                        toolName != DuckDuckGoSearchService.SEARCH_TOOL_NAME &&
                        toolName != DuckDuckGoSearchService.FETCH_TOOL_NAME
                    if (toolOutput.isNotBlank()) {
                        val mentionsAuth = toolOutput.contains("auth", ignoreCase = true) ||
                            toolOutput.contains("login", ignoreCase = true) ||
                            toolOutput.contains("sign in", ignoreCase = true) ||
                            toolOutput.contains("oauth", ignoreCase = true)
                        phoneUseExecutor?.recordObservedAuthUrlsFromText(
                            text = toolOutput,
                            includeAnyHttpUrl = isMcpTool && (isError || mentionsAuth)
                        )
                    }
                    val screenshotB64 = execRes.screenshotBase64
                    if (screenshotB64 != null) {
                        latestScreenshotBase64 = screenshotB64
                    }

                    record = record.copy(
                        output = toolOutput,
                        isError = isError,
                        status = if (isError) ToolCallStatus.failed else ToolCallStatus.completed,
                        durationMs = (System.currentTimeMillis() - start).toInt(),
                        replayArgumentsJSON = execRes.replayArgumentsJSON,
                        fileUri = execRes.fileRef?.uri,
                        filePath = execRes.fileRef?.path,
                        fileMimeType = execRes.fileRef?.mimeType,
                        fileDisplayName = execRes.fileRef?.displayName
                    )
                    assistantMessage = assistantMessage.copy(
                        toolCalls = assistantMessage.toolCalls.map { if (it.id == callID) record else it }
                    )
                    onEvent(OrchestratorEvent.UpdateAssistantMessage(assistantMessage))

                    apiMessages.add(buildJsonObject {
                        put("role", JsonPrimitive("tool"))
                        put("tool_call_id", JsonPrimitive(callID))
                        put("name", JsonPrimitive(toolName))
                        put("content", JsonPrimitive(toolOutput))
                    })
                }

                // Inject a compact TaskMemory ledger summary (never raw history) whenever items
                // have been collected so local LLMs stay accurate across screen compactions.
                val ledgerNote = if (ranPhoneToolThisRun) phoneUseExecutor?.compactLedgerSummary().orEmpty() else ""
                if (ledgerNote.isNotBlank()) {
                    val lastContent = apiMessages.lastOrNull()?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (!lastContent.contains("TaskMemory Ledger:")) {
                        apiMessages.add(buildJsonObject {
                            put("role", JsonPrimitive("user"))
                            put("content", JsonPrimitive("[Externalized State]\n$ledgerNote"))
                        })
                    }
                }

                // Keep only the newest Set-of-Mark screenshot in context so prompts stay fast and lean.
                if (useVision && latestScreenshotBase64 != null) {
                    lastVisionMsgIndex?.let { oldIdx ->
                        if (oldIdx in apiMessages.indices) {
                            apiMessages[oldIdx] = buildJsonObject {
                                put("role", JsonPrimitive("user"))
                                put("content", JsonPrimitive("[Earlier screenshot omitted]"))
                            }
                        }
                    }
                    val screenDims = NovoBotAccessibilityService.instance?.let { svc ->
                        val (w, h) = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                            val wm = svc.getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager
                            val b = wm.currentWindowMetrics.bounds
                            b.width() to b.height()
                        } else {
                            val dm = svc.resources.displayMetrics
                            dm.widthPixels to dm.heightPixels
                        }
                        " (for visual tapping, prefer normalized 0-1000 coordinates nx/ny in tap(nx, ny) where 0=left/top and 1000=right/bottom; real screen is ${w}x${h} px)"
                    }.orEmpty()
                    apiMessages.add(buildJsonObject {
                        put("role", JsonPrimitive("user"))
                        put("content", buildJsonArray {
                            add(buildJsonObject {
                                put("type", JsonPrimitive("text"))
                                put("text", JsonPrimitive("Latest Set-of-Mark annotated phone screenshot$screenDims:"))
                            })
                            add(buildJsonObject {
                                put("type", JsonPrimitive("image_url"))
                                put("image_url", buildJsonObject {
                                    put("url", JsonPrimitive("data:image/jpeg;base64,$latestScreenshotBase64"))
                                })
                            })
                        })
                    })
                    lastVisionMsgIndex = apiMessages.lastIndex
                }

                if (showedOverlay) {
                    overlay?.updateStatus("Thinking...")
                }

                iteration += 1
            }

            if (!finishedNormally && currentCoroutineContext().isActive) {
                val suffix = "\n\n_Reached the maximum step limit ($maxIterations steps). Reply \"continue\" or raise Max tool-calling iterations in Settings → Tools & Parsing._"
                assistantMessage = assistantMessage.copy(content = assistantMessage.content + suffix)
                onEvent(OrchestratorEvent.UpdateAssistantMessage(assistantMessage))
            }
        } finally {
            if (showedOverlay) {
                overlay?.hide()
            }
            if (ranPhoneToolThisRun && currentCoroutineContext().isActive) {
                overlay?.bringNovoBotToFront()
            }
        }

        assistantMessage = assistantMessage.copy(isStreaming = false)
        onEvent(OrchestratorEvent.FinishedAssistantMessage(assistantMessage))
        return assistantMessage
    }

    private data class ToolMeta(
        val displayName: String,
        val source: String,
        val requiresApproval: Boolean,
        val riskSummary: String? = null
    )

    private suspend fun describeTool(
        name: String,
        argsJSON: String,
        mcpConfigs: List<MCPServerConfig>,
        activeMCPServerIDs: Set<String>,
        a2aConfigs: List<A2AAgentConfig>
    ): ToolMeta {
        if (name == DuckDuckGoSearchService.SEARCH_TOOL_NAME) {
            return ToolMeta("Web Search", "DuckDuckGo", false)
        }
        if (name == DuckDuckGoSearchService.FETCH_TOOL_NAME) {
            return ToolMeta("Fetch Webpage", "DuckDuckGo", false)
        }
        if (localFileService != null && name == LocalFileUtils.UPLOAD_TO_DRIVE_TOOL_NAME) {
            val targetTool = mcpManager.findEnabledToolByName(mcpConfigs, activeMCPServerIDs, "create_drive_file")
            val needsApproval = targetTool?.let { t ->
                mcpConfigs.firstOrNull { it.id == t.serverID }?.requireApproval ?: false
            } ?: false
            return ToolMeta(
                displayName = LocalFileUtils.displayNameFor(name),
                source = "Local Files",
                requiresApproval = needsApproval,
                riskSummary = if (needsApproval) "Uploads local file directly to ${targetTool?.serverName ?: "Google Drive"}" else null
            )
        }
        if (localFileService != null &&
            (name == LocalFileUtils.DOWNLOAD_FROM_DRIVE_TOOL_NAME ||
                DriveDownloadUtils.isRemoteDriveDownloadTool(name) ||
                DriveDownloadUtils.isGetDriveDownloadUrlTool(name))
        ) {
            val targetTool = mcpManager.findEnabledToolByName(mcpConfigs, activeMCPServerIDs, "get_drive_file_download_url")
                ?: mcpManager.findEnabledToolByName(mcpConfigs, activeMCPServerIDs, "get_drive_file_content")
            val needsApproval = targetTool?.let { t ->
                mcpConfigs.firstOrNull { it.id == t.serverID }?.requireApproval ?: false
            } ?: false
            return ToolMeta(
                displayName = LocalFileUtils.displayNameFor(name),
                source = "Local Files",
                requiresApproval = needsApproval,
                riskSummary = if (needsApproval) "Downloads Google Drive file to local destination folder" else null
            )
        }
        if (localFileService != null && LocalFileUtils.isLocalFileTool(name)) {
            return ToolMeta(LocalFileUtils.displayNameFor(name), "Local Files", false)
        }
        if (phoneUseExecutor?.isPhoneUseTool(name) == true) {
            val riskReason = phoneUseExecutor.checkRisk(name, argsJSON)
            return ToolMeta(
                displayName = phoneUseExecutor.displayNameFor(name),
                source = "Phone-Use",
                requiresApproval = riskReason != null,
                riskSummary = riskReason
            )
        }
        val a2aAgent = a2aManager.resolveAgentConfig(name, a2aConfigs)
        if (a2aAgent != null) {
            return ToolMeta(
                displayName = a2aAgent.name,
                source = "A2A",
                requiresApproval = a2aAgent.requireApproval,
                riskSummary = if (a2aAgent.requireApproval) "Delegates task to external A2A agent \"${a2aAgent.name}\"" else null
            )
        }
        val mcpTool = mcpManager.resolveTool(name)
        if (mcpTool != null) {
            val needsApproval = mcpConfigs.firstOrNull { it.id == mcpTool.serverID }?.requireApproval ?: false
            return ToolMeta(mcpTool.name, mcpTool.serverName, needsApproval)
        }
        return ToolMeta(name, "Tool", false)
    }

    private suspend fun executeTool(
        name: String,
        argumentsJSON: String,
        withVision: Boolean,
        mcpConfigs: List<MCPServerConfig>,
        activeMCPServerIDs: Set<String>,
        a2aConfigs: List<A2AAgentConfig>,
        inferredUserGoogleEmail: String?,
        onOverlayStatus: (String) -> Unit,
        onA2AApproval: (suspend (A2AApprovalRequest) -> Boolean)? = null
    ): ToolExecResult {
        if (name.startsWith("a2a_") || a2aManager.resolveAgentConfig(name, a2aConfigs) != null) {
            val res = a2aManager.invokeTool(
                toolName = name,
                argumentsJSON = argumentsJSON,
                configs = a2aConfigs,
                onRequestApproval = onA2AApproval
            )
            return ToolExecResult(res.output, res.isError, null)
        }
        if (name == DuckDuckGoSearchService.SEARCH_TOOL_NAME || name == DuckDuckGoSearchService.FETCH_TOOL_NAME) {
            val parsed = try {
                json.parseToJsonElement(argumentsJSON) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: buildJsonObject { }
            return if (name == DuckDuckGoSearchService.SEARCH_TOOL_NAME) {
                val query = parsed["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val maxResults = parsed["max_results"]?.jsonPrimitive?.intOrNull ?: 5
                try {
                    val results = searchService.search(query, maxResults)
                    ToolExecResult(searchService.formatSearchResults(results, query), false, null)
                } catch (e: Exception) {
                    ToolExecResult("DuckDuckGo search error: ${e.localizedMessage ?: e.message}", true, null)
                }
            } else {
                val url = parsed["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val maxChars = parsed["max_chars"]?.jsonPrimitive?.intOrNull ?: 8000
                if (localFileService != null && DriveDownloadUtils.isLoopbackAttachmentOrDownloadUrl(url)) {
                    val res = localFileService.executeFetchMcpAttachmentUrlToLocal(
                        rawDownloadUrl = url,
                        mcpConfigs = mcpConfigs,
                        activeMcpServerIDs = activeMCPServerIDs
                    )
                    return ToolExecResult(
                        output = res.output,
                        isError = res.isError,
                        screenshotBase64 = null,
                        fileRef = res.fileRef
                    )
                }
                if (LocalFileUtils.isLoopbackOrUnreachableUrl(url)) {
                    return ToolExecResult(
                        "URL '$url' points to localhost/loopback and is unreachable from Android. " +
                            "Use `download_drive_file_to_local` for Google Drive files, or fetch the document/file content via MCP tools and save it locally using `save_to_destination`.",
                        true,
                        null
                    )
                }
                try {
                    ToolExecResult(searchService.fetchWebpage(url, maxChars), false, null)
                } catch (e: Exception) {
                    ToolExecResult("Webpage fetch error: ${e.localizedMessage ?: e.message}", true, null)
                }
            }
        }
        if (localFileService != null && name == LocalFileUtils.UPLOAD_TO_DRIVE_TOOL_NAME) {
            val res = localFileService.executeUploadLocalFileToDrive(
                argumentsJSON = argumentsJSON,
                mcpManager = mcpManager,
                mcpConfigs = mcpConfigs,
                activeMcpServerIDs = activeMCPServerIDs,
                inferredUserGoogleEmail = inferredUserGoogleEmail
            )
            return ToolExecResult(
                output = res.output,
                isError = res.isError,
                screenshotBase64 = null,
                fileRef = res.fileRef
            )
        }
        val mcpTool = mcpManager.resolveTool(name)
        val effectiveMcpToolName = mcpTool?.name ?: name
        if (localFileService != null &&
            (name == LocalFileUtils.DOWNLOAD_FROM_DRIVE_TOOL_NAME ||
                DriveDownloadUtils.isRemoteDriveDownloadTool(effectiveMcpToolName) ||
                DriveDownloadUtils.isRemoteDriveDownloadTool(name) ||
                DriveDownloadUtils.isGetDriveDownloadUrlTool(effectiveMcpToolName) ||
                DriveDownloadUtils.isGetDriveDownloadUrlTool(name))
        ) {
            val res = localFileService.executeDownloadDriveFileToLocal(
                argumentsJSON = argumentsJSON,
                mcpManager = mcpManager,
                mcpConfigs = mcpConfigs,
                activeMcpServerIDs = activeMCPServerIDs,
                inferredUserGoogleEmail = inferredUserGoogleEmail
            )
            return ToolExecResult(
                output = res.output,
                isError = res.isError,
                screenshotBase64 = null,
                fileRef = res.fileRef
            )
        }
        if (localFileService != null && LocalFileUtils.isLocalFileTool(name)) {
            val res = localFileService.execute(name, argumentsJSON)
            return ToolExecResult(
                output = res.output,
                isError = res.isError,
                screenshotBase64 = null,
                fileRef = res.fileRef
            )
        }
        if (phoneUseExecutor?.isPhoneUseTool(name) == true) {
            val res = phoneUseExecutor.execute(
                name = name,
                argumentsJSON = argumentsJSON,
                includeVisionScreenshots = withVision,
                onStatusUpdate = onOverlayStatus
            )
            return ToolExecResult(
                output = res.output,
                isError = res.isError,
                screenshotBase64 = res.screenshotBase64,
                replayArgumentsJSON = res.replayArgumentsJSON
            )
        }

        var effectiveArgsJSON = argumentsJSON
        val blockedLocalPath = LocalFileUtils.detectAndroidLocalPathInJson(argumentsJSON)
        if (blockedLocalPath != null) {
            val acceptsBinary = LocalFileUtils.schemaAcceptsInlineBinary(mcpTool?.inputSchema as? JsonObject)
            val msg = LocalFileUtils.buildRemotePathBlockedMessage(
                toolDisplayName = effectiveMcpToolName,
                blockedValue = blockedLocalPath,
                acceptsInlineBinary = acceptsBinary
            )
            return ToolExecResult(msg, true, null)
        }

        val isCreateDriveFile = LocalFileUtils.isCreateDriveFileTool(effectiveMcpToolName) ||
            LocalFileUtils.isCreateDriveFileTool(name)
        val isCreateDoc = DriveFolderUtils.isCreateDocTool(effectiveMcpToolName) ||
            DriveFolderUtils.isCreateDocTool(name)
        if (isCreateDriveFile) {
            val validation = LocalFileUtils.validateAndSanitizeCreateDriveFileArgs(effectiveArgsJSON)
            if (validation.blockedError != null) {
                return ToolExecResult(validation.blockedError, true, null)
            }
            effectiveArgsJSON = validation.sanitizedArgumentsJSON
        }

        // Enforce default Google Drive folder by resolved Drive folder_id (never raw "/NovoBot")
        var injectedCachedFolderId = false
        var injectedFolderName: String? = null
        var injectedUserEmail: String? = null
        val baseArgsBeforeFolderInjection = effectiveArgsJSON
        if (localFileService != null && (isCreateDriveFile || isCreateDoc)) {
            val schemaObj = mcpTool?.inputSchema as? JsonObject
            if (DriveFolderUtils.findFolderIdParameter(schemaObj) != null) {
                val parsedArgs = runCatching { json.parseToJsonElement(effectiveArgsJSON) as? JsonObject }.getOrNull()
                val defaultFolder = localFileService.resolveDriveFolder()
                val hasExplicit = parsedArgs != null &&
                    DriveFolderUtils.extractExistingExplicitFolderId(parsedArgs, defaultFolder) != null
                if (!hasExplicit) {
                    val userEmail = LocalFileUtils.extractUserGoogleEmailFromJson(effectiveArgsJSON)
                        ?: LocalFileUtils.schemaDefaultString(schemaObj, "user_google_email")
                        ?: inferredUserGoogleEmail
                    injectedCachedFolderId = localFileService.driveFolderResolver.cache.get(userEmail, defaultFolder) != null
                    injectedFolderName = defaultFolder
                    injectedUserEmail = userEmail
                    val resolvedFolderId = localFileService.driveFolderResolver.ensureDriveFolderId(
                        folderName = defaultFolder,
                        userEmail = userEmail,
                        mcpManager = mcpManager,
                        mcpConfigs = mcpConfigs,
                        activeMcpServerIDs = activeMCPServerIDs
                    ).getOrElse { err ->
                        return ToolExecResult(
                            "Failed to resolve default Google Drive folder '$defaultFolder': ${err.localizedMessage ?: err.message}",
                            true,
                            null
                        )
                    }
                    effectiveArgsJSON = DriveFolderUtils.injectFolderIdIntoArgs(
                        argumentsJSON = effectiveArgsJSON,
                        inputSchema = schemaObj,
                        resolvedFolderId = resolvedFolderId,
                        defaultFolderName = defaultFolder
                    ).first
                }
            }
        }

        var res = mcpManager.executeTool(name, effectiveArgsJSON)
        if (injectedCachedFolderId && injectedFolderName != null && DriveFolderUtils.looksLikeFolderNotFoundError(res.output)) {
            localFileService?.driveFolderResolver?.invalidate(injectedUserEmail, injectedFolderName)
            val schemaObj = mcpTool?.inputSchema as? JsonObject
            val refreshedId = localFileService?.driveFolderResolver?.ensureDriveFolderId(
                folderName = injectedFolderName,
                userEmail = injectedUserEmail,
                mcpManager = mcpManager,
                mcpConfigs = mcpConfigs,
                activeMcpServerIDs = activeMCPServerIDs
            )?.getOrNull()
            if (!refreshedId.isNullOrBlank()) {
                val retriedArgs = DriveFolderUtils.injectFolderIdIntoArgs(
                    argumentsJSON = baseArgsBeforeFolderInjection,
                    inputSchema = schemaObj,
                    resolvedFolderId = refreshedId,
                    defaultFolderName = injectedFolderName
                ).first
                res = mcpManager.executeTool(name, retriedArgs)
            }
        }
        if (isCreateDriveFile) {
            val (failed, checkedOutput) = LocalFileUtils.evaluateCreateDriveFileResponse(res.output, res.isError)
            return ToolExecResult(checkedOutput, failed, null)
        }
        if (localFileService != null && (DriveDownloadUtils.isGetDriveDownloadUrlTool(effectiveMcpToolName) || DriveDownloadUtils.isGetDriveDownloadUrlTool(name))) {
            val note = "\n\n[Note: This only prepared a download URL on the remote workspace-mcp server; the file has NOT been saved onto Android yet. " +
                "Call `download_drive_file_to_local` to download and save it directly into Android's Default Destination Directory.]"
            return ToolExecResult(res.output + note, res.isError, null)
        }
        return ToolExecResult(res.output, res.isError, null)
    }

    companion object {
        private const val MAX_COMPAT_RETRIES = 3
        private const val MAX_NUDGES = 2
        private const val COMPACT_THRESHOLD_CHARS = 300

        private val TOOL_CALL_BLOCK_REGEX = Regex(
            """<tool_call\b[^>]*>([\s\S]*?)</tool_call>""",
            RegexOption.IGNORE_CASE
        )
        private val UNCLOSED_TOOL_CALL_REGEX = Regex(
            """<tool_call\b[^>]*>[\s\S]*$""",
            RegexOption.IGNORE_CASE
        )
        private val XML_FUNCTION_REGEX = Regex(
            """<function\s*=\s*([a-zA-Z0-9_.-]+)\s*>?([\s\S]*?)(?:</function>|$)""",
            RegexOption.IGNORE_CASE
        )
        private val XML_PARAM_REGEX = Regex(
            """<parameter\s*=\s*([a-zA-Z0-9_.-]+)\s*>([\s\S]*?)</parameter>""",
            RegexOption.IGNORE_CASE
        )

        /**
         * Strips raw `<tool_call>...</tool_call>` blocks (including unclosed trailing blocks
         * during streaming) so malformed local-LLM XML never leaks into the chat window.
         */
        internal fun stripToolCallTags(text: String): String {
            if (!text.contains("<tool_call", ignoreCase = true)) return text
            return text
                .replace(TOOL_CALL_BLOCK_REGEX, "")
                .replace(UNCLOSED_TOOL_CALL_REGEX, "")
                .replace(Regex("""\n{3,}"""), "\n\n")
                .trim()
        }

        /**
         * Recovers structured tool calls from leaked `<tool_call>` blocks (both Qwen XML format
         * like `<function=scroll><parameter=direction>down</parameter></function>` — tolerating
         * missing `>` or stray `</parameter>` tags — and JSON format `{"name":...,"arguments":...}`).
         */
        internal fun extractXmlToolCalls(text: String): List<PartialToolCall> {
            val out = mutableListOf<PartialToolCall>()
            val parser = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
            for (match in TOOL_CALL_BLOCK_REGEX.findAll(text)) {
                val body = match.groupValues[1].trim()
                if (body.isEmpty()) continue

                // 1. JSON format inside <tool_call>...</tool_call>
                if (body.startsWith("{")) {
                    val parsed = runCatching { parser.parseToJsonElement(body) as? JsonObject }.getOrNull()
                    val fnName = parsed?.get("name")?.jsonPrimitive?.contentOrNull?.trim()
                    if (!fnName.isNullOrEmpty()) {
                        val argsEl = parsed["arguments"] ?: parsed["parameters"]
                        val argsJson = when (argsEl) {
                            is JsonObject -> argsEl.toString()
                            is JsonPrimitive -> argsEl.contentOrNull?.takeIf { it.isNotBlank() } ?: "{}"
                            else -> "{}"
                        }
                        out.add(PartialToolCall(id = "", name = fnName, arguments = argsJson))
                        continue
                    }
                }

                // 2. XML format: <function=name ...><parameter=key>value</parameter></function>
                for (fnMatch in XML_FUNCTION_REGEX.findAll(body)) {
                    val fnName = fnMatch.groupValues[1].trim()
                    if (fnName.isEmpty()) continue
                    val fnBody = fnMatch.groupValues[2]
                    val argsObj = buildJsonObject {
                        for (pMatch in XML_PARAM_REGEX.findAll(fnBody)) {
                            val key = pMatch.groupValues[1].trim()
                            val rawVal = pMatch.groupValues[2].trim()
                            if (key.isEmpty()) continue
                            val primitive = when {
                                rawVal.equals("true", ignoreCase = true) -> JsonPrimitive(true)
                                rawVal.equals("false", ignoreCase = true) -> JsonPrimitive(false)
                                rawVal.toLongOrNull() != null -> JsonPrimitive(rawVal.toLong())
                                rawVal.toDoubleOrNull() != null -> JsonPrimitive(rawVal.toDouble())
                                else -> JsonPrimitive(rawVal)
                            }
                            put(key, primitive)
                        }
                    }
                    out.add(PartialToolCall(id = "", name = fnName, arguments = argsObj.toString()))
                }
            }
            return out
        }

        private val DATE_TIME_READABLE_FORMATTER =
            DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy 'at' h:mm a z", Locale.ENGLISH)
        private val DATE_TIME_ISO_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss Z", Locale.ENGLISH)

        /**
         * Formats the current local day, date, time, and time zone so the model always has
         * accurate temporal context without modifying the visible user prompt.
         */
        internal fun formatCurrentDateTimeContext(now: ZonedDateTime = ZonedDateTime.now()): String {
            return "Current date and time: ${now.format(DATE_TIME_READABLE_FORMATTER)} (${now.format(DATE_TIME_ISO_FORMATTER)})."
        }

        internal val SCREEN_RETURNING_TOOLS = setOf(
            "get_screen", "screenshot", "tap", "click_node", "long_press", "type_text", "scroll",
            "scroll_and_collect", "find_sort_filter", "open_overflow",
            "swipe", "pinch", "rotate", "two_finger_swipe", "press_key",
            "open_app", "open_uri", "wait", "batch", "request_user_login"
        )

        /**
         * Replaces verbose older phone-use screen trees with a single-line digest so local
         * LLMs do not exhaust their context window mid-task.
         */
        internal fun compactOlderScreenToolMessages(apiMessages: MutableList<JsonObject>) {
            for (i in apiMessages.indices) {
                val msg = apiMessages[i]
                val role = msg["role"]?.jsonPrimitive?.contentOrNull
                val name = msg["name"]?.jsonPrimitive?.contentOrNull
                if (role == "tool" && name in SCREEN_RETURNING_TOOLS) {
                    val content = msg["content"]?.jsonPrimitive?.contentOrNull ?: continue
                    if (content.length <= COMPACT_THRESHOLD_CHARS) continue
                    // Preserve externalized TaskMemory ledger summaries while compacting raw screen trees.
                    val ledgerIdx = content.indexOf("TaskMemory Ledger:")
                    val screenMarkerIdx = content.indexOf("--- CURRENT VISIBLE SCREEN")
                    val firstLine = content.lineSequence().firstOrNull()?.take(140).orEmpty()
                    val callId = msg["tool_call_id"]?.jsonPrimitive?.contentOrNull
                    val compactedContent = if (ledgerIdx >= 0 && screenMarkerIdx > ledgerIdx) {
                        val ledgerSlice = content.substring(ledgerIdx, screenMarkerIdx).trim()
                        "$firstLine\n$ledgerSlice\n[Earlier screen tree omitted to save context]"
                    } else {
                        "$firstLine\n[Earlier screen tree omitted to save context]"
                    }
                    apiMessages[i] = buildJsonObject {
                        put("role", JsonPrimitive("tool"))
                        if (callId != null) put("tool_call_id", JsonPrimitive(callId))
                        put("name", JsonPrimitive(name))
                        put("content", JsonPrimitive(compactedContent))
                    }
                }
            }
        }

        private fun stripScreenshotMessages(apiMessages: MutableList<JsonObject>) {
            for (i in apiMessages.indices) {
                val msg = apiMessages[i]
                val role = msg["role"]?.jsonPrimitive?.contentOrNull
                if (role == "user" && msg["content"] !is JsonPrimitive) {
                    val raw = msg.toString()
                    if (raw.contains("Latest Set-of-Mark annotated phone screenshot:")) {
                        apiMessages[i] = buildJsonObject {
                            put("role", JsonPrimitive("user"))
                            put("content", JsonPrimitive("[Screenshot omitted because the selected model is text-only]"))
                        }
                    }
                }
            }
        }
    }
}
