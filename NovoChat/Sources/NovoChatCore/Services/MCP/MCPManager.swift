import Foundation

public struct MCPServerSnapshot: Sendable, Equatable {
    public var serverID: UUID
    public var state: MCPServerConnectionState
    public var tools: [MCPToolDefinition]
    public var logs: [String]

    public init(
        serverID: UUID,
        state: MCPServerConnectionState,
        tools: [MCPToolDefinition],
        logs: [String]
    ) {
        self.serverID = serverID
        self.state = state
        self.tools = tools
        self.logs = logs
    }
}

public actor MCPManager {
    private var clients: [UUID: MCPClient] = [:]
    private var states: [UUID: MCPServerConnectionState] = [:]
    private var toolsByServer: [UUID: [MCPToolDefinition]] = [:]

    public init() {}

    public func syncServers(_ configs: [MCPServerConfig]) async -> [UUID: MCPServerSnapshot] {
        let activeIDs = Set(configs.filter(\.enabled).map(\.id))

        // Disconnect removed or disabled servers
        for (id, client) in clients where !activeIDs.contains(id) {
            await client.disconnect()
            clients.removeValue(forKey: id)
            toolsByServer.removeValue(forKey: id)
            states[id] = .disconnected
        }

        // Connect enabled servers not yet connected
        for config in configs where config.enabled {
            let needsConnect: Bool
            if let existing = clients[config.id] {
                needsConnect = existing.config != config || !(states[config.id]?.isConnected ?? false)
            } else {
                needsConnect = true
            }
            if needsConnect {
                _ = await connectServer(config)
            }
        }

        return await allSnapshots(for: configs.map(\.id))
    }

    public func connectServer(_ config: MCPServerConfig) async -> MCPServerSnapshot {
        if let existing = clients[config.id] {
            await existing.disconnect()
        }
        states[config.id] = .connecting
        let client = MCPClient(config: config)
        clients[config.id] = client

        do {
            let tools = try await client.connect()
            toolsByServer[config.id] = tools
            states[config.id] = .connected(toolCount: tools.count)
        } catch {
            toolsByServer[config.id] = []
            states[config.id] = .error(error.localizedDescription)
        }

        let logs = await client.logs()
        return MCPServerSnapshot(
            serverID: config.id,
            state: states[config.id] ?? .disconnected,
            tools: toolsByServer[config.id] ?? [],
            logs: logs
        )
    }

    public func disconnectServer(id: UUID) async {
        if let client = clients.removeValue(forKey: id) {
            await client.disconnect()
        }
        toolsByServer.removeValue(forKey: id)
        states[id] = .disconnected
    }

    public func disconnectAll() async {
        for (_, client) in clients {
            await client.disconnect()
        }
        clients.removeAll()
        toolsByServer.removeAll()
        states.removeAll()
    }

    public func allSnapshots(for serverIDs: [UUID]) async -> [UUID: MCPServerSnapshot] {
        var result: [UUID: MCPServerSnapshot] = [:]
        for id in serverIDs {
            let logs = await clients[id]?.logs() ?? []
            result[id] = MCPServerSnapshot(
                serverID: id,
                state: states[id] ?? .disconnected,
                tools: toolsByServer[id] ?? [],
                logs: logs
            )
        }
        return result
    }

    public func enabledToolDefinitions(
        configs: [MCPServerConfig],
        selectedServerIDs: Set<UUID>? = nil
    ) -> [MCPToolDefinition] {
        var list: [MCPToolDefinition] = []
        for config in configs where config.enabled {
            if let filter = selectedServerIDs, !filter.contains(config.id) {
                continue
            }
            let serverTools = toolsByServer[config.id] ?? []
            for tool in serverTools where !config.disabledTools.contains(tool.name) {
                list.append(tool)
            }
        }
        return list
    }

    public func resolveTool(qualifiedName: String) -> MCPToolDefinition? {
        for tools in toolsByServer.values {
            if let match = tools.first(where: { $0.qualifiedName == qualifiedName }) {
                return match
            }
        }
        return nil
    }

    public func executeTool(qualifiedName: String, argumentsJSON: String) async -> MCPToolCallResult {
        guard let tool = resolveTool(qualifiedName: qualifiedName),
              let client = clients[tool.serverID] else {
            return MCPToolCallResult(output: "MCP tool '\(qualifiedName)' is not available or its server is disconnected.", isError: true)
        }

        let parsedArgs = JSONValue.parse(jsonString: argumentsJSON) ?? .object([:])
        let argsObject: JSONValue
        if case .object = parsedArgs {
            argsObject = parsedArgs
        } else {
            argsObject = .object([:])
        }

        do {
            return try await client.callTool(name: tool.name, arguments: argsObject)
        } catch {
            return MCPToolCallResult(output: "MCP tool execution failed: \(error.localizedDescription)", isError: true)
        }
    }
}
