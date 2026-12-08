import Foundation

public enum OpenAIClientError: Error, LocalizedError, Sendable {
    case invalidURL(String)
    case httpError(statusCode: Int, message: String)
    case decodingError(String)
    case emptyModelSelection

    public var errorDescription: String? {
        switch self {
        case .invalidURL(let url): return "Invalid API URL: \(url)"
        case .httpError(let code, let message): return "API error (HTTP \(code)): \(message)"
        case .decodingError(let msg): return "Failed to parse API response: \(msg)"
        case .emptyModelSelection: return "Please select a model before sending a message."
        }
    }

    public var looksLikeUnsupportedToolsError: Bool {
        if case .httpError(let code, let msg) = self, (400...422).contains(code) {
            let lower = msg.lowercased()
            return lower.contains("tool") || lower.contains("function")
        }
        return false
    }
}

public struct OpenAIToolSchema: Sendable, Equatable {
    public var name: String
    public var description: String
    public var parameters: JSONValue

    public init(name: String, description: String, parameters: JSONValue) {
        self.name = name
        self.description = description
        self.parameters = parameters
    }

    public func toJSONValue() -> JSONValue {
        .object([
            "type": .string("function"),
            "function": .object([
                "name": .string(name),
                "description": .string(description),
                "parameters": parameters
            ])
        ])
    }
}

public struct StreamToolCallDelta: Sendable, Equatable {
    public var index: Int
    public var id: String?
    public var name: String?
    public var argumentsChunk: String?

    public init(index: Int, id: String? = nil, name: String? = nil, argumentsChunk: String? = nil) {
        self.index = index
        self.id = id
        self.name = name
        self.argumentsChunk = argumentsChunk
    }
}

public struct StreamDelta: Sendable, Equatable {
    public var content: String?
    public var reasoning: String?
    public var toolCalls: [StreamToolCallDelta]
    public var finishReason: String?
    public var isDone: Bool

    public init(
        content: String? = nil,
        reasoning: String? = nil,
        toolCalls: [StreamToolCallDelta] = [],
        finishReason: String? = nil,
        isDone: Bool = false
    ) {
        self.content = content
        self.reasoning = reasoning
        self.toolCalls = toolCalls
        self.finishReason = finishReason
        self.isDone = isDone
    }
}

/// Parses individual Server-Sent Events lines from OpenAI-compatible `/chat/completions` streams.
public struct OpenAISSEParser: Sendable {
    public init() {}

    public func parseLine(_ rawLine: String) -> StreamDelta? {
        let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
        guard line.hasPrefix("data:") else { return nil }
        let payload = String(line.dropFirst(5)).trimmingCharacters(in: .whitespaces)
        if payload.isEmpty { return nil }
        if payload == "[DONE]" {
            return StreamDelta(isDone: true)
        }
        guard let data = payload.data(using: .utf8),
              let json = try? JSONDecoder().decode(JSONValue.self, from: data),
              let firstChoice = json["choices"]?[0] else {
            return nil
        }

        let delta = firstChoice["delta"]
        let content = delta?["content"]?.stringValue
        let reasoning = delta?["reasoning_content"]?.stringValue
            ?? delta?["reasoning"]?.stringValue
        let finishReason = firstChoice["finish_reason"]?.stringValue

        var toolCallDeltas: [StreamToolCallDelta] = []
        if let tcArray = delta?["tool_calls"]?.arrayValue {
            for (fallbackIdx, item) in tcArray.enumerated() {
                let idx = item["index"]?.intValue ?? fallbackIdx
                let id = item["id"]?.stringValue
                let fn = item["function"]
                let name = fn?["name"]?.stringValue
                let args = fn?["arguments"]?.stringValue
                toolCallDeltas.append(
                    StreamToolCallDelta(index: idx, id: id, name: name, argumentsChunk: args)
                )
            }
        }

        if content == nil && reasoning == nil && toolCallDeltas.isEmpty && finishReason == nil {
            return nil
        }

        return StreamDelta(
            content: content,
            reasoning: reasoning,
            toolCalls: toolCallDeltas,
            finishReason: finishReason,
            isDone: false
        )
    }
}

/// Splits inline `<think>...</think>` blocks emitted inside `delta.content` by reasoning models.
public struct ThinkTagStreamSplitter: Sendable {
    private var insideThink = false
    private var buffer = ""

    public init() {}

    public mutating func append(_ chunk: String) -> (content: String, reasoning: String) {
        buffer += chunk
        var outContent = ""
        var outReasoning = ""

        while !buffer.isEmpty {
            if !insideThink {
                if let range = buffer.range(of: "<think>") {
                    outContent += String(buffer[..<range.lowerBound])
                    buffer = String(buffer[range.upperBound...])
                    insideThink = true
                } else {
                    let keepTail = longestTagPrefixSuffix(in: buffer, tag: "<think>")
                    let splitIdx = buffer.index(buffer.endIndex, offsetBy: -keepTail)
                    outContent += String(buffer[..<splitIdx])
                    buffer = String(buffer[splitIdx...])
                    break
                }
            } else {
                if let range = buffer.range(of: "</think>") {
                    outReasoning += String(buffer[..<range.lowerBound])
                    buffer = String(buffer[range.upperBound...])
                    insideThink = false
                } else {
                    let keepTail = longestTagPrefixSuffix(in: buffer, tag: "</think>")
                    let splitIdx = buffer.index(buffer.endIndex, offsetBy: -keepTail)
                    outReasoning += String(buffer[..<splitIdx])
                    buffer = String(buffer[splitIdx...])
                    break
                }
            }
        }

        return (outContent, outReasoning)
    }

    public mutating func flush() -> (content: String, reasoning: String) {
        defer { buffer = "" }
        if insideThink {
            return ("", buffer)
        }
        return (buffer, "")
    }

    private func longestTagPrefixSuffix(in text: String, tag: String) -> Int {
        let maxLen = min(text.count, tag.count - 1)
        guard maxLen > 0 else { return 0 }
        for len in stride(from: maxLen, through: 1, by: -1) {
            if text.hasSuffix(String(tag.prefix(len))) {
                return len
            }
        }
        return 0
    }
}

private final class SelfSignedTLSDelegate: NSObject, URLSessionDelegate, Sendable {
    func urlSession(
        _ session: URLSession,
        didReceive challenge: URLAuthenticationChallenge
    ) async -> (URLSession.AuthChallengeDisposition, URLCredential?) {
        if challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust,
           let trust = challenge.protectionSpace.serverTrust {
            return (.useCredential, URLCredential(trust: trust))
        }
        return (.performDefaultHandling, nil)
    }
}

public struct ModelFetchResult: Sendable {
    public var models: [ModelInfo]
    public var latencyMs: Int
}

public final class OpenAIClient: Sendable {
    public init() {}

    private func makeSession(provider: APIProviderConfig, timeoutSeconds: Double) -> URLSession {
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = timeoutSeconds
        config.timeoutIntervalForResource = max(timeoutSeconds * 4, 300)
        if provider.allowSelfSignedTLS {
            return URLSession(configuration: config, delegate: SelfSignedTLSDelegate(), delegateQueue: nil)
        }
        return URLSession(configuration: config)
    }

    private func applyHeaders(
        to request: inout URLRequest,
        provider: APIProviderConfig,
        apiKey: String?
    ) {
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let apiKey, !apiKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            request.setValue("Bearer \(apiKey.trimmingCharacters(in: .whitespacesAndNewlines))", forHTTPHeaderField: "Authorization")
        }
        for header in provider.customHeaders where !header.key.trimmingCharacters(in: .whitespaces).isEmpty {
            request.setValue(header.value, forHTTPHeaderField: header.key)
        }
    }

    public func fetchModels(
        provider: APIProviderConfig,
        apiKey: String?,
        timeoutSeconds: Double = 20
    ) async throws -> ModelFetchResult {
        guard let url = provider.endpointURL(path: "/models") else {
            throw OpenAIClientError.invalidURL(provider.baseURL)
        }
        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        applyHeaders(to: &request, provider: provider, apiKey: apiKey)

        let session = makeSession(provider: provider, timeoutSeconds: timeoutSeconds)
        defer { session.finishTasksAndInvalidate() }

        let start = Date()
        let (data, response) = try await session.data(for: request)
        let latencyMs = Int(Date().timeIntervalSince(start).magnitude * 1000)

        if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            let body = String(data: data, encoding: .utf8) ?? "HTTP \(http.statusCode)"
            throw OpenAIClientError.httpError(statusCode: http.statusCode, message: body)
        }

        let json = try JSONDecoder().decode(JSONValue.self, from: data)
        var models: [ModelInfo] = []
        if let list = json["data"]?.arrayValue {
            for item in list {
                if let id = item["id"]?.stringValue {
                    models.append(ModelInfo(id: id, ownedBy: item["owned_by"]?.stringValue))
                }
            }
        } else if let list = json["models"]?.arrayValue {
            for item in list {
                if let id = item["id"]?.stringValue ?? item["name"]?.stringValue {
                    models.append(ModelInfo(id: id, ownedBy: item["owned_by"]?.stringValue))
                }
            }
        }

        for manual in provider.manualModelIDs where !manual.isEmpty && !models.contains(where: { $0.id == manual }) {
            models.append(ModelInfo(id: manual, ownedBy: "manual"))
        }

        return ModelFetchResult(models: models, latencyMs: latencyMs)
    }

    public func streamChatCompletion(
        provider: APIProviderConfig,
        apiKey: String?,
        modelID: String,
        apiMessages: [JSONValue],
        tools: [OpenAIToolSchema],
        generation: GenerationSettings
    ) -> AsyncThrowingStream<StreamDelta, Error> {
        AsyncThrowingStream { continuation in
            let task = Task {
                do {
                    guard !modelID.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
                        throw OpenAIClientError.emptyModelSelection
                    }
                    guard let url = provider.endpointURL(path: "/chat/completions") else {
                        throw OpenAIClientError.invalidURL(provider.baseURL)
                    }

                    var bodyDict: [String: JSONValue] = [
                        "model": .string(modelID),
                        "messages": .array(apiMessages),
                        "stream": .bool(true),
                        "temperature": .double(generation.temperature),
                        "top_p": .double(generation.topP)
                    ]
                    if let maxTokens = generation.maxTokens, maxTokens > 0 {
                        bodyDict["max_tokens"] = .int(Int64(maxTokens))
                    }
                    if !tools.isEmpty {
                        bodyDict["tools"] = .array(tools.map { $0.toJSONValue() })
                        bodyDict["tool_choice"] = .string("auto")
                    }

                    var request = URLRequest(url: url)
                    request.httpMethod = "POST"
                    request.setValue("application/json", forHTTPHeaderField: "Content-Type")
                    applyHeaders(to: &request, provider: provider, apiKey: apiKey)
                    request.setValue("text/event-stream", forHTTPHeaderField: "Accept")
                    request.httpBody = try JSONEncoder().encode(JSONValue.object(bodyDict))

                    let session = makeSession(provider: provider, timeoutSeconds: generation.timeoutSeconds)
                    defer { session.finishTasksAndInvalidate() }

                    let (bytes, response) = try await session.bytes(for: request)
                    if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
                        var errorData = Data()
                        for try await byte in bytes {
                            errorData.append(byte)
                            if errorData.count > 16_384 { break }
                        }
                        let msg = String(data: errorData, encoding: .utf8) ?? "HTTP \(http.statusCode)"
                        throw OpenAIClientError.httpError(statusCode: http.statusCode, message: msg)
                    }

                    let parser = OpenAISSEParser()
                    for try await line in bytes.lines {
                        if Task.isCancelled { break }
                        if let delta = parser.parseLine(line) {
                            continuation.yield(delta)
                            if delta.isDone {
                                break
                            }
                        }
                    }
                    continuation.finish()
                } catch {
                    continuation.finish(throwing: error)
                }
            }

            continuation.onTermination = { _ in
                task.cancel()
            }
        }
    }

    public func generateTitle(
        provider: APIProviderConfig,
        apiKey: String?,
        modelID: String,
        userPrompt: String,
        assistantReply: String,
        timeoutSeconds: Double = 60
    ) async throws -> String {
        guard let url = provider.endpointURL(path: "/chat/completions") else {
            throw OpenAIClientError.invalidURL(provider.baseURL)
        }
        let snippet = """
        User: \(userPrompt.prefix(600))
        Assistant: \(assistantReply.prefix(600))
        """
        let body: JSONValue = .object([
            "model": .string(modelID),
            "stream": .bool(false),
            "temperature": .double(0.3),
            "max_tokens": .int(1024),
            "messages": .array([
                .object([
                    "role": .string("system"),
                    "content": .string("You generate concise conversation titles. Reply with ONLY a plain 3 to 6 word title summarizing the topic. Do not include quotes, markdown, labels like 'Title:', or explanations.")
                ]),
                .object([
                    "role": .string("user"),
                    "content": .string("Create a short 3 to 6 word title for this conversation:\n\n\(snippet)")
                ])
            ])
        ])

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        applyHeaders(to: &request, provider: provider, apiKey: apiKey)
        request.httpBody = try JSONEncoder().encode(body)

        let session = makeSession(provider: provider, timeoutSeconds: timeoutSeconds)
        defer { session.finishTasksAndInvalidate() }

        let (data, response) = try await session.data(for: request)
        if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            let msg = String(data: data, encoding: .utf8) ?? "HTTP \(http.statusCode)"
            throw OpenAIClientError.httpError(statusCode: http.statusCode, message: msg)
        }

        let json = try JSONDecoder().decode(JSONValue.self, from: data)
        let rawContent = json["choices"]?[0]?["message"]?["content"]?.stringValue ?? ""
        guard let cleaned = Self.extractCleanTitle(from: rawContent) else {
            throw OpenAIClientError.decodingError("Model returned an empty title (reasoning may have exhausted tokens).")
        }
        return cleaned
    }

    public static func extractCleanTitle(from rawResponse: String) -> String? {
        var text = rawResponse
        // Remove closed <think>...</think> blocks (case-insensitive, multiline)
        if let regex = try? NSRegularExpression(pattern: "(?is)<think>.*?</think>") {
            text = regex.stringByReplacingMatches(
                in: text,
                range: NSRange(text.startIndex..., in: text),
                withTemplate: ""
            )
        }
        // If an unclosed <think> tag remains, discard everything from <think> onward
        if let unclosed = text.range(of: "<think>", options: .caseInsensitive) {
            text = String(text[..<unclosed.lowerBound])
        }
        // Pick the first meaningful non-empty line
        let lines = text
            .components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        guard var line = lines.first else { return nil }

        // Strip common prefixes like "Title:" or Markdown headings
        for prefix in ["title:", "chat title:", "conversation title:", "### ", "## ", "# "] {
            if line.lowercased().hasPrefix(prefix) {
                line = String(line.dropFirst(prefix.count)).trimmingCharacters(in: .whitespacesAndNewlines)
            }
        }
        // Strip surrounding markdown bold/code and quotes
        line = line
            .replacingOccurrences(of: "**", with: "")
            .replacingOccurrences(of: "`", with: "")
            .trimmingCharacters(in: CharacterSet(charactersIn: "\"'“”‘’*"))
            .trimmingCharacters(in: .whitespacesAndNewlines)
        while line.hasSuffix(".") || line.hasSuffix(":") {
            line.removeLast()
            line = line.trimmingCharacters(in: .whitespacesAndNewlines)
        }
        guard !line.isEmpty else { return nil }
        return String(line.prefix(80))
    }

    /// Converts conversation messages into OpenAI-compatible JSON message payloads (supporting vision images, document context, and tool calls).
    public static func buildAPIMessages(
        from messages: [ChatMessage],
        systemPrompt: String,
        extraSystemContext: String? = nil
    ) -> [JSONValue] {
        var result: [JSONValue] = []

        var combinedSystem = systemPrompt.trimmingCharacters(in: .whitespacesAndNewlines)
        if let extra = extraSystemContext?.trimmingCharacters(in: .whitespacesAndNewlines), !extra.isEmpty {
            combinedSystem = combinedSystem.isEmpty ? extra : "\(combinedSystem)\n\n\(extra)"
        }
        if !combinedSystem.isEmpty {
            result.append(.object([
                "role": .string("system"),
                "content": .string(combinedSystem)
            ]))
        }

        for msg in messages {
            switch msg.role {
            case .system:
                result.append(.object([
                    "role": .string("system"),
                    "content": .string(msg.content)
                ]))

            case .user:
                let imageAttachments = msg.attachments.filter { $0.kind == .image && $0.imageBase64 != nil }
                let docAttachments = msg.attachments.filter { $0.kind == .document }
                var composedText = msg.content

                if !docAttachments.isEmpty {
                    let docBlocks = docAttachments.compactMap { doc -> String? in
                        guard let text = doc.extractedText, !text.isEmpty else { return nil }
                        let pageMeta = doc.pageCount.map { " pages=\"\($0)\"" } ?? ""
                        let truncMeta = doc.truncated ? " truncated=\"true\"" : ""
                        return "<attached_document name=\"\(doc.filename)\"\(pageMeta)\(truncMeta)>\n\(text)\n</attached_document>"
                    }
                    if !docBlocks.isEmpty {
                        let docsJoined = docBlocks.joined(separator: "\n\n")
                        composedText = composedText.isEmpty ? docsJoined : "\(docsJoined)\n\n\(composedText)"
                    }
                }

                // Include optional OCR text from images when enabled
                let imageOCRBlocks = imageAttachments.compactMap { img -> String? in
                    guard let ocr = img.ocrText, !ocr.isEmpty else { return nil }
                    return "<image_ocr name=\"\(img.filename)\">\n\(ocr)\n</image_ocr>"
                }
                if !imageOCRBlocks.isEmpty {
                    let ocrJoined = imageOCRBlocks.joined(separator: "\n\n")
                    composedText = composedText.isEmpty ? ocrJoined : "\(ocrJoined)\n\n\(composedText)"
                }

                if imageAttachments.isEmpty {
                    result.append(.object([
                        "role": .string("user"),
                        "content": .string(composedText)
                    ]))
                } else {
                    var parts: [JSONValue] = []
                    if !composedText.isEmpty {
                        parts.append(.object([
                            "type": .string("text"),
                            "text": .string(composedText)
                        ]))
                    }
                    for img in imageAttachments {
                        if let base64 = img.imageBase64 {
                            let dataURL = "data:\(img.mimeType);base64,\(base64)"
                            parts.append(.object([
                                "type": .string("image_url"),
                                "image_url": .object(["url": .string(dataURL)])
                            ]))
                        }
                    }
                    result.append(.object([
                        "role": .string("user"),
                        "content": .array(parts)
                    ]))
                }

            case .assistant:
                var obj: [String: JSONValue] = [
                    "role": .string("assistant")
                ]
                if !msg.content.isEmpty || msg.toolCalls.isEmpty {
                    obj["content"] = .string(msg.content)
                } else {
                    obj["content"] = .null
                }
                if !msg.toolCalls.isEmpty {
                    let tcValues: [JSONValue] = msg.toolCalls.map { tc in
                        .object([
                            "id": .string(tc.id),
                            "type": .string("function"),
                            "function": .object([
                                "name": .string(tc.toolName),
                                "arguments": .string(tc.argumentsJSON)
                            ])
                        ])
                    }
                    obj["tool_calls"] = .array(tcValues)
                }
                result.append(.object(obj))

                // If tool calls were stored inline on the assistant message, emit their corresponding `tool` result messages right after.
                for tc in msg.toolCalls {
                    if let output = tc.output {
                        result.append(.object([
                            "role": .string("tool"),
                            "tool_call_id": .string(tc.id),
                            "name": .string(tc.toolName),
                            "content": .string(output)
                        ]))
                    }
                }

            case .tool:
                var obj: [String: JSONValue] = [
                    "role": .string("tool"),
                    "content": .string(msg.content)
                ]
                if let tcID = msg.toolCallID {
                    obj["tool_call_id"] = .string(tcID)
                }
                if let name = msg.toolName {
                    obj["name"] = .string(name)
                }
                result.append(.object(obj))
            }
        }
        return result
    }
}
