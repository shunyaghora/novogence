package com.novogence.novobot.services.a2a

import com.novogence.novobot.data.models.A2AAgentCard
import com.novogence.novobot.data.models.A2AAgentConfig
import com.novogence.novobot.data.models.A2AAgentConnectionState
import com.novogence.novobot.data.models.A2AAgentSnapshot
import com.novogence.novobot.services.OpenAIToolSchema
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

data class A2AToolDefinition(
    val agentID: String,
    val agentName: String,
    val qualifiedName: String,
    val description: String,
    val schema: OpenAIToolSchema
)

/**
 * Manages connections, Agent Card discovery, OpenAI tool schema generation,
 * and invocation for configured external A2A agents.
 */
class A2AManager {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val clients = mutableMapOf<String, A2AClient>()
    private val states = mutableMapOf<String, A2AAgentConnectionState>()
    private val cards = mutableMapOf<String, A2AAgentCard>()

    suspend fun syncAgents(configs: List<A2AAgentConfig>): Map<String, A2AAgentSnapshot> {
        val activeIDs = configs.filter { it.enabled }.map { it.id }.toSet()

        val toDisconnect = mutex.withLock {
            clients.keys.filter { it !in activeIDs }
        }
        for (id in toDisconnect) {
            disconnectAgent(id)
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
                connectAgent(config)
            }
        }

        return allSnapshots(configs.map { it.id })
    }

    suspend fun connectAgent(config: A2AAgentConfig): A2AAgentSnapshot {
        val client = A2AClient(config)
        mutex.withLock {
            clients[config.id] = client
            states[config.id] = A2AAgentConnectionState.Connecting
        }

        try {
            val card = client.discoverAgentCard()
            mutex.withLock {
                cards[config.id] = card
                states[config.id] = A2AAgentConnectionState.Connected(card.skills.size)
            }
        } catch (e: Exception) {
            mutex.withLock {
                cards.remove(config.id)
                states[config.id] = A2AAgentConnectionState.Error(
                    e.localizedMessage ?: e.message ?: "Discovery failed"
                )
            }
        }

        val logs = client.logs()
        return mutex.withLock {
            A2AAgentSnapshot(
                agentID = config.id,
                state = states[config.id] ?: A2AAgentConnectionState.Disconnected,
                card = cards[config.id],
                logs = logs
            )
        }
    }

    suspend fun disconnectAgent(id: String) {
        mutex.withLock {
            cards.remove(id)
            states[id] = A2AAgentConnectionState.Disconnected
            clients.remove(id)
        }
    }

    suspend fun disconnectAll() {
        mutex.withLock {
            clients.clear()
            cards.clear()
            states.clear()
        }
    }

    suspend fun isAgentConnected(agentID: String): Boolean = mutex.withLock {
        clients[agentID] != null && states[agentID]?.isConnected == true
    }

    suspend fun allSnapshots(agentIDs: List<String>): Map<String, A2AAgentSnapshot> {
        val result = mutableMapOf<String, A2AAgentSnapshot>()
        for (id in agentIDs) {
            val client = mutex.withLock { clients[id] }
            val logs = client?.logs() ?: emptyList()
            mutex.withLock {
                result[id] = A2AAgentSnapshot(
                    agentID = id,
                    state = states[id] ?: A2AAgentConnectionState.Disconnected,
                    card = cards[id],
                    logs = logs
                )
            }
        }
        return result
    }

    /**
     * Exposes every active A2A agent as an LLM-callable tool (`a2a_<sanitizedKey>`).
     * Even if Agent Card discovery hasn't been run yet, an enabled agent with a valid URL
     * can still be invoked directly using its configured name and URL.
     */
    suspend fun enabledToolDefinitions(
        configs: List<A2AAgentConfig>,
        selectedAgentIDs: Set<String>? = null
    ): List<A2AToolDefinition> = mutex.withLock {
        val list = mutableListOf<A2AToolDefinition>()
        for (config in configs) {
            if (!config.enabled) continue
            if (config.url.isBlank()) continue
            if (selectedAgentIDs != null && config.id !in selectedAgentIDs) continue
            val card = cards[config.id]
            val enabledSkills = card?.skills?.filter { it.id !in config.disabledSkills && it.name !in config.disabledSkills }.orEmpty()

            val desc = buildString {
                append("[A2A Agent: ${config.name}] ")
                if (!card?.description.isNullOrBlank()) {
                    append(card!!.description.trim())
                } else {
                    append("Delegate a task or question to external A2A agent '${config.name}'.")
                }
                if (enabledSkills.isNotEmpty()) {
                    append(" Skills: ")
                    append(
                        enabledSkills.take(8).joinToString("; ") { s ->
                            if (s.description.isNotBlank()) "${s.name} (${s.description.take(90)})" else s.name
                        }
                    )
                }
            }

            val parameters = buildJsonObject {
                put("type", JsonPrimitive("object"))
                put("properties", buildJsonObject {
                    put("message", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("The prompt, task, or question to delegate to this external A2A agent."))
                    })
                    if (enabledSkills.isNotEmpty()) {
                        put("skill", buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put(
                                "description",
                                JsonPrimitive("Optional skill ID or name: ${enabledSkills.joinToString(", ") { it.id }}.")
                            )
                        })
                    } else {
                        put("skill", buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("Optional skill ID or name to target on the remote agent."))
                        })
                    }
                    put("context_id", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Optional A2A contextId to continue an existing conversation with this agent."))
                    })
                    put("task_id", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Optional A2A taskId to respond to an input-required task."))
                    })
                    put("data", buildJsonObject {
                        put("type", JsonPrimitive("object"))
                        put("description", JsonPrimitive("Optional structured JSON object payload (A2A DataPart) to send alongside the message."))
                    })
                })
                put("required", buildJsonArray { add(JsonPrimitive("message")) })
            }

            val qualified = config.qualifiedToolName
            list.add(
                A2AToolDefinition(
                    agentID = config.id,
                    agentName = config.name,
                    qualifiedName = qualified,
                    description = desc,
                    schema = OpenAIToolSchema(
                        name = qualified,
                        description = desc,
                        parameters = parameters
                    )
                )
            )
        }
        list
    }

    fun resolveAgentConfig(
        toolName: String,
        configs: List<A2AAgentConfig>,
        preferredAgentID: String? = null
    ): A2AAgentConfig? {
        if (!preferredAgentID.isNullOrBlank()) {
            configs.firstOrNull { it.id == preferredAgentID }?.let { return it }
        }
        return configs.firstOrNull { it.qualifiedToolName.equals(toolName, ignoreCase = true) }
            ?: configs.firstOrNull { it.name.equals(toolName, ignoreCase = true) }
    }

    suspend fun invokeTool(
        toolName: String,
        argumentsJSON: String,
        configs: List<A2AAgentConfig>,
        preferredAgentID: String? = null,
        onRequestApproval: (suspend (A2AApprovalRequest) -> Boolean)? = null
    ): A2AInvocationResult {
        val targetConfig = resolveAgentConfig(toolName, configs, preferredAgentID)
            ?: return A2AInvocationResult(
                output = "A2A agent tool '$toolName' is not configured.",
                isError = true
            )

        val client = mutex.withLock {
            val existing = clients[targetConfig.id]
            if (existing != null && existing.config == targetConfig) {
                existing
            } else {
                val created = A2AClient(targetConfig)
                clients[targetConfig.id] = created
                created
            }
        }

        val argsObj = try {
            json.parseToJsonElement(argumentsJSON) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: buildJsonObject { }

        val message = argsObj["message"]?.jsonPrimitive?.contentOrNull
            ?: argsObj["prompt"]?.jsonPrimitive?.contentOrNull
            ?: argsObj["input"]?.jsonPrimitive?.contentOrNull
            ?: argsObj["query"]?.jsonPrimitive?.contentOrNull
            ?: ""
        val skill = argsObj["skill"]?.jsonPrimitive?.contentOrNull
        val contextId = argsObj["context_id"]?.jsonPrimitive?.contentOrNull
            ?: argsObj["contextId"]?.jsonPrimitive?.contentOrNull
        val taskId = argsObj["task_id"]?.jsonPrimitive?.contentOrNull
            ?: argsObj["taskId"]?.jsonPrimitive?.contentOrNull
        val data = argsObj["data"] as? JsonObject

        return client.invoke(
            message = message,
            skill = skill,
            contextId = contextId,
            taskId = taskId,
            data = data,
            onRequestApproval = onRequestApproval
        )
    }

    companion object {
        fun formatA2ASystemContext(tools: List<A2AToolDefinition>): String? {
            if (tools.isEmpty()) return null
            return buildString {
                appendLine("External A2A (Agent2Agent) Agents available for delegation:")
                for (tool in tools) {
                    appendLine("- Tool `${tool.qualifiedName}` (${tool.agentName}): ${tool.description}")
                }
                append("Delegate specialized tasks to these external agents using their `a2a_*` tool when appropriate. Operator approvals requested by external agents are presented directly to the user; if an agent still responds with `input-required` for additional non-approval input, ask the user and pass its returned `task_id` and `context_id` in your follow-up call.")
            }
        }
    }
}
