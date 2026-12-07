import Foundation

public struct MCPToolCallResult: Sendable, Equatable {
    public var output: String
    public var isError: Bool

    public init(output: String, isError: Bool) {
        self.output = output
        self.isError = isError
    }
}

public actor MCPClient {
    public let config: MCPServerConfig
    private let transport: any MCPTransport
    private var nextID: Int64 = 1
    private var cachedTools: [MCPToolDefinition] = []

    public init(config: MCPServerConfig) {
        self.config = config
        switch config.transport {
        case .stdio:
            self.transport = StdioMCPTransport(config: config)
        case .http:
            self.transport = HTTPMCPTransport(config: config)
        }
    }

    public func connect() async throws -> [MCPToolDefinition] {
        try await transport.start()

        let initParams: JSONValue = .object([
            "protocolVersion": .string("2024-11-05"),
            "capabilities": .object([:]),
            "clientInfo": .object([
                "name": .string("NovoChat"),
                "version": .string("1.0.0")
            ])
        ])
        _ = try await sendRequest(method: "initialize", params: initParams, timeoutSeconds: 25)
        try? await transport.sendNotification(method: "notifications/initialized", params: nil)

        let tools = try await refreshTools()
        return tools
    }

    public func refreshTools() async throws -> [MCPToolDefinition] {
        let result = try await sendRequest(method: "tools/list", params: .object([:]), timeoutSeconds: 20)
        var discovered: [MCPToolDefinition] = []
        if let list = result["tools"]?.arrayValue {
            for item in list {
                guard let name = item["name"]?.stringValue, !name.isEmpty else { continue }
                let description = item["description"]?.stringValue ?? ""
                let schema = item["inputSchema"] ?? .object([
                    "type": .string("object"),
                    "properties": .object([:])
                ])
                let qualified = Self.qualifiedToolName(serverKey: config.sanitizedKey, toolName: name)
                discovered.append(
                    MCPToolDefinition(
                        serverID: config.id,
                        serverName: config.name,
                        name: name,
                        qualifiedName: qualified,
                        description: description,
                        inputSchema: schema
                    )
                )
            }
        }
        self.cachedTools = discovered
        return discovered
    }

    public func callTool(name: String, arguments: JSONValue) async throws -> MCPToolCallResult {
        let params: JSONValue = .object([
            "name": .string(name),
            "arguments": arguments
        ])
        let result = try await sendRequest(method: "tools/call", params: params, timeoutSeconds: 60)
        let isError = result["isError"]?.boolValue ?? false

        var parts: [String] = []
        if let contentArray = result["content"]?.arrayValue {
            for block in contentArray {
                let type = block["type"]?.stringValue ?? "text"
                if type == "text", let text = block["text"]?.stringValue {
                    parts.append(text)
                } else if type == "resource", let res = block["resource"] {
                    if let text = res["text"]?.stringValue {
                        parts.append(text)
                    } else if let uri = res["uri"]?.stringValue {
                        parts.append("[Resource: \(uri)]")
                    }
                } else if type == "image" {
                    let mime = block["mimeType"]?.stringValue ?? "image"
                    parts.append("[Image returned (\(mime))]")
                } else {
                    parts.append(block.prettyPrintedString())
                }
            }
        } else {
            parts.append(result.prettyPrintedString())
        }

        let output = parts.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
        return MCPToolCallResult(output: output.isEmpty ? "(Tool returned empty output)" : output, isError: isError)
    }

    public func disconnect() async {
        await transport.stop()
        cachedTools = []
    }

    public func tools() -> [MCPToolDefinition] {
        cachedTools
    }

    public func logs() async -> [String] {
        await transport.recentLogs()
    }

    private func sendRequest(method: String, params: JSONValue?, timeoutSeconds: Double) async throws -> JSONValue {
        let id = nextID
        nextID += 1
        return try await transport.sendRequest(
            id: id,
            method: method,
            params: params,
            timeoutSeconds: timeoutSeconds
        )
    }

    public static func qualifiedToolName(serverKey: String, toolName: String) -> String {
        let cleanTool = toolName.map { ch -> Character in
            (ch.isLetter || ch.isNumber || ch == "_" || ch == "-") ? ch : "_"
        }
        return "mcp_\(serverKey)__\(String(cleanTool))"
    }
}
