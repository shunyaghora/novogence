package com.novogence.novobot.services

import com.novogence.novobot.data.models.APIProviderConfig
import com.novogence.novobot.data.models.AttachmentKind
import com.novogence.novobot.data.models.ChatMessage
import com.novogence.novobot.data.models.GenerationSettings
import com.novogence.novobot.data.models.MessageRole
import com.novogence.novobot.data.models.ModelInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

sealed class OpenAIClientException(message: String) : Exception(message) {
    class InvalidURL(url: String) : OpenAIClientException("Invalid API URL: $url")
    class HttpError(
        val statusCode: Int,
        val rawBody: String,
        val displayMessage: String = ApiErrorFormatter.formatHttpError(statusCode, rawBody)
    ) : OpenAIClientException(displayMessage) {
        val looksLikeUnsupportedToolsError: Boolean
            get() {
                if (statusCode !in 400..422) return false
                val lower = rawBody.lowercase()
                return lower.contains("tool") || lower.contains("function")
            }

        val looksLikeUnsupportedReasoningError: Boolean
            get() {
                if (statusCode !in 400..422) return false
                val lower = rawBody.lowercase()
                return lower.contains("reasoning_effort") || lower.contains("reasoning") || lower.contains("thinking")
            }

        val looksLikeUnsupportedImageError: Boolean
            get() {
                if (statusCode !in 400..422) return false
                val lower = rawBody.lowercase()
                return lower.contains("image") || lower.contains("vision") || lower.contains("multimodal") ||
                    lower.contains("image_url") || lower.contains("content must be a string")
            }

        val looksLikeUnsupportedStreamOptionsError: Boolean
            get() {
                if (statusCode !in 400..422) return false
                val lower = rawBody.lowercase()
                return lower.contains("stream_options") || lower.contains("include_usage")
            }
    }

    class InvalidResponse(message: String) : OpenAIClientException(message)

    class EmptyModelSelection :
        OpenAIClientException("Please select a model before sending a message.")
}

data class OpenAIToolSchema(
    val name: String,
    val description: String,
    val parameters: JsonElement
) {
    fun toJsonElement(): JsonObject = buildJsonObject {
        put("type", JsonPrimitive("function"))
        put("function", buildJsonObject {
            put("name", JsonPrimitive(name))
            put("description", JsonPrimitive(description))
            put("parameters", parameters)
        })
    }
}

data class StreamToolCallDelta(
    val index: Int,
    val id: String? = null,
    val name: String? = null,
    val argumentsChunk: String? = null
)

data class StreamUsageStats(
    val promptTokens: Int? = null,
    val completionTokens: Int? = null,
    val reasoningTokens: Int? = null,
    val prefillTokensPerSec: Double? = null,
    val decodeTokensPerSec: Double? = null,
    val timeToFirstTokenMs: Long? = null
)

data class StreamDelta(
    val content: String? = null,
    val reasoning: String? = null,
    val toolCalls: List<StreamToolCallDelta> = emptyList(),
    val finishReason: String? = null,
    val usageStats: StreamUsageStats? = null,
    val isDone: Boolean = false
)

object OpenAISSEParser {
    private val json = Json { ignoreUnknownKeys = true }

    private fun JsonObject.optInt(key: String): Int? =
        this[key]?.let { if (it is JsonNull) null else it.jsonPrimitive.intOrNull }

    private fun JsonObject.optDouble(key: String): Double? =
        this[key]?.let { if (it is JsonNull) null else it.jsonPrimitive.doubleOrNull }

    private fun parseUsageStats(root: JsonObject): StreamUsageStats? {
        val usage = root["usage"] as? JsonObject
        val timings = root["timings"] as? JsonObject
        val stats = root["stats"] as? JsonObject
        if (usage == null && timings == null && stats == null) return null

        val details = usage?.get("completion_tokens_details") as? JsonObject
        val promptTokens = usage?.optInt("prompt_tokens")
            ?: timings?.optInt("prompt_n")
            ?: stats?.optInt("input_tokens")
        val completionTokens = usage?.optInt("completion_tokens")
            ?: timings?.optInt("predicted_n")
            ?: stats?.optInt("output_tokens")
        val reasoningTokens = details?.optInt("reasoning_tokens")
            ?: usage?.optInt("reasoning_tokens")
            ?: stats?.optInt("reasoning_tokens")

        val prefillTps = timings?.optDouble("prompt_per_second")
            ?: stats?.optDouble("prefill_tokens_per_second")
            ?: stats?.optDouble("prompt_tokens_per_second")
            ?: run {
                val ms = timings?.optDouble("prompt_ms")
                if (promptTokens != null && ms != null && ms > 0.0) promptTokens / (ms / 1000.0) else null
            }

        val decodeTps = timings?.optDouble("predicted_per_second")
            ?: stats?.optDouble("tokens_per_second")
            ?: run {
                val ms = timings?.optDouble("predicted_ms")
                if (completionTokens != null && ms != null && ms > 0.0) completionTokens / (ms / 1000.0) else null
            }

        val ttftMs = stats?.optDouble("time_to_first_token")?.let { (it * 1000.0).toLong() }
            ?: timings?.optDouble("prompt_ms")?.toLong()

        if (promptTokens == null && completionTokens == null && reasoningTokens == null &&
            prefillTps == null && decodeTps == null && ttftMs == null
        ) {
            return null
        }
        return StreamUsageStats(
            promptTokens = promptTokens,
            completionTokens = completionTokens,
            reasoningTokens = reasoningTokens,
            prefillTokensPerSec = prefillTps?.takeIf { it.isFinite() && it > 0.0 },
            decodeTokensPerSec = decodeTps?.takeIf { it.isFinite() && it > 0.0 },
            timeToFirstTokenMs = ttftMs?.takeIf { it >= 0L }
        )
    }

    fun parseLine(rawLine: String): StreamDelta? {
        val line = rawLine.trim()
        if (!line.startsWith("data:")) return null
        val payload = line.removePrefix("data:").trim()
        if (payload.isEmpty()) return null
        if (payload == "[DONE]") return StreamDelta(isDone = true)

        val root = try {
            json.parseToJsonElement(payload).jsonObject
        } catch (_: Exception) {
            return null
        }

        val usageStats = parseUsageStats(root)
        val firstChoice = (root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
        if (firstChoice == null) {
            return if (usageStats != null) StreamDelta(usageStats = usageStats) else null
        }

        val delta = firstChoice["delta"] as? JsonObject
        val content = delta?.get("content")?.let { if (it is JsonNull) null else it.jsonPrimitive.contentOrNull }
        val reasoning = delta?.get("reasoning_content")?.let { if (it is JsonNull) null else it.jsonPrimitive.contentOrNull }
            ?: delta?.get("reasoning")?.let { if (it is JsonNull) null else it.jsonPrimitive.contentOrNull }
        val finishReason = firstChoice["finish_reason"]?.let { if (it is JsonNull) null else it.jsonPrimitive.contentOrNull }

        val toolCallDeltas = mutableListOf<StreamToolCallDelta>()
        val tcArray = delta?.get("tool_calls") as? JsonArray
        tcArray?.forEachIndexed { fallbackIdx, element ->
            val item = element as? JsonObject ?: return@forEachIndexed
            val idx = item["index"]?.jsonPrimitive?.intOrNull ?: fallbackIdx
            val id = item["id"]?.let { if (it is JsonNull) null else it.jsonPrimitive.contentOrNull }
            val fn = item["function"] as? JsonObject
            val name = fn?.get("name")?.let { if (it is JsonNull) null else it.jsonPrimitive.contentOrNull }
            val args = fn?.get("arguments")?.let { if (it is JsonNull) null else it.jsonPrimitive.contentOrNull }
            toolCallDeltas.add(StreamToolCallDelta(index = idx, id = id, name = name, argumentsChunk = args))
        }

        if (content == null && reasoning == null && toolCallDeltas.isEmpty() && finishReason == null && usageStats == null) {
            return null
        }

        return StreamDelta(
            content = content,
            reasoning = reasoning,
            toolCalls = toolCallDeltas,
            finishReason = finishReason,
            usageStats = usageStats,
            isDone = false
        )
    }
}

/**
 * Splits inline `<think>...</think>` blocks emitted inside `delta.content` by reasoning models.
 */
class ThinkTagStreamSplitter {
    private var insideThink = false
    private var buffer = ""

    fun append(chunk: String): Pair<String, String> {
        buffer += chunk
        val outContent = StringBuilder()
        val outReasoning = StringBuilder()

        while (buffer.isNotEmpty()) {
            if (!insideThink) {
                val idx = buffer.indexOf("<think>")
                if (idx >= 0) {
                    outContent.append(buffer.substring(0, idx))
                    buffer = buffer.substring(idx + "<think>".length)
                    insideThink = true
                } else {
                    val keepTail = longestTagPrefixSuffix(buffer, "<think>")
                    val splitIdx = buffer.length - keepTail
                    outContent.append(buffer.substring(0, splitIdx))
                    buffer = buffer.substring(splitIdx)
                    break
                }
            } else {
                val idx = buffer.indexOf("</think>")
                if (idx >= 0) {
                    outReasoning.append(buffer.substring(0, idx))
                    buffer = buffer.substring(idx + "</think>".length)
                    insideThink = false
                } else {
                    val keepTail = longestTagPrefixSuffix(buffer, "</think>")
                    val splitIdx = buffer.length - keepTail
                    outReasoning.append(buffer.substring(0, splitIdx))
                    buffer = buffer.substring(splitIdx)
                    break
                }
            }
        }
        return outContent.toString() to outReasoning.toString()
    }

    fun flush(): Pair<String, String> {
        val rem = buffer
        buffer = ""
        return if (insideThink) ("" to rem) else (rem to "")
    }

    private fun longestTagPrefixSuffix(text: String, tag: String): Int {
        val maxLen = minOf(text.length, tag.length - 1)
        if (maxLen <= 0) return 0
        for (len in maxLen downTo 1) {
            if (text.endsWith(tag.substring(0, len))) return len
        }
        return 0
    }
}

data class ModelFetchResult(
    val models: List<ModelInfo>,
    val latencyMs: Int
)

class OpenAIClient {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private fun applyHeaders(
        builder: Request.Builder,
        provider: APIProviderConfig,
        apiKey: String?
    ) {
        builder.header("Accept", "application/json")
        apiKey?.trim()?.takeIf { it.isNotEmpty() }?.let {
            builder.header("Authorization", "Bearer $it")
        }
        for (header in provider.customHeaders) {
            val k = header.key.trim()
            if (k.isNotEmpty()) {
                builder.header(k, header.value)
            }
        }
    }

    suspend fun fetchModels(
        provider: APIProviderConfig,
        apiKey: String?,
        timeoutSeconds: Double = 20.0
    ): ModelFetchResult = withContext(Dispatchers.IO) {
        val url = provider.endpointURL("/models")
            ?: throw OpenAIClientException.InvalidURL(provider.baseURL)

        val reqBuilder = Request.Builder().url(url).get()
        applyHeaders(reqBuilder, provider, apiKey)

        val client = HttpClientFactory.create(
            timeoutSeconds = timeoutSeconds,
            allowSelfSignedTLS = provider.allowSelfSignedTLS
        )

        val start = System.currentTimeMillis()
        client.newCall(reqBuilder.build()).execute().use { response ->
            val latencyMs = (System.currentTimeMillis() - start).toInt().coerceAtLeast(0)
            val contentType = response.header("Content-Type")
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw OpenAIClientException.HttpError(
                    statusCode = response.code,
                    rawBody = bodyStr,
                    displayMessage = ApiErrorFormatter.formatHttpError(response.code, bodyStr, contentType)
                )
            }
            if (ApiErrorFormatter.looksLikeHtml(bodyStr, contentType)) {
                throw OpenAIClientException.InvalidResponse(
                    ApiErrorFormatter.formatUnexpectedHtmlResponse(forStream = false)
                )
            }

            val root = try {
                json.parseToJsonElement(bodyStr).jsonObject
            } catch (_: Exception) {
                throw OpenAIClientException.InvalidResponse(
                    "Server returned an invalid JSON response from /models. Verify your Base URL."
                )
            }
            val models = mutableListOf<ModelInfo>()
            val dataList = root["data"] as? JsonArray
            val modelsList = root["models"] as? JsonArray

            if (dataList != null) {
                for (el in dataList) {
                    val obj = el as? JsonObject ?: continue
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: continue
                    val ownedBy = obj["owned_by"]?.let { if (it is JsonNull) null else it.jsonPrimitive.contentOrNull }
                    models.add(ModelInfo(id = id, ownedBy = ownedBy))
                }
            } else if (modelsList != null) {
                for (el in modelsList) {
                    val obj = el as? JsonObject ?: continue
                    val id = obj["id"]?.jsonPrimitive?.contentOrNull
                        ?: obj["name"]?.jsonPrimitive?.contentOrNull
                        ?: continue
                    val ownedBy = obj["owned_by"]?.let { if (it is JsonNull) null else it.jsonPrimitive.contentOrNull }
                    models.add(ModelInfo(id = id, ownedBy = ownedBy))
                }
            }

            for (manual in provider.manualModelIDs) {
                if (manual.isNotBlank() && models.none { it.id == manual }) {
                    models.add(ModelInfo(id = manual, ownedBy = "manual"))
                }
            }

            ModelFetchResult(models = models, latencyMs = latencyMs)
        }
    }

    fun streamChatCompletion(
        provider: APIProviderConfig,
        apiKey: String?,
        modelID: String,
        apiMessages: List<JsonObject>,
        tools: List<OpenAIToolSchema>,
        generation: GenerationSettings,
        includeStreamOptions: Boolean = true
    ): Flow<StreamDelta> = flow {
        val cleanModel = modelID.trim()
        if (cleanModel.isEmpty()) throw OpenAIClientException.EmptyModelSelection()
        val url = provider.endpointURL("/chat/completions")
            ?: throw OpenAIClientException.InvalidURL(provider.baseURL)

        val bodyObj = buildJsonObject {
            put("model", JsonPrimitive(cleanModel))
            put("messages", JsonArray(apiMessages))
            put("stream", JsonPrimitive(true))
            if (includeStreamOptions) {
                put("stream_options", buildJsonObject {
                    put("include_usage", JsonPrimitive(true))
                })
            }
            put("temperature", JsonPrimitive(generation.temperature))
            put("top_p", JsonPrimitive(generation.topP))
            generation.maxTokens?.takeIf { it > 0 }?.let {
                put("max_tokens", JsonPrimitive(it))
            }
            generation.reasoningLevel.apiValue?.let { effort ->
                put("reasoning_effort", JsonPrimitive(effort))
            }
            if (tools.isNotEmpty()) {
                put("tools", buildJsonArray {
                    tools.forEach { add(it.toJsonElement()) }
                })
                put("tool_choice", JsonPrimitive("auto"))
            }
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .post(bodyObj.toString().toRequestBody(jsonMediaType))
        applyHeaders(reqBuilder, provider, apiKey)
        reqBuilder.header("Accept", "text/event-stream")

        val client = HttpClientFactory.create(
            timeoutSeconds = generation.timeoutSeconds,
            allowSelfSignedTLS = provider.allowSelfSignedTLS
        )

        val call = client.newCall(reqBuilder.build())
        try {
            call.execute().use { response ->
                val contentType = response.header("Content-Type")
                if (!response.isSuccessful) {
                    val errBody = response.body?.string()?.take(16_384).orEmpty()
                    throw OpenAIClientException.HttpError(
                        statusCode = response.code,
                        rawBody = errBody,
                        displayMessage = ApiErrorFormatter.formatHttpError(response.code, errBody, contentType)
                    )
                }
                if (contentType?.contains("text/html", ignoreCase = true) == true) {
                    throw OpenAIClientException.InvalidResponse(
                        ApiErrorFormatter.formatUnexpectedHtmlResponse(forStream = true)
                    )
                }

                val source = response.body?.source() ?: return@use
                var sawNonEmptyLine = false
                while (!source.exhausted()) {
                    currentCoroutineContext().ensureActive()
                    val line = source.readUtf8Line() ?: break
                    if (!sawNonEmptyLine && line.isNotBlank()) {
                        sawNonEmptyLine = true
                        if (ApiErrorFormatter.looksLikeHtml(line)) {
                            throw OpenAIClientException.InvalidResponse(
                                ApiErrorFormatter.formatUnexpectedHtmlResponse(forStream = true)
                            )
                        }
                    }
                    val delta = OpenAISSEParser.parseLine(line)
                    if (delta != null) {
                        emit(delta)
                        if (delta.isDone) break
                    }
                }
            }
        } finally {
            if (!call.isCanceled()) {
                call.cancel()
            }
        }
    }.flowOn(Dispatchers.IO)

    suspend fun generateTitle(
        provider: APIProviderConfig,
        apiKey: String?,
        modelID: String,
        userPrompt: String,
        assistantReply: String,
        timeoutSeconds: Double = 60.0
    ): String? = withContext(Dispatchers.IO) {
        val url = provider.endpointURL("/chat/completions")
            ?: throw OpenAIClientException.InvalidURL(provider.baseURL)

        val snippet = buildString {
            append("User: ").append(userPrompt.take(500))
            if (assistantReply.isNotBlank()) {
                append("\nAssistant: ").append(assistantReply.take(500))
            }
        }
        val bodyObj = buildJsonObject {
            put("model", JsonPrimitive(modelID))
            put("stream", JsonPrimitive(false))
            put("temperature", JsonPrimitive(0.3))
            // Allow enough tokens for reasoning/thinking models to finish thinking and output the title.
            put("max_tokens", JsonPrimitive(1024))
            put("messages", buildJsonArray {
                add(buildJsonObject {
                    put("role", JsonPrimitive("system"))
                    put(
                        "content",
                        JsonPrimitive("You generate concise conversation titles. Reply with ONLY a plain 3 to 6 word title for the conversation. No quotes, no markdown, no prefixes, and no trailing punctuation.")
                    )
                })
                add(buildJsonObject {
                    put("role", JsonPrimitive("user"))
                    put("content", JsonPrimitive("Create a short 3 to 6 word title for this conversation:\n\n$snippet"))
                })
            })
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .post(bodyObj.toString().toRequestBody(jsonMediaType))
        applyHeaders(reqBuilder, provider, apiKey)

        val client = HttpClientFactory.create(
            timeoutSeconds = timeoutSeconds,
            allowSelfSignedTLS = provider.allowSelfSignedTLS
        )

        client.newCall(reqBuilder.build()).execute().use { response ->
            val contentType = response.header("Content-Type")
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw OpenAIClientException.HttpError(
                    statusCode = response.code,
                    rawBody = raw,
                    displayMessage = ApiErrorFormatter.formatHttpError(response.code, raw, contentType)
                )
            }
            if (ApiErrorFormatter.looksLikeHtml(raw, contentType)) {
                throw OpenAIClientException.InvalidResponse(
                    ApiErrorFormatter.formatUnexpectedHtmlResponse(forStream = false)
                )
            }
            val root = json.parseToJsonElement(raw).jsonObject
            val msgObj = ((root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)
                ?.get("message") as? JsonObject
            val rawContent = msgObj?.get("content")
                ?.let { if (it is JsonNull) null else it.jsonPrimitive.contentOrNull }
                .orEmpty()
            cleanGeneratedTitle(rawContent)
        }
    }

    companion object {
        private val completedThinkRegex = Regex(
            """<think>.*?</think>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val unclosedThinkRegex = Regex(
            """<think>.*$""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val leadingPrefixRegex = Regex("""^(?:title\s*:\s*|#+\s*|[-*•]\s*)""", RegexOption.IGNORE_CASE)

        fun cleanGeneratedTitle(raw: String): String? {
            var text = completedThinkRegex.replace(raw, "")
            val endThinkIdx = text.lastIndexOf("</think>", ignoreCase = true)
            if (endThinkIdx >= 0) {
                text = text.substring(endThinkIdx + "</think>".length)
            }
            text = unclosedThinkRegex.replace(text, "")

            val firstLine = text.lines()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
                ?: return null

            var cleaned = leadingPrefixRegex.replace(firstLine, "").trim()
            // Strip surrounding markdown bold/quotes/backticks
            cleaned = cleaned.trim('"', '\'', '`', '*', '_', ' ')
            cleaned = cleaned.trimEnd('.', ':', '!', ';')
            cleaned = cleaned.trim('"', '\'', '`', '*', '_', ' ')
            return cleaned.takeIf { it.isNotEmpty() }?.take(80)
        }
        fun buildAPIMessages(
            messages: List<ChatMessage>,
            systemPrompt: String,
            extraSystemContext: String? = null
        ): List<JsonObject> {
            val result = mutableListOf<JsonObject>()
            var combinedSystem = systemPrompt.trim()
            extraSystemContext?.trim()?.takeIf { it.isNotEmpty() }?.let { extra ->
                combinedSystem = if (combinedSystem.isEmpty()) extra else "$combinedSystem\n\n$extra"
            }
            if (combinedSystem.isNotEmpty()) {
                result.add(buildJsonObject {
                    put("role", JsonPrimitive("system"))
                    put("content", JsonPrimitive(combinedSystem))
                })
            }

            for (msg in messages) {
                when (msg.role) {
                    MessageRole.system -> {
                        result.add(buildJsonObject {
                            put("role", JsonPrimitive("system"))
                            put("content", JsonPrimitive(msg.content))
                        })
                    }

                    MessageRole.user -> {
                        val imageAttachments = msg.attachments.filter {
                            it.kind == AttachmentKind.image && !it.imageBase64.isNullOrEmpty()
                        }
                        val docAttachments = msg.attachments.filter { it.kind == AttachmentKind.document }
                        var composedText = msg.content

                        if (docAttachments.isNotEmpty()) {
                            val docBlocks = docAttachments.mapNotNull { doc ->
                                val text = doc.extractedText?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                                val pageMeta = doc.pageCount?.let { " pages=\"$it\"" }.orEmpty()
                                val truncMeta = if (doc.truncated) " truncated=\"true\"" else ""
                                "<attached_document name=\"${doc.filename}\"$pageMeta$truncMeta>\n$text\n</attached_document>"
                            }
                            if (docBlocks.isNotEmpty()) {
                                val docsJoined = docBlocks.joinToString("\n\n")
                                composedText = if (composedText.isEmpty()) docsJoined else "$docsJoined\n\n$composedText"
                            }
                        }

                        val imageOCRBlocks = imageAttachments.mapNotNull { img ->
                            val ocr = img.ocrText?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                            "<image_ocr name=\"${img.filename}\">\n$ocr\n</image_ocr>"
                        }
                        if (imageOCRBlocks.isNotEmpty()) {
                            val ocrJoined = imageOCRBlocks.joinToString("\n\n")
                            composedText = if (composedText.isEmpty()) ocrJoined else "$ocrJoined\n\n$composedText"
                        }

                        if (imageAttachments.isEmpty()) {
                            result.add(buildJsonObject {
                                put("role", JsonPrimitive("user"))
                                put("content", JsonPrimitive(composedText))
                            })
                        } else {
                            result.add(buildJsonObject {
                                put("role", JsonPrimitive("user"))
                                put("content", buildJsonArray {
                                    if (composedText.isNotEmpty()) {
                                        add(buildJsonObject {
                                            put("type", JsonPrimitive("text"))
                                            put("text", JsonPrimitive(composedText))
                                        })
                                    }
                                    for (img in imageAttachments) {
                                        val b64 = img.imageBase64 ?: continue
                                        val dataURL = "data:${img.mimeType};base64,$b64"
                                        add(buildJsonObject {
                                            put("type", JsonPrimitive("image_url"))
                                            put("image_url", buildJsonObject {
                                                put("url", JsonPrimitive(dataURL))
                                            })
                                        })
                                    }
                                })
                            })
                        }
                    }

                    MessageRole.assistant -> {
                        result.add(buildJsonObject {
                            put("role", JsonPrimitive("assistant"))
                            if (msg.content.isNotEmpty() || msg.toolCalls.isEmpty()) {
                                put("content", JsonPrimitive(msg.content))
                            } else {
                                put("content", JsonNull)
                            }
                            if (msg.toolCalls.isNotEmpty()) {
                                put("tool_calls", buildJsonArray {
                                    for (tc in msg.toolCalls) {
                                        add(buildJsonObject {
                                            put("id", JsonPrimitive(tc.id))
                                            put("type", JsonPrimitive("function"))
                                            put("function", buildJsonObject {
                                                put("name", JsonPrimitive(tc.toolName))
                                                put("arguments", JsonPrimitive(tc.argumentsJSON))
                                            })
                                        })
                                    }
                                })
                            }
                        })
                        for (tc in msg.toolCalls) {
                            val out = tc.output ?: continue
                            result.add(buildJsonObject {
                                put("role", JsonPrimitive("tool"))
                                put("tool_call_id", JsonPrimitive(tc.id))
                                put("name", JsonPrimitive(tc.toolName))
                                put("content", JsonPrimitive(out))
                            })
                        }
                    }

                    MessageRole.tool -> {
                        result.add(buildJsonObject {
                            put("role", JsonPrimitive("tool"))
                            put("content", JsonPrimitive(msg.content))
                            msg.toolCallID?.let { put("tool_call_id", JsonPrimitive(it)) }
                            msg.toolName?.let { put("name", JsonPrimitive(it)) }
                        })
                    }
                }
            }
            return result
        }
    }
}
