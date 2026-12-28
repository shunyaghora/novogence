package com.novogence.novobot.services.mcp

import com.novogence.novobot.data.models.MCPServerConfig
import com.novogence.novobot.data.models.MCPServerConnectionState
import com.novogence.novobot.data.models.MCPServerSnapshot
import com.novogence.novobot.data.models.MCPToolDefinition
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

class MCPManager {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val clients = mutableMapOf<String, MCPClient>()
    private val states = mutableMapOf<String, MCPServerConnectionState>()
    private val toolsByServer = mutableMapOf<String, List<MCPToolDefinition>>()

    suspend fun syncServers(configs: List<MCPServerConfig>): Map<String, MCPServerSnapshot> {
        val activeIDs = configs.filter { it.enabled }.map { it.id }.toSet()

        val toDisconnect = mutex.withLock {
            clients.keys.filter { it !in activeIDs }
        }
        for (id in toDisconnect) {
            disconnectServer(id)
        }

        for (config in configs.filter { it.enabled }) {
            val needsConnect = mutex.withLock {
                val existing = clients[config.id]
                if (existing != null) {
                    existing.config != config || states[config.id]?.isConnected != true
                } else {
                    true
                }
            }
            if (needsConnect) {
                connectServer(config)
            }
        }

        return allSnapshots(configs.map { it.id })
    }

    suspend fun connectServer(config: MCPServerConfig): MCPServerSnapshot {
        val existing = mutex.withLock { clients.remove(config.id) }
        existing?.disconnect()

        val client = MCPClient(config)
        mutex.withLock {
            clients[config.id] = client
            states[config.id] = MCPServerConnectionState.Connecting
        }

        try {
            val tools = client.connect()
            mutex.withLock {
                toolsByServer[config.id] = tools
                states[config.id] = MCPServerConnectionState.Connected(tools.size)
            }
        } catch (e: Exception) {
            mutex.withLock {
                toolsByServer[config.id] = emptyList()
                states[config.id] = MCPServerConnectionState.Error(e.localizedMessage ?: e.message ?: "Connection failed")
            }
        }

        val logs = client.logs()
        return mutex.withLock {
            MCPServerSnapshot(
                serverID = config.id,
                state = states[config.id] ?: MCPServerConnectionState.Disconnected,
                tools = toolsByServer[config.id] ?: emptyList(),
                logs = logs
            )
        }
    }

    suspend fun disconnectServer(id: String) {
        val client = mutex.withLock {
            toolsByServer.remove(id)
            states[id] = MCPServerConnectionState.Disconnected
            clients.remove(id)
        }
        client?.disconnect()
    }

    suspend fun disconnectAll() {
        val allClients = mutex.withLock {
            val copy = clients.values.toList()
            clients.clear()
            toolsByServer.clear()
            states.clear()
            copy
        }
        for (client in allClients) {
            client.disconnect()
        }
    }

    suspend fun allSnapshots(serverIDs: List<String>): Map<String, MCPServerSnapshot> {
        val result = mutableMapOf<String, MCPServerSnapshot>()
        for (id in serverIDs) {
            val client = mutex.withLock { clients[id] }
            val logs = client?.logs() ?: emptyList()
            mutex.withLock {
                result[id] = MCPServerSnapshot(
                    serverID = id,
                    state = states[id] ?: MCPServerConnectionState.Disconnected,
                    tools = toolsByServer[id] ?: emptyList(),
                    logs = logs
                )
            }
        }
        return result
    }

    suspend fun enabledToolDefinitions(
        configs: List<MCPServerConfig>,
        selectedServerIDs: Set<String>? = null
    ): List<MCPToolDefinition> = mutex.withLock {
        val list = mutableListOf<MCPToolDefinition>()
        for (config in configs) {
            if (!config.enabled) continue
            if (selectedServerIDs != null && config.id !in selectedServerIDs) continue
            val serverTools = toolsByServer[config.id] ?: emptyList()
            for (tool in serverTools) {
                if (tool.name !in config.disabledTools) {
                    list.add(tool)
                }
            }
        }
        list
    }

    suspend fun resolveTool(qualifiedName: String): MCPToolDefinition? = mutex.withLock {
        for (tools in toolsByServer.values) {
            val match = tools.firstOrNull { it.qualifiedName == qualifiedName }
            if (match != null) return@withLock match
        }
        null
    }

    suspend fun findEnabledToolByName(
        configs: List<MCPServerConfig>,
        selectedServerIDs: Set<String>?,
        toolName: String
    ): MCPToolDefinition? {
        val matches = enabledToolDefinitions(configs, selectedServerIDs)
            .filter { it.name.equals(toolName, ignoreCase = true) }
        return matches.firstOrNull { it.serverName.contains("workspace", ignoreCase = true) }
            ?: matches.firstOrNull()
    }

    suspend fun isServerConnected(serverID: String): Boolean = mutex.withLock {
        clients[serverID] != null && states[serverID]?.isConnected == true
    }

    suspend fun executeTool(qualifiedName: String, argumentsJSON: String): MCPToolCallResult {
        return executeToolWithFallback(
            qualifiedName = qualifiedName,
            fallbackToolName = null,
            serverID = null,
            argumentsJSON = argumentsJSON
        )
    }

    suspend fun executeToolWithFallback(
        qualifiedName: String,
        fallbackToolName: String?,
        serverID: String?,
        argumentsJSON: String
    ): MCPToolCallResult {
        val (tool, client) = mutex.withLock {
            val exact = toolsByServer.values.flatten().firstOrNull { it.qualifiedName == qualifiedName }
            val resolved = exact ?: run {
                val rawTarget = fallbackToolName?.takeIf { it.isNotBlank() }
                    ?: com.novogence.novobot.data.models.AutomationMcpHelper.extractRawMcpToolName(qualifiedName)
                val serverTools = serverID?.let { toolsByServer[it] }
                serverTools?.firstOrNull { it.name.equals(rawTarget, ignoreCase = true) }
                    ?: toolsByServer.values.flatten().firstOrNull { it.name.equals(rawTarget, ignoreCase = true) }
            }
            resolved to (resolved?.let { clients[it.serverID] })
        }
        if (tool == null || client == null) {
            return MCPToolCallResult(
                output = "MCP tool '$qualifiedName' is not available or its server is disconnected.",
                isError = true
            )
        }

        val argsObj = try {
            json.parseToJsonElement(argumentsJSON) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: buildJsonObject { }

        return try {
            client.callTool(tool.name, argsObj)
        } catch (e: Exception) {
            MCPToolCallResult(
                output = "MCP tool execution failed: ${e.localizedMessage ?: e.message}",
                isError = true
            )
        }
    }
}
