package com.novogence.novobot.services

import com.novogence.novobot.data.models.APIProviderConfig
import com.novogence.novobot.data.models.ChatMessage
import com.novogence.novobot.data.models.GenerationSettings
import com.novogence.novobot.data.models.MCPServerConfig
import com.novogence.novobot.data.models.MessageRole
import com.novogence.novobot.data.models.ReasoningLevel
import com.novogence.novobot.data.models.SkillDefinition
import com.novogence.novobot.data.models.ToolCallRecord
import com.novogence.novobot.data.models.ToolCallStatus
import com.novogence.novobot.phoneuse.agent.PhoneUsePrompt
import com.novogence.novobot.phoneuse.agent.PhoneUseToolExecutor
import com.novogence.novobot.phoneuse.service.NovoBotAccessibilityService
import com.novogence.novobot.services.mcp.MCPManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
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
    val mcpServerConfigs: List<MCPServerConfig>,
    val activeMCPServerIDs: Set<String>,
    val activeSkills: List<SkillDefinition> = emptyList()
)

private data class PartialToolCall(
    var id: String = "",
    var name: String = "",
    var arguments: String = ""
)

class ChatOrchestrator(
    private val openAIClient: OpenAIClient = OpenAIClient(),
    private val mcpManager: MCPManager = MCPManager(),
    private val phoneUseExecutor: PhoneUseToolExecutor? = null
) {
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
        val phoneUseActive = config.phoneUseEnabled && phoneUseExecutor != null
        if (phoneUseActive) {
            phoneUseExecutor?.resetSession()
            tools.addAll(PhoneUseToolExecutor.toolSchemas)
        }
        val mcpTools = mcpManager.enabledToolDefinitions(
            configs = config.mcpServerConfigs,
            selectedServerIDs = config.activeMCPServerIDs
        )
        for (mcpTool in mcpTools) {
            tools.add(
                OpenAIToolSchema(
                    name = mcpTool.qualifiedName,
                    description = "[${mcpTool.serverName}] ${mcpTool.description}",
                    parameters = mcpTool.inputSchema
                )
            )
        }

        val skillsContext = SkillManager.formatSkillsForSystemPrompt(config.activeSkills)
        val phoneContext = if (phoneUseActive) PhoneUsePrompt.INSTRUCTIONS else null
        val combinedExtra = listOfNotNull(skillsContext, phoneContext).joinToString("\n\n").ifBlank { null }

        val apiMessages = OpenAIClient.buildAPIMessages(
            messages = history,
            systemPrompt = config.generation.systemPrompt,
            extraSystemContext = combinedExtra
        ).toMutableList()

        var useTools = tools.isNotEmpty()
        var activeGeneration = config.generation
        val maxIterations = config.generation.maxToolIterations.coerceAtLeast(1)
        var showedOverlay = false
        var lastVisionMsgIndex: Int? = null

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

                val contentPrefix = if (assistantMessage.content.isEmpty()) "" else assistantMessage.content + "\n\n"
                val reasoningPrefix = if (assistantMessage.reasoning.isEmpty()) "" else assistantMessage.reasoning + "\n\n"

                var shouldRetry = false
                try {
                    openAIClient.streamChatCompletion(
                        provider = config.provider,
                        apiKey = config.apiKey,
                        modelID = config.modelID,
                        apiMessages = apiMessages,
                        tools = if (useTools) tools else emptyList(),
                        generation = activeGeneration
                    ).collect { delta ->
                        if (!currentCoroutineContext().isActive) return@collect
                        delta.reasoning?.takeIf { it.isNotEmpty() }?.let {
                            turnReasoning.append(it)
                        }
                        delta.content?.takeIf { it.isNotEmpty() }?.let { c ->
                            val (splitContent, splitReasoning) = thinkSplitter.append(c)
                            turnContent.append(splitContent)
                            turnReasoning.append(splitReasoning)
                        }
                        for (tc in delta.toolCalls) {
                            val current = partialCalls.getOrPut(tc.index) { PartialToolCall() }
                            tc.id?.takeIf { it.isNotEmpty() }?.let { current.id = it }
                            tc.name?.takeIf { it.isNotEmpty() }?.let { current.name += it }
                            tc.argumentsChunk?.takeIf { it.isNotEmpty() }?.let { current.arguments += it }
                        }
                        assistantMessage = assistantMessage.copy(
                            content = contentPrefix + turnContent.toString(),
                            reasoning = reasoningPrefix + turnReasoning.toString()
                        )
                        onEvent(OrchestratorEvent.UpdateAssistantMessage(assistantMessage))
                    }

                    val (flushedContent, flushedReasoning) = thinkSplitter.flush()
                    turnContent.append(flushedContent)
                    turnReasoning.append(flushedReasoning)
                    assistantMessage = assistantMessage.copy(
                        content = contentPrefix + turnContent.toString(),
                        reasoning = reasoningPrefix + turnReasoning.toString()
                    )
                    onEvent(OrchestratorEvent.UpdateAssistantMessage(assistantMessage))
                } catch (err: OpenAIClientException.HttpError) {
                    if (activeGeneration.reasoningLevel != ReasoningLevel.AUTO && err.looksLikeUnsupportedReasoningError) {
                        activeGeneration = activeGeneration.copy(reasoningLevel = ReasoningLevel.AUTO)
                        shouldRetry = true
                    } else if (useTools && err.looksLikeUnsupportedToolsError && iteration == 0) {
                        useTools = false
                        shouldRetry = true
                    } else {
                        throw err
                    }
                }

                if (shouldRetry) {
                    iteration += 1
                    continue
                }

                if (!currentCoroutineContext().isActive) break

                val orderedCalls = partialCalls.keys.sorted()
                    .mapNotNull { partialCalls[it] }
                    .filter { it.name.isNotEmpty() }
                if (orderedCalls.isEmpty()) break

                val resolvedCalls = orderedCalls.mapIndexed { idx, raw ->
                    val callID = raw.id.ifEmpty { "call_${iteration}_${idx}_${UUID.randomUUID().toString().take(6)}" }
                    val args = raw.arguments.trim().ifEmpty { "{}" }
                    Triple(callID, raw.name, args)
                }

                apiMessages.add(buildJsonObject {
                    put("role", JsonPrimitive("assistant"))
                    if (turnContent.isEmpty()) {
                        put("content", JsonNull)
                    } else {
                        put("content", JsonPrimitive(turnContent.toString()))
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

                for ((callID, toolName, argsJSON) in resolvedCalls) {
                    if (!currentCoroutineContext().isActive) break
                    val meta = describeTool(toolName, argsJSON, config.mcpServerConfigs)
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

                    val (toolOutput, isError, screenshotB64) = executeTool(
                        name = toolName,
                        argumentsJSON = argsJSON,
                        withVision = config.phoneUseVisionScreenshots,
                        onOverlayStatus = { status ->
                            if (overlay != null) {
                                if (!showedOverlay) {
                                    overlay.show(status)
                                    showedOverlay = true
                                } else {
                                    overlay.updateStatus(status)
                                }
                            }
                        }
                    )
                    if (screenshotB64 != null) {
                        latestScreenshotBase64 = screenshotB64
                    }

                    record = record.copy(
                        output = toolOutput,
                        isError = isError,
                        status = if (isError) ToolCallStatus.failed else ToolCallStatus.completed,
                        durationMs = (System.currentTimeMillis() - start).toInt()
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

                // Keep only the newest Set-of-Mark screenshot in context so prompts stay fast and lean.
                if (latestScreenshotBase64 != null) {
                    lastVisionMsgIndex?.let { oldIdx ->
                        if (oldIdx in apiMessages.indices) {
                            apiMessages[oldIdx] = buildJsonObject {
                                put("role", JsonPrimitive("user"))
                                put("content", JsonPrimitive("[Earlier screenshot omitted]"))
                            }
                        }
                    }
                    apiMessages.add(buildJsonObject {
                        put("role", JsonPrimitive("user"))
                        put("content", buildJsonArray {
                            add(buildJsonObject {
                                put("type", JsonPrimitive("text"))
                                put("text", JsonPrimitive("Latest Set-of-Mark annotated phone screenshot:"))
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
        } finally {
            if (showedOverlay) {
                overlay?.hide()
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

    private suspend fun describeTool(name: String, argsJSON: String, mcpConfigs: List<MCPServerConfig>): ToolMeta {
        if (phoneUseExecutor?.isPhoneUseTool(name) == true) {
            val riskReason = phoneUseExecutor.checkRisk(name, argsJSON)
            return ToolMeta(
                displayName = phoneUseExecutor.displayNameFor(name),
                source = "Phone-Use",
                requiresApproval = riskReason != null,
                riskSummary = riskReason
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
        onOverlayStatus: (String) -> Unit
    ): Triple<String, Boolean, String?> {
        if (phoneUseExecutor?.isPhoneUseTool(name) == true) {
            val res = phoneUseExecutor.execute(
                name = name,
                argumentsJSON = argumentsJSON,
                includeVisionScreenshots = withVision,
                onStatusUpdate = onOverlayStatus
            )
            return Triple(res.output, res.isError, res.screenshotBase64)
        }

        val res = mcpManager.executeTool(name, argumentsJSON)
        return Triple(res.output, res.isError, null)
    }
}
