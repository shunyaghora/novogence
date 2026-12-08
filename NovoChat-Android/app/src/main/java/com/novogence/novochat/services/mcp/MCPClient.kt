package com.novogence.novochat.services.mcp

import com.novogence.novochat.data.models.MCPServerConfig
import com.novogence.novochat.data.models.MCPToolDefinition
import com.novogence.novochat.data.models.MCPTransportType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.atomic.AtomicLong

data class MCPToolCallResult(
    val output: String,
    val isError: Boolean
)

class MCPClient(val config: MCPServerConfig) {
    private val transport: MCPTransport = when (config.transport) {
        MCPTransportType.http -> HTTPMCPTransport(config)
        MCPTransportType.stdio -> StdioMCPTransport(config)
    }
    private val nextId = AtomicLong(1L)
    @Volatile
    private var cachedTools: List<MCPToolDefinition> = emptyList()

    suspend fun connect(): List<MCPToolDefinition> {
        transport.start()
        val initParams = buildJsonObject {
            put("protocolVersion", JsonPrimitive("2024-11-05"))
            put("capabilities", buildJsonObject { })
            put("clientInfo", buildJsonObject {
                put("name", JsonPrimitive("NovoChat"))
                put("version", JsonPrimitive("1.0.0"))
            })
        }
        sendRequest("initialize", initParams, timeoutSeconds = 25.0)
        runCatching { transport.sendNotification("notifications/initialized", null) }
        return refreshTools()
    }

    suspend fun refreshTools(): List<MCPToolDefinition> {
        val result = sendRequest("tools/list", buildJsonObject { }, timeoutSeconds = 20.0)
        val discovered = mutableListOf<MCPToolDefinition>()
        val toolsArray = (result as? JsonObject)?.get("tools") as? JsonArray
        toolsArray?.forEach { item ->
            val obj = item as? JsonObject ?: return@forEach
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() } ?: return@forEach
            val description = obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val schema = obj["inputSchema"] ?: buildJsonObject {
                put("type", JsonPrimitive("object"))
                put("properties", buildJsonObject { })
            }
            val qualified = qualifiedToolName(config.sanitizedKey, name)
            discovered.add(
                MCPToolDefinition(
                    serverID = config.id,
                    serverName = config.name,
                    name = name,
                    qualifiedName = qualified,
                    description = description,
                    inputSchema = schema
                )
            )
        }
        cachedTools = discovered
        return discovered
    }

    suspend fun callTool(name: String, arguments: JsonObject): MCPToolCallResult {
        val params = buildJsonObject {
            put("name", JsonPrimitive(name))
            put("arguments", arguments)
        }
        val result = sendRequest("tools/call", params, timeoutSeconds = 60.0)
        val obj = result as? JsonObject
        val isError = obj?.get("isError")?.jsonPrimitive?.booleanOrNull ?: false

        val parts = mutableListOf<String>()
        val contentArray = obj?.get("content") as? JsonArray
        if (contentArray != null) {
            for (el in contentArray) {
                val block = el as? JsonObject
                if (block == null) {
                    parts.add(el.toString())
                    continue
                }
                val type = block["type"]?.jsonPrimitive?.contentOrNull ?: "text"
                when (type) {
                    "text" -> block["text"]?.jsonPrimitive?.contentOrNull?.let(parts::add)
                    "resource" -> {
                        val res = block["resource"] as? JsonObject
                        val text = res?.get("text")?.jsonPrimitive?.contentOrNull
                        val uri = res?.get("uri")?.jsonPrimitive?.contentOrNull
                        when {
                            text != null -> parts.add(text)
                            uri != null -> parts.add("[Resource: $uri]")
                            else -> parts.add(block.toString())
                        }
                    }

                    "image" -> {
                        val mime = block["mimeType"]?.jsonPrimitive?.contentOrNull ?: "image"
                        parts.add("[Image returned ($mime)]")
                    }

                    else -> parts.add(block.toString())
                }
            }
        } else {
            parts.add(result.toString())
        }

        val output = parts.joinToString("\n").trim()
        return MCPToolCallResult(
            output = output.ifEmpty { "(Tool returned empty output)" },
            isError = isError
        )
    }

    suspend fun disconnect() {
        transport.stop()
        cachedTools = emptyList()
    }

    fun tools(): List<MCPToolDefinition> = cachedTools

    suspend fun logs(): List<String> = transport.recentLogs()

    private suspend fun sendRequest(method: String, params: JsonElement?, timeoutSeconds: Double): JsonElement {
        val id = nextId.getAndIncrement()
        return transport.sendRequest(id, method, params, timeoutSeconds)
    }

    companion object {
        fun qualifiedToolName(serverKey: String, toolName: String): String {
            val cleanTool = toolName.map { ch ->
                if (ch.isLetterOrDigit() || ch == '_' || ch == '-') ch else '_'
            }.joinToString("")
            return "mcp_${serverKey}__$cleanTool"
        }
    }
}
