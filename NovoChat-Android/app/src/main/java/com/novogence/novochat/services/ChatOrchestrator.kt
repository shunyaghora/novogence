package com.novogence.novochat.services

import com.novogence.novochat.data.models.APIProviderConfig
import com.novogence.novochat.data.models.ChatMessage
import com.novogence.novochat.data.models.GenerationSettings
import com.novogence.novochat.data.models.MCPServerConfig
import com.novogence.novochat.data.models.MessageRole
import com.novogence.novochat.data.models.SkillDefinition
import com.novogence.novochat.data.models.ToolCallRecord
import com.novogence.novochat.data.models.ToolCallStatus
import com.novogence.novochat.services.mcp.MCPManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

data class ToolApprovalRequest(
    val toolCallID: String,
    val toolDisplayName: String,
    val serverName: String,
    val argumentsJSON: String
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
    val webSearchEnabled: Boolean,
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
    private val searchService: DuckDuckGoSearchService = DuckDuckGoSearchService(),
    private val mcpManager: MCPManager = MCPManager()
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun runAssistantTurn(
        history: List<ChatMessage>,
        config: ChatRunConfiguration,
        onEvent: suspend (OrchestratorEvent) -> Unit,
        onRequestApproval: suspend (ToolApprovalRequest) -> Boolean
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

        // Build available tool list
        val tools = mutableListOf<OpenAIToolSchema>()
        if (config.webSearchEnabled) {
            tools.addAll(DuckDuckGoSearchService.toolSchemas)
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
        var apiMessages = OpenAIClient.buildAPIMessages(
            messages = history,
            systemPrompt = config.generation.systemPrompt,
            extraSystemContext = skillsContext
        ).toMutableList()

        var useTools = tools.isNotEmpty()
        val maxIterations = config.generation.maxToolIterations.coerceAtLeast(1)

        var iteration = 0
        while (iteration < maxIterations) {
            if (!currentCoroutineContext().isActive) break

            val turnContent = StringBuilder()
            val turnReasoning = StringBuilder()
            val thinkSplitter = ThinkTagStreamSplitter()
            val partialCalls = linkedMapOf<Int, PartialToolCall>()

            val contentPrefix = if (assistantMessage.content.isEmpty()) "" else assistantMessage.content + "\n\n"
            val reasoningPrefix = if (assistantMessage.reasoning.isEmpty()) "" else assistantMessage.reasoning + "\n\n"

            var shouldRetryWithoutTools = false
            try {
                openAIClient.streamChatCompletion(
                    provider = config.provider,
                    apiKey = config.apiKey,
                    modelID = config.modelID,
                    apiMessages = apiMessages,
                    tools = if (useTools) tools else emptyList(),
                    generation = config.generation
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
                if (useTools && err.looksLikeUnsupportedToolsError && iteration == 0) {
                    useTools = false
                    shouldRetryWithoutTools = true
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
                            assistantMessage = assistantMessage.copy(
                                toolCalls = assistantMessage.toolCalls + record
                            )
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
                                val webContext = "Use the following up-to-date DuckDuckGo web search results to answer the user's question accurately and cite URLs when helpful:\n\n$formatted"
                                val combinedExtra = listOfNotNull(skillsContext, webContext).joinToString("\n\n")
                                apiMessages = OpenAIClient.buildAPIMessages(
                                    messages = history,
                                    systemPrompt = config.generation.systemPrompt,
                                    extraSystemContext = combinedExtra
                                ).toMutableList()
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

            if (shouldRetryWithoutTools) {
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

            for ((callID, toolName, argsJSON) in resolvedCalls) {
                if (!currentCoroutineContext().isActive) break
                val meta = describeTool(toolName, config.mcpServerConfigs)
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
                            argumentsJSON = argsJSON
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

                val (toolOutput, isError) = executeTool(toolName, argsJSON)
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

            iteration += 1
        }

        assistantMessage = assistantMessage.copy(isStreaming = false)
        onEvent(OrchestratorEvent.FinishedAssistantMessage(assistantMessage))
        return assistantMessage
    }

    private data class ToolMeta(val displayName: String, val source: String, val requiresApproval: Boolean)

    private suspend fun describeTool(name: String, mcpConfigs: List<MCPServerConfig>): ToolMeta {
        if (name == DuckDuckGoSearchService.SEARCH_TOOL_NAME) {
            return ToolMeta("Web Search", "DuckDuckGo", false)
        }
        if (name == DuckDuckGoSearchService.FETCH_TOOL_NAME) {
            return ToolMeta("Fetch Webpage", "DuckDuckGo", false)
        }
        val mcpTool = mcpManager.resolveTool(name)
        if (mcpTool != null) {
            val needsApproval = mcpConfigs.firstOrNull { it.id == mcpTool.serverID }?.requireApproval ?: false
            return ToolMeta(mcpTool.name, mcpTool.serverName, needsApproval)
        }
        return ToolMeta(name, "Tool", false)
    }

    private suspend fun executeTool(name: String, argumentsJSON: String): Pair<String, Boolean> {
        val parsed = try {
            json.parseToJsonElement(argumentsJSON) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: buildJsonObject { }

        if (name == DuckDuckGoSearchService.SEARCH_TOOL_NAME) {
            val query = parsed["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val maxResults = parsed["max_results"]?.jsonPrimitive?.intOrNull ?: 5
            return try {
                val results = searchService.search(query, maxResults)
                searchService.formatSearchResults(results, query) to false
            } catch (e: Exception) {
                "DuckDuckGo search error: ${e.localizedMessage ?: e.message}" to true
            }
        }

        if (name == DuckDuckGoSearchService.FETCH_TOOL_NAME) {
            val url = parsed["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val maxChars = parsed["max_chars"]?.jsonPrimitive?.intOrNull ?: 8000
            return try {
                searchService.fetchWebpage(url, maxChars) to false
            } catch (e: Exception) {
                "Webpage fetch error: ${e.localizedMessage ?: e.message}" to true
            }
        }

        val res = mcpManager.executeTool(name, argumentsJSON)
        return res.output to res.isError
    }
}
