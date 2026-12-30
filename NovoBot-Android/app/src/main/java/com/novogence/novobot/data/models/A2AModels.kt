package com.novogence.novobot.data.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.UUID

@Serializable
data class A2AAgentConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val enabled: Boolean = true,
    val url: String = "",
    val bearerToken: String = "",
    val headers: List<KeyValuePair> = emptyList(),
    val allowSelfSignedTLS: Boolean = false,
    val requireApproval: Boolean = false,
    val disabledSkills: Set<String> = emptySet()
) {
    val sanitizedKey: String
        get() {
            val mapped = name.lowercase().map { ch ->
                if (ch.isLetterOrDigit()) ch else '_'
            }.joinToString("")
            val cleaned = mapped.split('_').filter { it.isNotEmpty() }.joinToString("_")
            return if (cleaned.isEmpty()) id.take(8).lowercase() else cleaned.take(24)
        }

    val qualifiedToolName: String
        get() = "a2a_$sanitizedKey"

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
     * Builds effective HTTP headers combining the optional Bearer token and custom headers.
     * Bearer token sets Authorization unless blank; custom headers are preserved without duplicating Authorization.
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
            // Remove any case-variant Authorization header before setting the Bearer token.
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
         * Parses `{"a2aAgents": { "Agent Name": { "url": "...", "bearerToken": "...", "headers": {...} } }}`
         * or a direct object map of agent definitions.
         */
        fun importFromStandardJSON(jsonText: String): List<A2AAgentConfig> {
            val root = prettyJson.parseToJsonElement(jsonText)
            val rootObj = root as? JsonObject
                ?: throw IllegalArgumentException("Expected a JSON object with 'a2aAgents' key")
            val agentsObject = (rootObj["a2aAgents"] as? JsonObject)
                ?: (rootObj["agents"] as? JsonObject)
                ?: rootObj

            val configs = mutableListOf<A2AAgentConfig>()
            for ((name, value) in agentsObject.entries.sortedBy { it.key }) {
                val obj = value as? JsonObject ?: continue
                val url = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (url.isEmpty()) continue
                val token = obj["bearerToken"]?.jsonPrimitive?.contentOrNull
                    ?: obj["token"]?.jsonPrimitive?.contentOrNull
                    ?: ""
                val headers = (obj["headers"] as? JsonObject)?.entries?.sortedBy { it.key }?.mapNotNull { (k, v) ->
                    v.jsonPrimitive.contentOrNull?.let { KeyValuePair(key = k, value = it) }
                } ?: emptyList()
                val requireApproval = obj["requireApproval"]?.jsonPrimitive?.booleanOrNull ?: false
                val allowSelfSignedTLS = obj["allowSelfSignedTLS"]?.jsonPrimitive?.booleanOrNull ?: false
                configs.add(
                    A2AAgentConfig(
                        name = name,
                        enabled = true,
                        url = url,
                        bearerToken = token,
                        headers = headers,
                        allowSelfSignedTLS = allowSelfSignedTLS,
                        requireApproval = requireApproval
                    )
                )
            }
            return configs
        }

        fun exportToStandardJSON(agents: List<A2AAgentConfig>): String {
            val root = buildJsonObject {
                put("a2aAgents", buildJsonObject {
                    for (agent in agents) {
                        put(agent.name, buildJsonObject {
                            put("url", JsonPrimitive(agent.url))
                            if (agent.normalizedBearerToken.isNotEmpty()) {
                                put("bearerToken", JsonPrimitive(agent.normalizedBearerToken))
                            }
                            val validHeaders = agent.headers.filter { it.key.isNotBlank() }
                            if (validHeaders.isNotEmpty()) {
                                put("headers", buildJsonObject {
                                    validHeaders.forEach { put(it.key, JsonPrimitive(it.value)) }
                                })
                            }
                            if (agent.allowSelfSignedTLS) {
                                put("allowSelfSignedTLS", JsonPrimitive(true))
                            }
                            if (agent.requireApproval) {
                                put("requireApproval", JsonPrimitive(true))
                            }
                        })
                    }
                })
            }
            return prettyJson.encodeToString(JsonObject.serializer(), root)
        }
    }
}

data class A2ASkillInfo(
    val id: String,
    val name: String,
    val description: String = "",
    val tags: List<String> = emptyList(),
    val examples: List<String> = emptyList()
)

data class A2AAgentCard(
    val name: String,
    val description: String = "",
    val url: String = "",
    val version: String = "",
    val protocolVersion: String = "",
    val supportsStreaming: Boolean = false,
    val supportsPushNotifications: Boolean = false,
    val defaultInputModes: List<String> = emptyList(),
    val defaultOutputModes: List<String> = emptyList(),
    val skills: List<A2ASkillInfo> = emptyList(),
    val cardSourceUrl: String = ""
) {
    val isProtocolV1: Boolean
        get() = protocolVersion.trim().startsWith("1.")
}

sealed class A2AAgentConnectionState {
    data object Disconnected : A2AAgentConnectionState()
    data object Connecting : A2AAgentConnectionState()
    data class Connected(val skillCount: Int) : A2AAgentConnectionState()
    data class Error(val message: String) : A2AAgentConnectionState()

    val label: String
        get() = when (this) {
            is Disconnected -> "Disconnected"
            is Connecting -> "Discovering..."
            is Connected -> if (skillCount > 0) {
                "Connected ($skillCount skill${if (skillCount == 1) "" else "s"})"
            } else {
                "Connected"
            }
            is Error -> "Error: $message"
        }

    val isConnected: Boolean
        get() = this is Connected
}

data class A2AAgentSnapshot(
    val agentID: String,
    val state: A2AAgentConnectionState,
    val card: A2AAgentCard? = null,
    val logs: List<String> = emptyList()
)
