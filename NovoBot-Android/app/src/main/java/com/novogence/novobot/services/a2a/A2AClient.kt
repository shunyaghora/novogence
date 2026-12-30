package com.novogence.novobot.services.a2a

import com.novogence.novobot.data.models.A2AAgentCard
import com.novogence.novobot.data.models.A2AAgentConfig
import com.novogence.novobot.data.models.A2ASkillInfo
import com.novogence.novobot.services.HttpClientFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URI
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

data class A2AApprovalRequest(
    val agentName: String,
    val taskId: String?,
    val contextId: String?,
    val approvalId: String?,
    val action: String?,
    val promptText: String,
    val riskSummary: String?,
    val detailsJson: String,
    val rawDataPart: JsonObject? = null
)

data class A2AInvocationResult(
    val output: String,
    val isError: Boolean,
    val taskId: String? = null,
    val contextId: String? = null,
    val state: String? = null
)

/**
 * HTTP + JSON-RPC 2.0 client implementing the Agent2Agent (A2A) protocol.
 * Supports Agent Card discovery (`/.well-known/agent-card.json` and `/.well-known/agent.json`),
 * Bearer token + custom HTTP headers, A2A v0.3 (`message/send`), A2A v1.0 (`SendMessage`),
 * legacy v0.2 (`tasks/send`), SSE or JSON responses, and async task polling (`tasks/get`/`GetTask`).
 */
class A2AClient(val config: A2AAgentConfig) {
    private val json = Json { ignoreUnknownKeys = true }
    private val logMutex = Mutex()
    private val logEntries = ArrayDeque<String>()
    private val nextRpcId = AtomicInteger(1)
    private val client = HttpClientFactory.create(
        timeoutSeconds = 120.0,
        allowSelfSignedTLS = config.allowSelfSignedTLS
    )

    @Volatile
    private var cachedCard: A2AAgentCard? = null

    @Volatile
    private var resolvedRpcEndpoint: String? = null

    fun card(): A2AAgentCard? = cachedCard

    suspend fun logs(): List<String> = logMutex.withLock { logEntries.toList() }

    private suspend fun appendLog(entry: String) {
        logMutex.withLock {
            logEntries.addLast(entry)
            while (logEntries.size > 100) logEntries.removeFirst()
        }
    }

    /**
     * Discovers the remote agent's Agent Card over HTTP GET.
     * Falls back cleanly if the server exposes only an RPC endpoint without a well-known card.
     */
    suspend fun discoverAgentCard(): A2AAgentCard = withContext(Dispatchers.IO) {
        val rawUrl = config.url.trim()
        require(rawUrl.isNotEmpty()) { "Agent URL is required" }

        val candidateUrls = buildCardDiscoveryUrls(rawUrl)
        val headers = config.buildRequestHeaders()
        var lastError: String? = null

        for (candidate in candidateUrls) {
            appendLog("GET $candidate")
            val reqBuilder = Request.Builder()
                .url(candidate)
                .get()
                .header("Accept", "application/json")
            for ((k, v) in headers) {
                reqBuilder.header(k, v)
            }
            try {
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    val bodyStr = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        lastError = "HTTP ${resp.code} from $candidate"
                        appendLog("<- HTTP ${resp.code}")
                        return@use
                    }
                    val parsed = parseAgentCardJson(bodyStr, candidate)
                    if (parsed != null) {
                        cachedCard = parsed
                        resolvedRpcEndpoint = resolveRpcUrl(configuredUrl = rawUrl, cardUrl = parsed.url)
                        appendLog(
                            "Discovered '${parsed.name}' (${parsed.skills.size} skills, " +
                                "protocol=${parsed.protocolVersion.ifBlank { "0.3" }}, rpc=$resolvedRpcEndpoint)"
                        )
                        return@withContext parsed
                    } else {
                        lastError = "Invalid Agent Card JSON from $candidate"
                        appendLog("<- Non-card response from $candidate")
                    }
                }
            } catch (e: Exception) {
                lastError = e.localizedMessage ?: e.message ?: "Network error"
                appendLog("<- Error: $lastError")
            }
        }

        throw IOException("Failed to fetch A2A Agent Card ($lastError)")
    }

    /**
     * Sends a message/task to the remote A2A agent and waits (or polls) for completion.
     * When [onRequestApproval] is provided and the agent pauses in `input-required` requesting
     * operator approval, NovoBot seeks user confirmation and sends the decision back to the same
     * task/context via a standard A2A `DataPart` (`approved`, `decision`, `approval_id`, `action`).
     */
    suspend fun invoke(
        message: String,
        skill: String? = null,
        contextId: String? = null,
        taskId: String? = null,
        data: JsonObject? = null,
        onRequestApproval: (suspend (A2AApprovalRequest) -> Boolean)? = null
    ): A2AInvocationResult = withContext(Dispatchers.IO) {
        val cleanMsg = message.trim()
        if (cleanMsg.isEmpty() && data == null) {
            return@withContext A2AInvocationResult(
                output = "A2A invocation requires a non-empty 'message' or 'data' payload.",
                isError = true
            )
        }

        // Ensure card / endpoint resolved if not already discovered.
        if (cachedCard == null) {
            runCatching { discoverAgentCard() }
        }

        val endpoint = resolvedRpcEndpoint
            ?: resolveRpcUrl(configuredUrl = config.url.trim(), cardUrl = cachedCard?.url.orEmpty())
        if (endpoint.isBlank()) {
            return@withContext A2AInvocationResult(
                output = "A2A agent '${config.name}' has no valid URL configured.",
                isError = true
            )
        }

        val preferV1 = cachedCard?.isProtocolV1 == true
        val initialDialect = if (preferV1) Dialect.V1 else Dialect.V03

        var response = sendMessageWithDialect(
            endpoint = endpoint,
            dialect = initialDialect,
            message = cleanMsg,
            skill = skill,
            contextId = contextId,
            taskId = taskId,
            data = data
        )

        // Automatic dialect fallback on MethodNotFound (-32601) or VersionNotSupported (-32009).
        if (response.rpcErrorCode == -32601 || response.rpcErrorCode == -32009) {
            val fallbacks = when (initialDialect) {
                Dialect.V1 -> listOf(Dialect.V03, Dialect.V02_LEGACY)
                Dialect.V03 -> listOf(Dialect.V1, Dialect.V02_LEGACY)
                Dialect.V02_LEGACY -> listOf(Dialect.V03, Dialect.V1)
            }
            for (alt in fallbacks) {
                appendLog("Retrying with A2A dialect $alt after error ${response.rpcErrorCode}")
                val retry = sendMessageWithDialect(
                    endpoint = endpoint,
                    dialect = alt,
                    message = cleanMsg,
                    skill = skill,
                    contextId = contextId,
                    taskId = taskId,
                    data = data
                )
                response = retry
                if (retry.rpcErrorCode != -32601 && retry.rpcErrorCode != -32009) {
                    break
                }
            }
        }

        if (response.errorMessage != null) {
            return@withContext A2AInvocationResult(
                output = "A2A agent '${config.name}' error: ${response.errorMessage}",
                isError = true
            )
        }

        var parsed = response.parsed ?: return@withContext A2AInvocationResult(
            output = "A2A agent '${config.name}' returned an empty response.",
            isError = true
        )

        val activeDialect = response.dialect
        parsed = pollUntilSettled(endpoint, activeDialect, parsed)

        // Operator approval loop: handle one or more sequential `input-required` approval requests.
        if (onRequestApproval != null) {
            var approvalRound = 0
            while (approvalRound < MAX_APPROVAL_ROUNDS) {
                val approvalReq = extractApprovalRequest(parsed, config.name) ?: break
                approvalRound += 1
                appendLog(
                    "Operator approval required (round=$approvalRound, task=${approvalReq.taskId ?: "none"}, " +
                        "action=${approvalReq.action ?: "external_action"})"
                )
                val approved = onRequestApproval(approvalReq)
                appendLog("Operator decision: ${if (approved) "approved" else "denied"}")

                val decisionData = buildApprovalResponseData(approved = approved, request = approvalReq)
                val followUp = sendMessageWithDialect(
                    endpoint = endpoint,
                    dialect = activeDialect,
                    message = if (approved) "approved" else "denied",
                    skill = null,
                    contextId = approvalReq.contextId ?: contextId,
                    taskId = approvalReq.taskId ?: taskId,
                    data = decisionData
                )
                if (followUp.errorMessage != null) {
                    val decisionWord = if (approved) "approval" else "denial"
                    return@withContext A2AInvocationResult(
                        output = "A2A agent '${config.name}' failed to process operator $decisionWord: ${followUp.errorMessage}",
                        isError = true,
                        taskId = approvalReq.taskId,
                        contextId = approvalReq.contextId,
                        state = "failed"
                    )
                }
                val nextParsed = followUp.parsed ?: return@withContext A2AInvocationResult(
                    output = if (approved) {
                        "Operator approved the action on '${config.name}', and the agent returned an empty response."
                    } else {
                        "Operator denied the action on '${config.name}'."
                    },
                    isError = false,
                    taskId = approvalReq.taskId,
                    contextId = approvalReq.contextId,
                    state = if (approved) "completed" else "rejected"
                )
                parsed = pollUntilSettled(endpoint, activeDialect, nextParsed)
            }
        }

        formatInvocationResult(parsed, config.name)
    }

    private suspend fun pollUntilSettled(
        endpoint: String,
        dialect: Dialect,
        initial: ParsedA2AResponse
    ): ParsedA2AResponse {
        var current = initial
        if (current.taskId != null && isNonTerminalState(current.state)) {
            val pollDeadline = System.currentTimeMillis() + POLL_TIMEOUT_MS
            var pollDelayMs = 800L
            while (System.currentTimeMillis() < pollDeadline && isNonTerminalState(current.state)) {
                delay(pollDelayMs)
                pollDelayMs = (pollDelayMs * 1.4).toLong().coerceAtMost(4_000L)
                val polled = pollTask(endpoint, dialect, current.taskId!!)
                if (polled != null) {
                    current = polled
                } else {
                    break
                }
            }
        }
        return current
    }

    private enum class Dialect { V03, V1, V02_LEGACY }

    private data class RpcOutcome(
        val dialect: Dialect,
        val parsed: ParsedA2AResponse? = null,
        val errorMessage: String? = null,
        val rpcErrorCode: Int? = null
    )

    private suspend fun sendMessageWithDialect(
        endpoint: String,
        dialect: Dialect,
        message: String,
        skill: String?,
        contextId: String?,
        taskId: String?,
        data: JsonObject?
    ): RpcOutcome {
        val method = when (dialect) {
            Dialect.V1 -> "SendMessage"
            Dialect.V03 -> "message/send"
            Dialect.V02_LEGACY -> "tasks/send"
        }
        val params = buildSendParams(
            dialect = dialect,
            message = message,
            skill = skill,
            contextId = contextId,
            taskId = taskId,
            data = data
        )
        return executeJsonRpc(endpoint, dialect, method, params)
    }

    private suspend fun pollTask(endpoint: String, dialect: Dialect, taskId: String): ParsedA2AResponse? {
        val method = if (dialect == Dialect.V1) "GetTask" else "tasks/get"
        val params = buildJsonObject {
            put("id", JsonPrimitive(taskId))
        }
        val outcome = executeJsonRpc(endpoint, dialect, method, params)
        return outcome.parsed
    }

    private suspend fun executeJsonRpc(
        endpoint: String,
        dialect: Dialect,
        method: String,
        params: JsonObject
    ): RpcOutcome {
        val rpcId = nextRpcId.getAndIncrement()
        val payload = buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("id", JsonPrimitive(rpcId))
            put("method", JsonPrimitive(method))
            put("params", params)
        }.toString()

        appendLog("POST $endpoint ($method)")
        val reqBuilder = Request.Builder()
            .url(endpoint)
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
        if (dialect == Dialect.V1) {
            reqBuilder.header("A2A-Version", "1.0")
        }
        for ((k, v) in config.buildRequestHeaders()) {
            reqBuilder.header(k, v)
        }

        return try {
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                val contentType = resp.header("Content-Type").orEmpty()
                if (!resp.isSuccessful) {
                    val snippet = bodyStr.trim().take(300)
                    appendLog("<- HTTP ${resp.code}: $snippet")
                    return RpcOutcome(
                        dialect = dialect,
                        errorMessage = "HTTP ${resp.code}${if (snippet.isNotBlank()) ": $snippet" else ""}"
                    )
                }

                val rpcObj = if (contentType.contains("text/event-stream", ignoreCase = true) ||
                    bodyStr.trimStart().startsWith("data:")
                ) {
                    parseLastSseJsonRpc(bodyStr)
                } else {
                    runCatching { json.parseToJsonElement(bodyStr) as? JsonObject }.getOrNull()
                }

                if (rpcObj == null) {
                    // Graceful fallback: if a custom endpoint returned plain text directly.
                    val plain = bodyStr.trim()
                    if (plain.isNotEmpty()) {
                        return RpcOutcome(
                            dialect = dialect,
                            parsed = ParsedA2AResponse(texts = listOf(plain), state = "completed")
                        )
                    }
                    return RpcOutcome(dialect = dialect, errorMessage = "Unparseable response from A2A endpoint")
                }

                val errObj = rpcObj["error"] as? JsonObject
                if (errObj != null) {
                    val code = errObj["code"]?.jsonPrimitive?.intOrNull
                    val errMsg = errObj["message"]?.jsonPrimitive?.contentOrNull ?: errObj.toString()
                    appendLog("<- RPC error ($code): $errMsg")
                    return RpcOutcome(dialect = dialect, errorMessage = errMsg, rpcErrorCode = code)
                }

                val resultEl = rpcObj["result"] ?: rpcObj
                val parsed = parseA2AResultElement(resultEl)
                appendLog("<- OK (state=${parsed.state ?: "completed"}, texts=${parsed.texts.size})")
                RpcOutcome(dialect = dialect, parsed = parsed)
            }
        } catch (e: Exception) {
            val msg = e.localizedMessage ?: e.message ?: "Request failed"
            appendLog("<- Exception: $msg")
            RpcOutcome(dialect = dialect, errorMessage = msg)
        }
    }

    private fun parseLastSseJsonRpc(rawSse: String): JsonObject? {
        val events = mutableListOf<JsonObject>()
        val dataBuffer = StringBuilder()
        for (line in rawSse.lineSequence()) {
            val trimmed = line.trimEnd('\r')
            if (trimmed.isEmpty()) {
                if (dataBuffer.isNotEmpty()) {
                    val payload = dataBuffer.toString().trim()
                    dataBuffer.clear()
                    if (payload.isNotEmpty() && payload != "[DONE]") {
                        runCatching { json.parseToJsonElement(payload) as? JsonObject }
                            .getOrNull()
                            ?.let { events.add(it) }
                    }
                }
            } else if (trimmed.startsWith("data:")) {
                if (dataBuffer.isNotEmpty()) dataBuffer.append('\n')
                dataBuffer.append(trimmed.removePrefix("data:").trimStart())
            }
        }
        if (dataBuffer.isNotEmpty()) {
            val payload = dataBuffer.toString().trim()
            if (payload.isNotEmpty() && payload != "[DONE]") {
                runCatching { json.parseToJsonElement(payload) as? JsonObject }
                    .getOrNull()
                    ?.let { events.add(it) }
            }
        }
        if (events.isEmpty()) return null

        // Merge streamed artifacts/messages into a synthetic final envelope if multiple SSE frames arrived.
        if (events.size == 1) return events.first()
        val combinedTexts = linkedSetOf<String>()
        val combinedDataParts = mutableListOf<JsonObject>()
        var lastTaskId: String? = null
        var lastContextId: String? = null
        var lastState: String? = null
        for (ev in events) {
            if (ev["error"] != null) return ev
            val res = ev["result"] ?: continue
            val p = parseA2AResultElement(res)
            if (p.taskId != null) lastTaskId = p.taskId
            if (p.contextId != null) lastContextId = p.contextId
            if (p.state != null) lastState = p.state
            val dataStrings = p.dataParts.map { it.toString() }.toSet()
            combinedTexts.addAll(p.texts.filterNot { it in dataStrings })
            for (dp in p.dataParts) {
                if (dp !in combinedDataParts) combinedDataParts.add(dp)
            }
        }
        return buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("result", buildJsonObject {
                if (lastTaskId != null) put("id", JsonPrimitive(lastTaskId))
                if (lastContextId != null) put("contextId", JsonPrimitive(lastContextId))
                put("status", buildJsonObject {
                    put("state", JsonPrimitive(lastState ?: "completed"))
                    put("message", buildJsonObject {
                        put("role", JsonPrimitive("agent"))
                        put("parts", buildJsonArray {
                            combinedTexts.forEach { t ->
                                add(buildJsonObject {
                                    put("kind", JsonPrimitive("text"))
                                    put("text", JsonPrimitive(t))
                                })
                            }
                            combinedDataParts.forEach { dp ->
                                add(buildJsonObject {
                                    put("kind", JsonPrimitive("data"))
                                    put("data", dp)
                                })
                            }
                        })
                    })
                })
            })
        }
    }

    companion object {
        private const val POLL_TIMEOUT_MS = 90_000L
        private const val MAX_APPROVAL_ROUNDS = 10
        private val prettyPrintJson = Json { prettyPrint = true }

        internal data class ParsedA2AResponse(
            val texts: List<String> = emptyList(),
            val dataParts: List<JsonObject> = emptyList(),
            val taskId: String? = null,
            val contextId: String? = null,
            val state: String? = null
        )

        fun buildCardDiscoveryUrls(rawUrl: String): List<String> {
            val trimmed = rawUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) return emptyList()
            val urls = linkedSetOf<String>()
            if (trimmed.endsWith(".json", ignoreCase = true)) {
                urls.add(trimmed)
                return urls.toList()
            }
            urls.add("$trimmed/.well-known/agent-card.json")
            urls.add("$trimmed/.well-known/agent.json")
            val origin = extractOrigin(trimmed)
            if (origin != null && !origin.equals(trimmed, ignoreCase = true)) {
                urls.add("$origin/.well-known/agent-card.json")
                urls.add("$origin/.well-known/agent.json")
            }
            urls.add("$trimmed/agent.json")
            return urls.toList()
        }

        fun resolveRpcUrl(configuredUrl: String, cardUrl: String): String {
            val cleanConfig = configuredUrl.trim()
            val cleanCard = cardUrl.trim()
            val baseFromConfig = if (cleanConfig.endsWith(".json", ignoreCase = true)) {
                cleanConfig
                    .replace(Regex("/\\.well-known/agent(?:-card)?\\.json$", RegexOption.IGNORE_CASE), "")
                    .replace(Regex("/agent(?:-card)?\\.json$", RegexOption.IGNORE_CASE), "")
                    .ifBlank { extractOrigin(cleanConfig).orEmpty() }
            } else {
                cleanConfig
            }
            if (cleanCard.isEmpty()) return baseFromConfig

            return try {
                val cardUri = URI(cleanCard)
                val cfgUri = runCatching { URI(baseFromConfig) }.getOrNull()
                if (!cardUri.isAbsolute) {
                    if (cfgUri != null && cfgUri.isAbsolute) {
                        cfgUri.resolve(cardUri).toString()
                    } else {
                        baseFromConfig
                    }
                } else {
                    // Avoid redirecting remote LAN/cloud calls to a container's internal localhost URL.
                    val cardIsLoopback = isLoopbackHost(cardUri.host)
                    val cfgIsLoopback = isLoopbackHost(cfgUri?.host)
                    if (cardIsLoopback && !cfgIsLoopback && cfgUri != null && !cfgUri.host.isNullOrBlank()) {
                        val rewrittenPath = cardUri.rawPath.orEmpty()
                        val rewrittenQuery = cardUri.rawQuery?.let { "?$it" }.orEmpty()
                        val portPart = if (cfgUri.port > 0) ":${cfgUri.port}" else ""
                        "${cfgUri.scheme}://${cfgUri.host}$portPart$rewrittenPath$rewrittenQuery"
                    } else {
                        cleanCard
                    }
                }
            } catch (_: Exception) {
                baseFromConfig.ifBlank { cleanCard }
            }
        }

        private fun isLoopbackHost(host: String?): Boolean {
            if (host.isNullOrBlank()) return false
            val h = host.lowercase()
            return h == "localhost" || h == "127.0.0.1" || h == "0.0.0.0" || h == "::1"
        }

        private fun extractOrigin(url: String): String? {
            return try {
                val uri = URI(url)
                if (uri.scheme.isNullOrBlank() || uri.host.isNullOrBlank()) return null
                val portPart = if (uri.port > 0) ":${uri.port}" else ""
                "${uri.scheme}://${uri.host}$portPart"
            } catch (_: Exception) {
                null
            }
        }

        fun parseAgentCardJson(rawJson: String, sourceUrl: String = ""): A2AAgentCard? {
            val codec = Json { ignoreUnknownKeys = true }
            val obj = runCatching { codec.parseToJsonElement(rawJson) as? JsonObject }.getOrNull() ?: return null
            val name = obj["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val description = obj["description"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val directUrl = obj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val version = obj["version"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            var protocolVersion = obj["protocolVersion"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()

            // A2A 1.0 cards may list endpoints under `supportedInterfaces`
            var resolvedUrl = directUrl
            val interfaces = obj["supportedInterfaces"] as? JsonArray
            if (interfaces != null) {
                for (entry in interfaces) {
                    val iObj = entry as? JsonObject ?: continue
                    val binding = iObj["protocolBinding"]?.jsonPrimitive?.contentOrNull
                        ?: iObj["transport"]?.jsonPrimitive?.contentOrNull
                        ?: ""
                    val iUrl = iObj["url"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val iVer = iObj["protocolVersion"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (binding.contains("JSONRPC", ignoreCase = true) || binding.isBlank()) {
                        if (resolvedUrl.isBlank() && iUrl.isNotBlank()) resolvedUrl = iUrl
                        if (protocolVersion.isBlank() && iVer.isNotBlank()) protocolVersion = iVer
                    }
                }
            }

            // Must look like an Agent Card (have at least a name, skills array, or url/capabilities)
            val skillsArray = obj["skills"] as? JsonArray
            if (name.isEmpty() && skillsArray == null && resolvedUrl.isEmpty()) {
                return null
            }

            val caps = obj["capabilities"] as? JsonObject
            val streaming = caps?.get("streaming")?.jsonPrimitive?.booleanOrNull ?: false
            val push = caps?.get("pushNotifications")?.jsonPrimitive?.booleanOrNull ?: false

            val inputModes = (obj["defaultInputModes"] as? JsonArray)?.mapNotNull {
                it.jsonPrimitive.contentOrNull
            }.orEmpty()
            val outputModes = (obj["defaultOutputModes"] as? JsonArray)?.mapNotNull {
                it.jsonPrimitive.contentOrNull
            }.orEmpty()

            val skills = skillsArray?.mapNotNull { el ->
                val sObj = el as? JsonObject ?: return@mapNotNull null
                val sName = sObj["name"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?: sObj["id"]?.jsonPrimitive?.contentOrNull?.trim()
                    ?: return@mapNotNull null
                val sId = sObj["id"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { sName }
                val sDesc = sObj["description"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val tags = (sObj["tags"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
                val examples = (sObj["examples"] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
                A2ASkillInfo(
                    id = sId,
                    name = sName,
                    description = sDesc,
                    tags = tags,
                    examples = examples
                )
            }.orEmpty()

            return A2AAgentCard(
                name = name.ifBlank { "A2A Agent" },
                description = description,
                url = resolvedUrl,
                version = version,
                protocolVersion = protocolVersion,
                supportsStreaming = streaming,
                supportsPushNotifications = push,
                defaultInputModes = inputModes,
                defaultOutputModes = outputModes,
                skills = skills,
                cardSourceUrl = sourceUrl
            )
        }

        private fun buildSendParams(
            dialect: Dialect,
            message: String,
            skill: String?,
            contextId: String?,
            taskId: String?,
            data: JsonObject?
        ): JsonObject {
            val msgId = UUID.randomUUID().toString()
            val parts = buildJsonArray {
                if (message.isNotEmpty()) {
                    add(buildJsonObject {
                        if (dialect == Dialect.V03) {
                            put("kind", JsonPrimitive("text"))
                        } else if (dialect == Dialect.V02_LEGACY) {
                            put("type", JsonPrimitive("text"))
                        }
                        put("text", JsonPrimitive(message))
                    })
                }
                if (data != null) {
                    add(buildJsonObject {
                        if (dialect == Dialect.V03) {
                            put("kind", JsonPrimitive("data"))
                        } else if (dialect == Dialect.V02_LEGACY) {
                            put("type", JsonPrimitive("data"))
                        }
                        put("data", data)
                    })
                }
            }

            val messageObj = buildJsonObject {
                if (dialect == Dialect.V03) {
                    put("kind", JsonPrimitive("message"))
                }
                put("messageId", JsonPrimitive(msgId))
                put("role", JsonPrimitive(if (dialect == Dialect.V1) "ROLE_USER" else "user"))
                if (!contextId.isNullOrBlank()) {
                    put("contextId", JsonPrimitive(contextId))
                }
                if (!taskId.isNullOrBlank() && dialect != Dialect.V02_LEGACY) {
                    put("taskId", JsonPrimitive(taskId))
                }
                put("parts", parts)
                if (!skill.isNullOrBlank()) {
                    put("metadata", buildJsonObject {
                        put("skill", JsonPrimitive(skill))
                    })
                }
            }

            return buildJsonObject {
                if (dialect == Dialect.V02_LEGACY) {
                    put("id", JsonPrimitive(taskId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()))
                    if (!contextId.isNullOrBlank()) {
                        put("sessionId", JsonPrimitive(contextId))
                    }
                }
                put("message", messageObj)
                if (dialect != Dialect.V02_LEGACY) {
                    put("configuration", buildJsonObject {
                        if (dialect == Dialect.V1) {
                            put("returnImmediately", JsonPrimitive(false))
                        } else {
                            put("blocking", JsonPrimitive(true))
                        }
                    })
                }
                if (!skill.isNullOrBlank()) {
                    put("metadata", buildJsonObject {
                        put("skill", JsonPrimitive(skill))
                    })
                }
            }
        }

        internal fun parseA2AResultElement(element: JsonElement): ParsedA2AResponse {
            val root = element as? JsonObject ?: return ParsedA2AResponse(
                texts = listOf(element.toString())
            )
            // A2A 1.0 wraps response in {"task": {...}} or {"message": {...}}
            val target = (root["task"] as? JsonObject)
                ?: (root["message"] as? JsonObject)
                ?: root

            val taskId = target["id"]?.jsonPrimitive?.contentOrNull
                ?: target["taskId"]?.jsonPrimitive?.contentOrNull
            val contextId = target["contextId"]?.jsonPrimitive?.contentOrNull
                ?: target["sessionId"]?.jsonPrimitive?.contentOrNull

            val statusObj = target["status"] as? JsonObject
            val rawState = statusObj?.get("state")?.jsonPrimitive?.contentOrNull
            val normalizedState = normalizeState(rawState)

            val collected = linkedSetOf<String>()
            val collectedData = mutableListOf<JsonObject>()

            // 1. Artifacts (highest-signal task outputs)
            val artifacts = target["artifacts"] as? JsonArray
            artifacts?.forEach { artEl ->
                val artObj = artEl as? JsonObject ?: return@forEach
                extractParts(artObj["parts"] as? JsonArray, collected, collectedData)
            }
            // Single artifact update event
            (target["artifact"] as? JsonObject)?.let { artObj ->
                extractParts(artObj["parts"] as? JsonArray, collected, collectedData)
            }

            // 2. Status message (often carries the agent reply or input-required prompt)
            (statusObj?.get("message") as? JsonObject)?.let { msgObj ->
                extractParts(msgObj["parts"] as? JsonArray, collected, collectedData)
            }

            // 3. Direct Message response (parts at top-level of target)
            extractParts(target["parts"] as? JsonArray, collected, collectedData)

            // 4. Fallback: agent-authored messages in task history
            if (collected.isEmpty() && collectedData.isEmpty()) {
                val history = target["history"] as? JsonArray
                history?.forEach { hEl ->
                    val hObj = hEl as? JsonObject ?: return@forEach
                    val role = hObj["role"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (role.contains("agent", ignoreCase = true) || role.contains("assistant", ignoreCase = true)) {
                        extractParts(hObj["parts"] as? JsonArray, collected, collectedData)
                    }
                }
            }

            return ParsedA2AResponse(
                texts = collected.toList(),
                dataParts = collectedData,
                taskId = taskId,
                contextId = contextId,
                state = normalizedState
            )
        }

        private fun extractParts(
            parts: JsonArray?,
            outTexts: MutableSet<String>,
            outData: MutableList<JsonObject>
        ) {
            if (parts == null) return
            for (partEl in parts) {
                val pObj = partEl as? JsonObject ?: continue
                val text = pObj["text"]?.jsonPrimitive?.contentOrNull?.trim()
                if (!text.isNullOrEmpty()) {
                    outTexts.add(text)
                    continue
                }
                val dataEl = pObj["data"]
                if (dataEl != null) {
                    if (dataEl is JsonObject) {
                        outData.add(dataEl)
                    }
                    outTexts.add(dataEl.toString())
                    continue
                }
                val fileObj = pObj["file"] as? JsonObject
                if (fileObj != null) {
                    val fileName = fileObj["name"]?.jsonPrimitive?.contentOrNull ?: "attachment"
                    val uri = fileObj["uri"]?.jsonPrimitive?.contentOrNull
                    val mime = fileObj["mimeType"]?.jsonPrimitive?.contentOrNull
                    val summary = buildString {
                        append("[File: $fileName")
                        if (!mime.isNullOrBlank()) append(" ($mime)")
                        if (!uri.isNullOrBlank()) append(" -> $uri")
                        append("]")
                    }
                    outTexts.add(summary)
                }
            }
        }

        /**
         * Inspects a parsed A2A response in `input-required` state and extracts an operator
         * approval request if the agent returned a standard A2A `DataPart` approval payload
         * (or an explicit approval/confirmation text prompt).
         * Returns null for non-approval open-ended `input-required` questions so normal Q&A
         * continues in chat.
         */
        internal fun extractApprovalRequest(
            parsed: ParsedA2AResponse,
            agentName: String
        ): A2AApprovalRequest? {
            if (parsed.state != "input-required") return null

            val dataStrings = parsed.dataParts.map { it.toString() }.toSet()
            val humanTexts = parsed.texts.filterNot { it in dataStrings }
            val combinedHumanText = humanTexts.joinToString("\n").trim()

            // Look for a standard A2A DataPart describing an approval request.
            val approvalData = parsed.dataParts.firstOrNull { isApprovalDataPart(it) }
            val textLooksLikeApproval = looksLikeApprovalPrompt(combinedHumanText)

            if (approvalData == null && !textLooksLikeApproval) {
                return null
            }

            val approvalId = approvalData?.firstString(
                "approval_id", "approvalId", "confirmation_id", "confirmationId",
                "request_id", "requestId", "call_id", "callId", "id"
            )
            val action = approvalData?.firstString(
                "action", "tool", "tool_name", "toolName", "operation", "command", "title", "name"
            )
            val dataPrompt = approvalData?.firstString(
                "prompt", "message", "description", "summary"
            )
            val riskOrReason = approvalData?.firstString(
                "risk_summary", "riskSummary", "risk", "reason"
            )

            val promptText = combinedHumanText.ifBlank {
                dataPrompt ?: action?.let { "Approve action '$it' on external agent '$agentName'?" }
                ?: "External agent '$agentName' requires operator approval to proceed."
            }

            val riskSummary = buildString {
                append(promptText)
                if (!riskOrReason.isNullOrBlank() && !promptText.contains(riskOrReason, ignoreCase = true)) {
                    append("\n")
                    append(riskOrReason)
                }
            }.trim()

            val detailsElement: JsonElement = approvalData?.let { obj ->
                obj["details"]
                    ?: obj["arguments"]
                    ?: obj["params"]
                    ?: obj["parameters"]
                    ?: obj["payload"]
                    ?: obj
            } ?: buildJsonObject {
                if (!parsed.taskId.isNullOrBlank()) put("task_id", JsonPrimitive(parsed.taskId))
                if (!parsed.contextId.isNullOrBlank()) put("context_id", JsonPrimitive(parsed.contextId))
                put("prompt", JsonPrimitive(promptText))
            }

            val detailsJson = runCatching {
                prettyPrintJson.encodeToString(JsonElement.serializer(), detailsElement)
            }.getOrElse { detailsElement.toString() }

            return A2AApprovalRequest(
                agentName = agentName,
                taskId = parsed.taskId,
                contextId = parsed.contextId,
                approvalId = approvalId,
                action = action,
                promptText = promptText,
                riskSummary = riskSummary,
                detailsJson = detailsJson,
                rawDataPart = approvalData
            )
        }

        /**
         * Builds the standard A2A `DataPart` JSON payload sent back to the external agent
         * with the operator's Approve / Deny decision.
         */
        fun buildApprovalResponseData(
            approved: Boolean,
            request: A2AApprovalRequest
        ): JsonObject = buildJsonObject {
            put("type", JsonPrimitive("approval_response"))
            put("approved", JsonPrimitive(approved))
            put("decision", JsonPrimitive(if (approved) "approve" else "deny"))
            request.approvalId?.takeIf { it.isNotBlank() }?.let {
                put("approval_id", JsonPrimitive(it))
            }
            request.action?.takeIf { it.isNotBlank() }?.let {
                put("action", JsonPrimitive(it))
            }
        }

        private fun isApprovalDataPart(obj: JsonObject): Boolean {
            val typeStr = obj.firstString("type", "kind", "event", "request_type", "requestType")
                ?.lowercase()
                .orEmpty()
            if (typeStr.contains("approv") || typeStr.contains("confirm")) return true

            val requiresFlag = obj["requires_approval"]?.jsonPrimitive?.booleanOrNull
                ?: obj["requiresApproval"]?.jsonPrimitive?.booleanOrNull
                ?: obj["approval_required"]?.jsonPrimitive?.booleanOrNull
                ?: obj["approvalRequired"]?.jsonPrimitive?.booleanOrNull
            if (requiresFlag == true) return true

            if (obj.firstString("approval_id", "approvalId", "confirmation_id", "confirmationId") != null) {
                return true
            }

            val hasAction = obj.firstString("action", "tool", "tool_name", "toolName", "operation", "command") != null
            val hasDetails = obj["details"] != null || obj["arguments"] != null ||
                obj["params"] != null || obj["parameters"] != null ||
                obj.firstString("risk", "risk_summary", "reason", "prompt", "message") != null
            return hasAction && hasDetails
        }

        private fun looksLikeApprovalPrompt(text: String): Boolean {
            if (text.isBlank()) return false
            val lower = text.lowercase()
            return lower.contains("approval") ||
                lower.contains("approve") ||
                lower.contains("operator") ||
                lower.contains("authorize") ||
                lower.contains("permission to") ||
                (lower.contains("confirm") && (
                    lower.contains("proceed") || lower.contains("execute") ||
                        lower.contains("action") || lower.contains("allow") || lower.contains("deny")
                    ))
        }

        private fun JsonObject.firstString(vararg keys: String): String? {
            for (k in keys) {
                val value = this[k]?.jsonPrimitive?.contentOrNull?.trim()
                if (!value.isNullOrEmpty()) return value
            }
            return null
        }

        private fun normalizeState(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val lower = raw.trim().lowercase().removePrefix("task_state_").replace('_', '-')
            return lower
        }

        private fun isNonTerminalState(state: String?): Boolean {
            return state == "submitted" || state == "working" || state == "pending"
        }

        internal fun formatInvocationResult(parsed: ParsedA2AResponse, agentName: String): A2AInvocationResult {
            val state = parsed.state
            val isFailure = state == "failed" || state == "rejected" || state == "canceled" || state == "cancelled"
            val body = parsed.texts.joinToString("\n\n").trim()
            val formatted = buildString {
                if (body.isNotEmpty()) {
                    append(body)
                } else {
                    append("A2A agent '$agentName' finished with state: ${state ?: "completed"}.")
                }
                if (state == "input-required" || state == "auth-required") {
                    append("\n\n[A2A status: $state")
                    if (!parsed.taskId.isNullOrBlank()) append(", task_id=${parsed.taskId}")
                    if (!parsed.contextId.isNullOrBlank()) append(", context_id=${parsed.contextId}")
                    append("]")
                }
            }
            return A2AInvocationResult(
                output = formatted,
                isError = isFailure,
                taskId = parsed.taskId,
                contextId = parsed.contextId,
                state = state
            )
        }
    }
}
