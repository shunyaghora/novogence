package com.novogence.novobot.services.mcp

import com.novogence.novobot.data.models.MCPServerConfig
import com.novogence.novobot.services.ApiErrorFormatter
import com.novogence.novobot.ui.components.LinkUtils
import com.novogence.novobot.services.HttpClientFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

sealed class MCPTransportException(message: String) : Exception(message) {
    class NotStarted : MCPTransportException("MCP transport is not connected.")
    class ProcessLaunchFailed(msg: String) : MCPTransportException("Failed to launch MCP server: $msg")
    class ProcessExited(code: Int) : MCPTransportException("MCP server process exited with code $code.")
    class InvalidEndpoint(url: String) : MCPTransportException("Invalid MCP server URL: $url")
    class HttpError(code: Int, msg: String) : MCPTransportException(
        if (msg.contains("HTTP $code")) "MCP: $msg" else "MCP HTTP error $code: $msg"
    )
    class Timeout(method: String) : MCPTransportException("MCP request '$method' timed out.")
    class InvalidResponse(msg: String) : MCPTransportException("Invalid MCP response: $msg")
    class RpcError(code: Int, msg: String) : MCPTransportException("MCP error ($code): $msg")
}

interface MCPTransport {
    suspend fun start()
    suspend fun sendRequest(id: Long, method: String, params: JsonElement?, timeoutSeconds: Double = 30.0): JsonElement
    suspend fun sendNotification(method: String, params: JsonElement?)
    suspend fun stop()
    suspend fun recentLogs(): List<String>
}

class HTTPMCPTransport(private val config: MCPServerConfig) : MCPTransport {
    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val mutex = Mutex()
    private var sessionID: String? = null
    private val logs = mutableListOf<String>()
    private val maxLogLines = 150

    override suspend fun start() = mutex.withLock {
        val trimmed = config.url.trim()
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            throw MCPTransportException.InvalidEndpoint(config.url)
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            throw MCPTransportException.InvalidEndpoint(config.url)
        }
        sessionID = null
        appendLog("[info] Ready for HTTP MCP endpoint: $trimmed")
    }

    override suspend fun sendRequest(
        id: Long,
        method: String,
        params: JsonElement?,
        timeoutSeconds: Double
    ): JsonElement = withContext(Dispatchers.IO) {
        val url = config.url.trim()
        if (url.isEmpty()) throw MCPTransportException.InvalidEndpoint(config.url)

        val payload = buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("id", JsonPrimitive(id))
            put("method", JsonPrimitive(method))
            if (params != null) put("params", params)
        }

        val currentSid = mutex.withLock { sessionID }
        val reqBuilder = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(jsonMediaType))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
        if (!currentSid.isNullOrEmpty()) {
            reqBuilder.header("Mcp-Session-Id", currentSid)
        }
        for (h in config.headers) {
            val k = h.key.trim()
            if (k.isNotEmpty()) reqBuilder.header(k, h.value)
        }

        val client = HttpClientFactory.create(timeoutSeconds = timeoutSeconds, allowSelfSignedTLS = true)
        client.newCall(reqBuilder.build()).execute().use { response ->
            response.header("Mcp-Session-Id")?.takeIf { it.isNotEmpty() }?.let { sid ->
                mutex.withLock { sessionID = sid }
            }
            val contentType = response.header("Content-Type")
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val friendlyBase = ApiErrorFormatter.formatHttpError(response.code, body, contentType)
                val friendly = appendPreservedAuthUrls(
                    friendlyBase,
                    listOfNotNull(
                        response.header("WWW-Authenticate"),
                        response.header("Location"),
                        body
                    )
                )
                mutex.withLock { appendLog("[error] $friendly") }
                throw MCPTransportException.HttpError(response.code, friendly)
            }

            val lowerCT = contentType?.lowercase().orEmpty()
            if (ApiErrorFormatter.looksLikeHtml(body, contentType)) {
                throw MCPTransportException.InvalidResponse("MCP server returned an HTML page instead of a JSON-RPC response.")
            }
            val rpcObj: JsonObject = if (lowerCT.contains("text/event-stream")) {
                extractRPCMessageFromSSE(body, id)
                    ?: throw MCPTransportException.InvalidResponse("No JSON-RPC payload found in SSE response")
            } else {
                json.parseToJsonElement(body).jsonObject
            }

            val errObj = rpcObj["error"] as? JsonObject
            if (errObj != null) {
                val code = errObj["code"]?.jsonPrimitive?.intOrNull ?: -1
                val msgBase = errObj["message"]?.jsonPrimitive?.contentOrNull ?: errObj.toString()
                val msg = appendPreservedAuthUrls(msgBase, listOf(errObj.toString()))
                throw MCPTransportException.RpcError(code, msg)
            }
            rpcObj["result"] ?: buildJsonObject { }
        }
    }

    override suspend fun sendNotification(method: String, params: JsonElement?) {
        withContext(Dispatchers.IO) {
            val url = config.url.trim()
            if (url.isEmpty()) return@withContext
            val payload = buildJsonObject {
                put("jsonrpc", JsonPrimitive("2.0"))
                put("method", JsonPrimitive(method))
                if (params != null) put("params", params)
            }
            val currentSid = mutex.withLock { sessionID }
            val reqBuilder = Request.Builder()
                .url(url)
                .post(payload.toString().toRequestBody(jsonMediaType))
                .header("Content-Type", "application/json")
                .header("Accept", "application/json, text/event-stream")
            if (!currentSid.isNullOrEmpty()) {
                reqBuilder.header("Mcp-Session-Id", currentSid)
            }
            for (h in config.headers) {
                val k = h.key.trim()
                if (k.isNotEmpty()) reqBuilder.header(k, h.value)
            }
            val client = HttpClientFactory.create(timeoutSeconds = 15.0, allowSelfSignedTLS = true)
            runCatching {
                client.newCall(reqBuilder.build()).execute().close()
            }
        }
    }

    override suspend fun stop() = mutex.withLock {
        sessionID = null
    }

    override suspend fun recentLogs(): List<String> = mutex.withLock { logs.toList() }

    private fun appendLog(line: String) {
        logs.add(line)
        if (logs.size > maxLogLines) {
            logs.subList(0, logs.size - maxLogLines).clear()
        }
    }

    companion object {
        private val sseJson = Json { ignoreUnknownKeys = true }

        /**
         * Preserves full untruncated OAuth/HTTP URLs from MCP HTTP headers, error bodies, and
         * JSON-RPC `error.data` objects even when the summary error message is truncated.
         */
        internal fun appendPreservedAuthUrls(baseMessage: String, rawSources: List<String>): String {
            val urls = rawSources
                .flatMap { LinkUtils.extractHttpUrls(it) }
                .filterNot { LinkUtils.isDocumentationUrl(it) }
                .distinct()
                .filterNot { baseMessage.contains(it) }
            return if (urls.isEmpty()) baseMessage else "$baseMessage\nAuth URL: ${urls.joinToString("\n")}"
        }

        fun extractRPCMessageFromSSE(sseText: String, expectedID: Long): JsonObject? {
            var lastCandidate: JsonObject? = null
            for (line in sseText.lines()) {
                val trimmed = line.trim()
                if (!trimmed.startsWith("data:")) continue
                val payload = trimmed.removePrefix("data:").trim()
                val obj = try {
                    sseJson.parseToJsonElement(payload).jsonObject
                } catch (_: Exception) {
                    continue
                }
                if (obj["id"]?.jsonPrimitive?.longOrNull == expectedID) {
                    return obj
                }
                if (obj.containsKey("result") || obj.containsKey("error")) {
                    lastCandidate = obj
                }
            }
            return lastCandidate
        }
    }
}

class StdioMCPTransport(private val config: MCPServerConfig) : MCPTransport {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<JsonElement>>()
    private val logs = mutableListOf<String>()
    private val maxLogLines = 150

    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var ioScope: CoroutineScope? = null

    override suspend fun start() {
        stop()
        val cmd = config.command.trim()
        if (cmd.isEmpty()) {
            throw MCPTransportException.ProcessLaunchFailed("Command cannot be empty.")
        }

        withContext(Dispatchers.IO) {
            try {
                val pb = ProcessBuilder(listOf(cmd) + config.args)
                val cwd = config.workingDirectory.trim()
                if (cwd.isNotEmpty()) {
                    pb.directory(File(cwd))
                }
                val env = pb.environment()
                env["PYTHONUNBUFFERED"] = "1"
                for (pair in config.env) {
                    val k = pair.key.trim()
                    if (k.isNotEmpty()) env[k] = pair.value
                }

                val proc = pb.start()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                mutex.withLock {
                    process = proc
                    writer = BufferedWriter(OutputStreamWriter(proc.outputStream, Charsets.UTF_8))
                    ioScope = scope
                    appendLog("[info] Started process: $cmd ${config.args.joinToString(" ")}")
                }

                scope.launch {
                    BufferedReader(InputStreamReader(proc.inputStream, Charsets.UTF_8)).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            handleStdoutLine(line)
                        }
                    }
                    val exitCode = runCatching { proc.waitFor() }.getOrDefault(-1)
                    mutex.withLock { appendLog("[info] Process exited (status $exitCode)") }
                    failAllPending(MCPTransportException.ProcessExited(exitCode))
                }

                scope.launch {
                    BufferedReader(InputStreamReader(proc.errorStream, Charsets.UTF_8)).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            mutex.withLock { appendLog("[stderr] $line") }
                        }
                    }
                }
            } catch (e: Exception) {
                throw MCPTransportException.ProcessLaunchFailed(e.localizedMessage ?: e.message ?: "Launch failed")
            }
        }
    }

    override suspend fun sendRequest(
        id: Long,
        method: String,
        params: JsonElement?,
        timeoutSeconds: Double
    ): JsonElement {
        val currentWriter = mutex.withLock {
            if (process?.isAlive != true) throw MCPTransportException.NotStarted()
            writer ?: throw MCPTransportException.NotStarted()
        }

        val payload = buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("id", JsonPrimitive(id))
            put("method", JsonPrimitive(method))
            if (params != null) put("params", params)
        }

        val deferred = CompletableDeferred<JsonElement>()
        pending[id] = deferred

        try {
            withContext(Dispatchers.IO) {
                synchronized(currentWriter) {
                    currentWriter.write(payload.toString())
                    currentWriter.newLine()
                    currentWriter.flush()
                }
            }
            return withTimeout((timeoutSeconds.coerceAtLeast(1.0) * 1000).toLong()) {
                deferred.await()
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            pending.remove(id)
            throw MCPTransportException.Timeout(method)
        } catch (e: Exception) {
            pending.remove(id)
            throw e
        }
    }

    override suspend fun sendNotification(method: String, params: JsonElement?) {
        val currentWriter = mutex.withLock {
            if (process?.isAlive != true) return
            writer ?: return
        }
        val payload = buildJsonObject {
            put("jsonrpc", JsonPrimitive("2.0"))
            put("method", JsonPrimitive(method))
            if (params != null) put("params", params)
        }
        withContext(Dispatchers.IO) {
            runCatching {
                synchronized(currentWriter) {
                    currentWriter.write(payload.toString())
                    currentWriter.newLine()
                    currentWriter.flush()
                }
            }
        }
    }

    override suspend fun stop() {
        val procToKill: Process?
        val scopeToCancel: CoroutineScope?
        mutex.withLock {
            runCatching { writer?.close() }
            writer = null
            procToKill = process
            process = null
            scopeToCancel = ioScope
            ioScope = null
        }
        runCatching { procToKill?.destroy() }
        scopeToCancel?.cancel()
        failAllPending(MCPTransportException.NotStarted())
    }

    override suspend fun recentLogs(): List<String> = mutex.withLock { logs.toList() }

    private suspend fun handleStdoutLine(line: String) {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return
        val obj = try {
            json.parseToJsonElement(trimmed).jsonObject
        } catch (_: Exception) {
            mutex.withLock { appendLog("[stdout] $trimmed") }
            return
        }
        val reqId = obj["id"]?.jsonPrimitive?.longOrNull ?: return
        val deferred = pending.remove(reqId) ?: return
        val errObj = obj["error"] as? JsonObject
        if (errObj != null) {
            val code = errObj["code"]?.jsonPrimitive?.intOrNull ?: -1
            val msg = errObj["message"]?.jsonPrimitive?.contentOrNull ?: errObj.toString()
            deferred.completeExceptionally(MCPTransportException.RpcError(code, msg))
        } else {
            deferred.complete(obj["result"] ?: buildJsonObject { })
        }
    }

    private fun failAllPending(error: Throwable) {
        val keys = pending.keys.toList()
        for (k in keys) {
            pending.remove(k)?.completeExceptionally(error)
        }
    }

    private fun appendLog(line: String) {
        logs.add(line)
        if (logs.size > maxLogLines) {
            logs.subList(0, logs.size - maxLogLines).clear()
        }
    }
}
