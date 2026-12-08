import Foundation

public struct ToolApprovalRequest: Sendable {
    public var toolCallID: String
    public var toolDisplayName: String
    public var serverName: String
    public var argumentsJSON: String

    public init(toolCallID: String, toolDisplayName: String, serverName: String, argumentsJSON: String) {
        self.toolCallID = toolCallID
        self.toolDisplayName = toolDisplayName
        self.serverName = serverName
        self.argumentsJSON = argumentsJSON
    }
}

public enum OrchestratorEvent: Sendable {
    case updateAssistantMessage(ChatMessage)
    case finishedAssistantMessage(ChatMessage)
}

public struct ChatRunConfiguration: Sendable {
    public var provider: APIProviderConfig
    public var apiKey: String?
    public var modelID: String
    public var generation: GenerationSettings
    public var webSearchEnabled: Bool
    public var mcpServerConfigs: [MCPServerConfig]
    public var activeMCPServerIDs: Set<UUID>
    public var activeSkills: [SkillDefinition]

    public init(
        provider: APIProviderConfig,
        apiKey: String?,
        modelID: String,
        generation: GenerationSettings,
        webSearchEnabled: Bool,
        mcpServerConfigs: [MCPServerConfig],
        activeMCPServerIDs: Set<UUID>,
        activeSkills: [SkillDefinition] = []
    ) {
        self.provider = provider
        self.apiKey = apiKey
        self.modelID = modelID
        self.generation = generation
        self.webSearchEnabled = webSearchEnabled
        self.mcpServerConfigs = mcpServerConfigs
        self.activeMCPServerIDs = activeMCPServerIDs
        self.activeSkills = activeSkills
    }
}

public final class ChatOrchestrator: Sendable {
    private let openAIClient: OpenAIClient
    private let searchService: DuckDuckGoSearchService
    private let mcpManager: MCPManager

    public init(
        openAIClient: OpenAIClient = OpenAIClient(),
        searchService: DuckDuckGoSearchService = DuckDuckGoSearchService(),
        mcpManager: MCPManager = MCPManager()
    ) {
        self.openAIClient = openAIClient
        self.searchService = searchService
        self.mcpManager = mcpManager
    }

    public func runAssistantTurn(
        history: [ChatMessage],
        config: ChatRunConfiguration,
        onEvent: @Sendable (OrchestratorEvent) async -> Void,
        onRequestApproval: @Sendable (ToolApprovalRequest) async -> Bool
    ) async throws -> ChatMessage {
        var assistantMessage = ChatMessage(
            role: .assistant,
            content: "",
            reasoning: "",
            toolCalls: [],
            modelID: config.modelID,
            isStreaming: true
        )
        await onEvent(.updateAssistantMessage(assistantMessage))

        // Build available tool list
        var tools: [OpenAIToolSchema] = []
        if config.webSearchEnabled {
            tools.append(contentsOf: DuckDuckGoSearchService.toolSchemas)
        }
        let mcpTools = await mcpManager.enabledToolDefinitions(
            configs: config.mcpServerConfigs,
            selectedServerIDs: config.activeMCPServerIDs
        )
        for mcpTool in mcpTools {
            tools.append(
                OpenAIToolSchema(
                    name: mcpTool.qualifiedName,
                    description: "[\(mcpTool.serverName)] \(mcpTool.description)",
                    parameters: mcpTool.inputSchema
                )
            )
        }

        // Build base API messages (including any active .md skills)
        let skillsContext = SkillManager.formatSkillsForSystemPrompt(config.activeSkills)
        var apiMessages = OpenAIClient.buildAPIMessages(
            from: history,
            systemPrompt: config.generation.systemPrompt,
            extraSystemContext: skillsContext
        )

        var useTools = !tools.isEmpty
        let maxIterations = max(1, config.generation.maxToolIterations)

        for iteration in 0..<maxIterations {
            if Task.isCancelled { break }

            var turnContent = ""
            var turnReasoning = ""
            var thinkSplitter = ThinkTagStreamSplitter()
            var partialCalls: [Int: (id: String, name: String, arguments: String)] = [:]

            let contentPrefix = assistantMessage.content.isEmpty ? "" : (assistantMessage.content + "\n\n")
            let reasoningPrefix = assistantMessage.reasoning.isEmpty ? "" : (assistantMessage.reasoning + "\n\n")

            do {
                let stream = openAIClient.streamChatCompletion(
                    provider: config.provider,
                    apiKey: config.apiKey,
                    modelID: config.modelID,
                    apiMessages: apiMessages,
                    tools: useTools ? tools : [],
                    generation: config.generation
                )

                for try await delta in stream {
                    if Task.isCancelled { break }
                    if let r = delta.reasoning, !r.isEmpty {
                        turnReasoning += r
                    }
                    if let c = delta.content, !c.isEmpty {
                        let split = thinkSplitter.append(c)
                        turnContent += split.content
                        turnReasoning += split.reasoning
                    }
                    for tc in delta.toolCalls {
                        var current = partialCalls[tc.index] ?? (id: "", name: "", arguments: "")
                        if let id = tc.id, !id.isEmpty { current.id = id }
                        if let name = tc.name, !name.isEmpty { current.name += name }
                        if let args = tc.argumentsChunk, !args.isEmpty { current.arguments += args }
                        partialCalls[tc.index] = current
                    }

                    assistantMessage.content = contentPrefix + turnContent
                    assistantMessage.reasoning = reasoningPrefix + turnReasoning
                    await onEvent(.updateAssistantMessage(assistantMessage))
                }

                let flushed = thinkSplitter.flush()
                turnContent += flushed.content
                turnReasoning += flushed.reasoning
                assistantMessage.content = contentPrefix + turnContent
                assistantMessage.reasoning = reasoningPrefix + turnReasoning
                await onEvent(.updateAssistantMessage(assistantMessage))
            } catch let clientError as OpenAIClientError where useTools && clientError.looksLikeUnsupportedToolsError && iteration == 0 {
                // Model/server does not support native OpenAI tool calling.
                useTools = false
                if config.webSearchEnabled && config.generation.preFetchWebSearchFallback,
                   let latestPrompt = history.last(where: { $0.role == .user })?.content,
                   !latestPrompt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    let callID = "fallback_web_search_\(UUID().uuidString.prefix(8))"
                    let query = String(latestPrompt.prefix(240))
                    let argsJSON = JSONValue.object(["query": .string(query)]).compactString()
                    var record = ToolCallRecord(
                        id: callID,
                        toolName: DuckDuckGoSearchService.searchToolName,
                        displayName: "web_search (auto-fallback)",
                        source: "DuckDuckGo",
                        argumentsJSON: argsJSON,
                        status: .running
                    )
                    assistantMessage.toolCalls.append(record)
                    await onEvent(.updateAssistantMessage(assistantMessage))

                    let start = Date()
                    do {
                        let results = try await searchService.search(query: query, maxResults: 5)
                        let formatted = searchService.formatSearchResults(results, query: query)
                        record.output = formatted
                        record.status = .completed
                        record.durationMs = Int(Date().timeIntervalSince(start) * 1000)
                        let webContext = "Use the following up-to-date DuckDuckGo web search results to answer the user's question accurately and cite URLs when helpful:\n\n\(formatted)"
                        let combinedExtra = [skillsContext, webContext].compactMap { $0 }.joined(separator: "\n\n")
                        apiMessages = OpenAIClient.buildAPIMessages(
                            from: history,
                            systemPrompt: config.generation.systemPrompt,
                            extraSystemContext: combinedExtra
                        )
                    } catch {
                        record.output = "Web search failed: \(error.localizedDescription)"
                        record.isError = true
                        record.status = .failed
                        record.durationMs = Int(Date().timeIntervalSince(start) * 1000)
                    }
                    if let idx = assistantMessage.toolCalls.firstIndex(where: { $0.id == callID }) {
                        assistantMessage.toolCalls[idx] = record
                    }
                    await onEvent(.updateAssistantMessage(assistantMessage))
                }
                continue
            }

            if Task.isCancelled { break }

            // No tool calls -> done!
            let orderedCalls = partialCalls.keys.sorted().compactMap { partialCalls[$0] }.filter { !$0.name.isEmpty }
            if orderedCalls.isEmpty {
                break
            }

            // Append the assistant tool-call turn to API messages
            var assistantTurnObj: [String: JSONValue] = [
                "role": .string("assistant"),
                "content": turnContent.isEmpty ? .null : .string(turnContent)
            ]
            var tcJSONArray: [JSONValue] = []
            var resolvedCalls: [(id: String, name: String, args: String)] = []
            for (idx, raw) in orderedCalls.enumerated() {
                let callID = raw.id.isEmpty ? "call_\(iteration)_\(idx)_\(UUID().uuidString.prefix(6))" : raw.id
                let args = raw.arguments.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "{}" : raw.arguments
                resolvedCalls.append((callID, raw.name, args))
                tcJSONArray.append(.object([
                    "id": .string(callID),
                    "type": .string("function"),
                    "function": .object([
                        "name": .string(raw.name),
                        "arguments": .string(args)
                    ])
                ]))
            }
            assistantTurnObj["tool_calls"] = .array(tcJSONArray)
            apiMessages.append(.object(assistantTurnObj))

            // Execute each tool call sequentially so UI updates cleanly
            for call in resolvedCalls {
                if Task.isCancelled { break }
                let meta = await describeTool(name: call.name, mcpConfigs: config.mcpServerConfigs)
                var record = ToolCallRecord(
                    id: call.id,
                    toolName: call.name,
                    displayName: meta.displayName,
                    source: meta.source,
                    argumentsJSON: call.args,
                    status: meta.requiresApproval ? .pendingApproval : .running
                )
                assistantMessage.toolCalls.append(record)
                await onEvent(.updateAssistantMessage(assistantMessage))

                var toolOutput: String
                var isError = false
                let start = Date()

                if meta.requiresApproval {
                    let approved = await onRequestApproval(
                        ToolApprovalRequest(
                            toolCallID: call.id,
                            toolDisplayName: meta.displayName,
                            serverName: meta.source,
                            argumentsJSON: call.args
                        )
                    )
                    if !approved {
                        record.status = .rejected
                        record.isError = true
                        record.output = "Tool execution was declined by the user."
                        if let idx = assistantMessage.toolCalls.firstIndex(where: { $0.id == call.id }) {
                            assistantMessage.toolCalls[idx] = record
                        }
                        await onEvent(.updateAssistantMessage(assistantMessage))
                        apiMessages.append(.object([
                            "role": .string("tool"),
                            "tool_call_id": .string(call.id),
                            "name": .string(call.name),
                            "content": .string("Tool execution was declined by the user.")
                        ]))
                        continue
                    }
                    record.status = .running
                    if let idx = assistantMessage.toolCalls.firstIndex(where: { $0.id == call.id }) {
                        assistantMessage.toolCalls[idx] = record
                    }
                    await onEvent(.updateAssistantMessage(assistantMessage))
                }

                let execution = await executeTool(name: call.name, argumentsJSON: call.args)
                toolOutput = execution.output
                isError = execution.isError

                record.output = toolOutput
                record.isError = isError
                record.status = isError ? .failed : .completed
                record.durationMs = Int(Date().timeIntervalSince(start) * 1000)

                if let idx = assistantMessage.toolCalls.firstIndex(where: { $0.id == call.id }) {
                    assistantMessage.toolCalls[idx] = record
                }
                await onEvent(.updateAssistantMessage(assistantMessage))

                apiMessages.append(.object([
                    "role": .string("tool"),
                    "tool_call_id": .string(call.id),
                    "name": .string(call.name),
                    "content": .string(toolOutput)
                ]))
            }
        }

        assistantMessage.isStreaming = false
        await onEvent(.finishedAssistantMessage(assistantMessage))
        return assistantMessage
    }

    private func describeTool(
        name: String,
        mcpConfigs: [MCPServerConfig]
    ) async -> (displayName: String, source: String, requiresApproval: Bool) {
        if name == DuckDuckGoSearchService.searchToolName {
            return ("Web Search", "DuckDuckGo", false)
        }
        if name == DuckDuckGoSearchService.fetchToolName {
            return ("Fetch Webpage", "DuckDuckGo", false)
        }
        if let mcpTool = await mcpManager.resolveTool(qualifiedName: name) {
            let needsApproval = mcpConfigs.first(where: { $0.id == mcpTool.serverID })?.requireApproval ?? false
            return (mcpTool.name, mcpTool.serverName, needsApproval)
        }
        return (name, "Tool", false)
    }

    private func executeTool(name: String, argumentsJSON: String) async -> (output: String, isError: Bool) {
        let parsed = JSONValue.parse(jsonString: argumentsJSON) ?? .object([:])

        if name == DuckDuckGoSearchService.searchToolName {
            let query = parsed["query"]?.stringValue ?? ""
            let maxResults = parsed["max_results"]?.intValue ?? 5
            do {
                let results = try await searchService.search(query: query, maxResults: maxResults)
                return (searchService.formatSearchResults(results, query: query), false)
            } catch {
                return ("DuckDuckGo search error: \(error.localizedDescription)", true)
            }
        }

        if name == DuckDuckGoSearchService.fetchToolName {
            let url = parsed["url"]?.stringValue ?? ""
            let maxChars = parsed["max_chars"]?.intValue ?? 8000
            do {
                let text = try await searchService.fetchWebpage(urlString: url, maxChars: maxChars)
                return (text, false)
            } catch {
                return ("Webpage fetch error: \(error.localizedDescription)", true)
            }
        }

        let result = await mcpManager.executeTool(qualifiedName: name, argumentsJSON: argumentsJSON)
        return (result.output, result.isError)
    }
}
