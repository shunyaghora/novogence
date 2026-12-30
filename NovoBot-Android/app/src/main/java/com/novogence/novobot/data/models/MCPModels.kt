package com.novogence.novobot.data.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

@Serializable
enum class MCPTransportType {
    http,
    stdio;

    val displayName: String
        get() = when (this) {
            http -> "HTTP (Streamable / SSE)"
            stdio -> "Stdio (Local Process)"
        }
}

@Serializable
data class MCPServerConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val enabled: Boolean = true,
    val transport: MCPTransportType = MCPTransportType.http,
    val command: String = "",
    val args: List<String> = emptyList(),
    val env: List<KeyValuePair> = emptyList(),
    val workingDirectory: String = "",
    val url: String = "",
    val bearerToken: String = "",
    val headers: List<KeyValuePair> = emptyList(),
    val requireApproval: Boolean = false,
    val disabledTools: Set<String> = emptySet()
) {
    val sanitizedKey: String
        get() {
            val mapped = name.lowercase().map { ch ->
                if (ch.isLetterOrDigit()) ch else '_'
            }.joinToString("")
            val cleaned = mapped.split('_').filter { it.isNotEmpty() }.joinToString("_")
            return if (cleaned.isEmpty()) id.take(8).lowercase() else cleaned.take(24)
        }

    /**
     * Normalized bearer token with any accidental leading "Bearer " prefix stripped.
     */
    val normalizedBearerToken: String
        get() {
            val trimmed = bearerToken.trim()
            return if (trimmed.startsWith("Bearer ", ignoreCase = true)) {
                trimmed.substring(7).trim()
            } else {
                trimmed
            }
        }

    /**
     * Builds effective HTTP headers combining optional custom headers and the optional Bearer token.
     * When a Bearer token is provided, it sets Authorization without duplicating case-variant keys.
     */
    fun buildRequestHeaders(): Map<String, String> {
        val result = linkedMapOf<String, String>()
        for (pair in headers) {
            val k = pair.key.trim()
            if (k.isNotEmpty()) {
                result[k] = pair.value
            }
        }
        val token = normalizedBearerToken
        if (token.isNotEmpty()) {
            val existingAuthKey = result.keys.firstOrNull { it.equals("Authorization", ignoreCase = true) }
            if (existingAuthKey != null) {
                result.remove(existingAuthKey)
            }
            result["Authorization"] = "Bearer $token"
        }
        return result
    }

    companion object {
        private val prettyJson = Json {
            prettyPrint = true
            ignoreUnknownKeys = true
        }

        /**
         * Parses standard Claude Desktop / Cursor / Open WebUI `{"mcpServers": {...}}` JSON format.
         */
        fun importFromStandardJSON(jsonText: String): List<MCPServerConfig> {
            val root = prettyJson.parseToJsonElement(jsonText)
            val rootObj = root as? JsonObject
                ?: throw IllegalArgumentException("Expected a JSON object with 'mcpServers' key")
            val serversObject = (rootObj["mcpServers"] as? JsonObject) ?: rootObj

            val configs = mutableListOf<MCPServerConfig>()
            for ((name, value) in serversObject.entries.sortedBy { it.key }) {
                val obj = value as? JsonObject ?: continue
                val url = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val command = obj["command"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (url.isNotEmpty()) {
                    val token = obj["bearerToken"]?.jsonPrimitive?.contentOrNull
                        ?: obj["token"]?.jsonPrimitive?.contentOrNull
                        ?: ""
                    val headers = (obj["headers"] as? JsonObject)?.entries?.sortedBy { it.key }?.mapNotNull { (k, v) ->
                        v.jsonPrimitive.contentOrNull?.let { KeyValuePair(key = k, value = it) }
                    } ?: emptyList()
                    configs.add(
                        MCPServerConfig(
                            name = name,
                            enabled = true,
                            transport = MCPTransportType.http,
                            url = url,
                            bearerToken = token,
                            headers = headers
                        )
                    )
                } else if (command.isNotEmpty()) {
                    val args = (obj["args"] as? JsonArray)?.mapNotNull {
                        it.jsonPrimitive.contentOrNull
                    } ?: emptyList()
                    val env = (obj["env"] as? JsonObject)?.entries?.sortedBy { it.key }?.mapNotNull { (k, v) ->
                        v.jsonPrimitive.contentOrNull?.let { KeyValuePair(key = k, value = it) }
                    } ?: emptyList()
                    val cwd = obj["cwd"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    configs.add(
                        MCPServerConfig(
                            name = name,
                            enabled = true,
                            transport = MCPTransportType.stdio,
                            command = command,
                            args = args,
                            env = env,
                            workingDirectory = cwd
                        )
                    )
                }
            }
            return configs
        }

        fun exportToStandardJSON(servers: List<MCPServerConfig>): String {
            val root = buildJsonObject {
                put("mcpServers", buildJsonObject {
                    for (server in servers) {
                        put(server.name, buildJsonObject {
                            when (server.transport) {
                                MCPTransportType.stdio -> {
                                    put("command", JsonPrimitive(server.command))
                                    put("args", buildJsonArray {
                                        server.args.forEach { add(JsonPrimitive(it)) }
                                    })
                                    val validEnv = server.env.filter { it.key.isNotBlank() }
                                    if (validEnv.isNotEmpty()) {
                                        put("env", buildJsonObject {
                                            validEnv.forEach { put(it.key, JsonPrimitive(it.value)) }
                                        })
                                    }
                                    if (server.workingDirectory.isNotBlank()) {
                                        put("cwd", JsonPrimitive(server.workingDirectory))
                                    }
                                }

                                MCPTransportType.http -> {
                                    put("url", JsonPrimitive(server.url))
                                    if (server.normalizedBearerToken.isNotEmpty()) {
                                        put("bearerToken", JsonPrimitive(server.normalizedBearerToken))
                                    }
                                    val validHeaders = server.headers.filter { it.key.isNotBlank() }
                                    if (validHeaders.isNotEmpty()) {
                                        put("headers", buildJsonObject {
                                            validHeaders.forEach { put(it.key, JsonPrimitive(it.value)) }
                                        })
                                    }
                                }
                            }
                        })
                    }
                })
            }
            return prettyJson.encodeToString(JsonObject.serializer(), root)
        }
    }
}

data class MCPToolDefinition(
    val serverID: String,
    val serverName: String,
    val name: String,
    val qualifiedName: String,
    val description: String,
    val inputSchema: JsonElement
) {
    val id: String get() = qualifiedName
}

sealed class MCPServerConnectionState {
    data object Disconnected : MCPServerConnectionState()
    data object Connecting : MCPServerConnectionState()
    data class Connected(val toolCount: Int) : MCPServerConnectionState()
    data class Error(val message: String) : MCPServerConnectionState()

    val label: String
        get() = when (this) {
            is Disconnected -> "Disconnected"
            is Connecting -> "Connecting..."
            is Connected -> "Connected ($toolCount tool${if (toolCount == 1) "" else "s"})"
            is Error -> "Error: $message"
        }

    val isConnected: Boolean
        get() = this is Connected
}

data class MCPServerSnapshot(
    val serverID: String,
    val state: MCPServerConnectionState,
    val tools: List<MCPToolDefinition>,
    val logs: List<String>
)
