import Foundation

public enum MCPTransportType: String, Codable, Sendable, CaseIterable, Identifiable {
    case stdio
    case http

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .stdio: return "Stdio (Local Process)"
        case .http: return "HTTP (Streamable / SSE)"
        }
    }
}

public struct MCPServerConfig: Identifiable, Codable, Sendable, Equatable, Hashable {
    public var id: UUID
    public var name: String
    public var enabled: Bool
    public var transport: MCPTransportType
    public var command: String
    public var args: [String]
    public var env: [KeyValuePair]
    public var workingDirectory: String
    public var url: String
    public var headers: [KeyValuePair]
    public var requireApproval: Bool
    public var disabledTools: Set<String>

    public init(
        id: UUID = UUID(),
        name: String,
        enabled: Bool = true,
        transport: MCPTransportType = .stdio,
        command: String = "",
        args: [String] = [],
        env: [KeyValuePair] = [],
        workingDirectory: String = "",
        url: String = "",
        headers: [KeyValuePair] = [],
        requireApproval: Bool = false,
        disabledTools: Set<String> = []
    ) {
        self.id = id
        self.name = name
        self.enabled = enabled
        self.transport = transport
        self.command = command
        self.args = args
        self.env = env
        self.workingDirectory = workingDirectory
        self.url = url
        self.headers = headers
        self.requireApproval = requireApproval
        self.disabledTools = disabledTools
    }

    public var sanitizedKey: String {
        let allowed = name.lowercased().map { ch -> Character in
            (ch.isLetter || ch.isNumber) ? ch : "_"
        }
        let cleaned = String(allowed)
            .split(separator: "_")
            .joined(separator: "_")
        return cleaned.isEmpty ? id.uuidString.prefix(8).lowercased() : String(cleaned.prefix(24))
    }

    /// Parses standard Claude Desktop / Cursor / Open WebUI `{"mcpServers": {...}}` JSON format.
    public static func importFromStandardJSON(_ jsonText: String) throws -> [MCPServerConfig] {
        guard let data = jsonText.data(using: .utf8) else {
            throw NSError(domain: "NovoChat.MCP", code: 1, userInfo: [NSLocalizedDescriptionKey: "Invalid UTF-8 JSON"])
        }
        let root = try JSONDecoder().decode(JSONValue.self, from: data)
        let serversObject: [String: JSONValue]
        if let wrapped = root["mcpServers"]?.objectValue {
            serversObject = wrapped
        } else if let direct = root.objectValue {
            serversObject = direct
        } else {
            throw NSError(domain: "NovoChat.MCP", code: 2, userInfo: [NSLocalizedDescriptionKey: "Expected JSON object with 'mcpServers' key"])
        }

        var configs: [MCPServerConfig] = []
        for (name, value) in serversObject.sorted(by: { $0.key < $1.key }) {
            guard let obj = value.objectValue else { continue }
            if let url = obj["url"]?.stringValue, !url.isEmpty {
                var headers: [KeyValuePair] = []
                if let headerDict = obj["headers"]?.objectValue {
                    headers = headerDict.sorted(by: { $0.key < $1.key }).compactMap { k, v in
                        v.stringValue.map { KeyValuePair(key: k, value: $0) }
                    }
                }
                configs.append(
                    MCPServerConfig(
                        name: name,
                        enabled: true,
                        transport: .http,
                        url: url,
                        headers: headers
                    )
                )
            } else if let command = obj["command"]?.stringValue, !command.isEmpty {
                let args = obj["args"]?.arrayValue?.compactMap(\.stringValue) ?? []
                var env: [KeyValuePair] = []
                if let envDict = obj["env"]?.objectValue {
                    env = envDict.sorted(by: { $0.key < $1.key }).compactMap { k, v in
                        v.stringValue.map { KeyValuePair(key: k, value: $0) }
                    }
                }
                let cwd = obj["cwd"]?.stringValue ?? ""
                configs.append(
                    MCPServerConfig(
                        name: name,
                        enabled: true,
                        transport: .stdio,
                        command: command,
                        args: args,
                        env: env,
                        workingDirectory: cwd
                    )
                )
            }
        }
        return configs
    }

    public static func exportToStandardJSON(_ servers: [MCPServerConfig]) -> String {
        var map: [String: JSONValue] = [:]
        for server in servers {
            switch server.transport {
            case .stdio:
                var entry: [String: JSONValue] = [
                    "command": .string(server.command),
                    "args": .array(server.args.map { .string($0) })
                ]
                if !server.env.isEmpty {
                    var envMap: [String: JSONValue] = [:]
                    for pair in server.env where !pair.key.isEmpty {
                        envMap[pair.key] = .string(pair.value)
                    }
                    entry["env"] = .object(envMap)
                }
                if !server.workingDirectory.isEmpty {
                    entry["cwd"] = .string(server.workingDirectory)
                }
                map[server.name] = .object(entry)
            case .http:
                var entry: [String: JSONValue] = [
                    "url": .string(server.url)
                ]
                if !server.headers.isEmpty {
                    var headerMap: [String: JSONValue] = [:]
                    for pair in server.headers where !pair.key.isEmpty {
                        headerMap[pair.key] = .string(pair.value)
                    }
                    entry["headers"] = .object(headerMap)
                }
                map[server.name] = .object(entry)
            }
        }
        return JSONValue.object(["mcpServers": .object(map)]).prettyPrintedString()
    }
}

public struct MCPToolDefinition: Identifiable, Codable, Sendable, Equatable, Hashable {
    public var id: String { qualifiedName }
    public var serverID: UUID
    public var serverName: String
    public var name: String
    public var qualifiedName: String
    public var description: String
    public var inputSchema: JSONValue

    public init(
        serverID: UUID,
        serverName: String,
        name: String,
        qualifiedName: String,
        description: String,
        inputSchema: JSONValue
    ) {
        self.serverID = serverID
        self.serverName = serverName
        self.name = name
        self.qualifiedName = qualifiedName
        self.description = description
        self.inputSchema = inputSchema
    }
}

public enum MCPServerConnectionState: Sendable, Equatable {
    case disconnected
    case connecting
    case connected(toolCount: Int)
    case error(String)

    public var label: String {
        switch self {
        case .disconnected: return "Disconnected"
        case .connecting: return "Connecting..."
        case .connected(let count): return "Connected (\(count) tool\(count == 1 ? "" : "s"))"
        case .error(let msg): return "Error: \(msg)"
        }
    }

    public var isConnected: Bool {
        if case .connected = self { return true }
        return false
    }
}
