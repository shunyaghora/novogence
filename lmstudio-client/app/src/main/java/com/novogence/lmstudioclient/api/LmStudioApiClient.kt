package com.novogence.lmstudioclient.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

class LmStudioApiClient {

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000
        private const val READ_TIMEOUT_MS = 20_000
        private const val LOAD_READ_TIMEOUT_MS = 180_000

        fun normalizeBaseUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            return if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) {
                trimmed
            } else {
                "http://$trimmed"
            }
        }

        internal fun parseModelsResponse(jsonBody: String): List<LmStudioModel> {
            val root = JSONObject(jsonBody)
            val modelsArray = root.optJSONArray("models")
                ?: root.optJSONArray("data")
                ?: JSONArray()

            val result = ArrayList<LmStudioModel>(modelsArray.length())
            for (i in 0 until modelsArray.length()) {
                val obj = modelsArray.optJSONObject(i) ?: continue
                val key = obj.optString("key").ifBlank { obj.optString("id") }
                if (key.isBlank()) continue

                val displayName = obj.optString("display_name")
                    .ifBlank { key.substringAfterLast('/') }
                val type = obj.optString("type", "llm")
                val publisher = obj.optString("publisher", "")
                val architecture = obj.optString("architecture", "")
                val quantObj = obj.optJSONObject("quantization")
                val quantizationName = quantObj?.optString("name")?.takeIf { it.isNotBlank() }
                    ?: obj.optString("quantization").takeIf { it.isNotBlank() && !it.startsWith("{") }
                val paramsString = obj.optString("params_string").takeIf { it.isNotBlank() }
                val sizeBytes = obj.optLong("size_bytes", 0L)

                val loadedInstances = parseLoadedInstances(obj.optJSONArray("loaded_instances"))

                result.add(
                    LmStudioModel(
                        key = key,
                        displayName = displayName,
                        type = type,
                        publisher = publisher,
                        architecture = architecture,
                        quantizationName = quantizationName,
                        paramsString = paramsString,
                        sizeBytes = sizeBytes,
                        loadedInstances = loadedInstances
                    )
                )
            }

            return result.sortedWith(
                compareByDescending<LmStudioModel> { it.isLoaded }
                    .thenBy { it.displayName.lowercase() }
            )
        }

        private fun parseLoadedInstances(array: JSONArray?): List<LoadedModelInstance> {
            if (array == null || array.length() == 0) return emptyList()
            val instances = ArrayList<LoadedModelInstance>(array.length())
            for (j in 0 until array.length()) {
                val item = array.optJSONObject(j) ?: continue
                val instanceId = item.optString("instance_id")
                    .ifBlank { item.optString("id") }
                if (instanceId.isBlank()) continue
                val config = item.optJSONObject("load_config") ?: item.optJSONObject("config")
                val contextLength = config?.optInt("context_length", -1)?.takeIf { it > 0 }
                val flashAttention = if (config?.has("flash_attention") == true) {
                    config.optBoolean("flash_attention")
                } else {
                    null
                }
                instances.add(
                    LoadedModelInstance(
                        instanceId = instanceId,
                        contextLength = contextLength,
                        flashAttention = flashAttention
                    )
                )
            }
            return instances
        }
    }

    suspend fun listModels(baseUrl: String, apiKey: String): Result<List<LmStudioModel>> =
        withContext(Dispatchers.IO) {
            executeRequest(
                baseUrl = baseUrl,
                path = "/api/v1/models",
                method = "GET",
                apiKey = apiKey,
                body = null,
                readTimeoutMs = READ_TIMEOUT_MS
            ).mapCatching { responseBody ->
                parseModelsResponse(responseBody)
            }
        }

    suspend fun loadModel(
        baseUrl: String,
        apiKey: String,
        modelKey: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("model", modelKey)
            put("echo_load_config", true)
        }.toString()

        executeRequest(
            baseUrl = baseUrl,
            path = "/api/v1/models/load",
            method = "POST",
            apiKey = apiKey,
            body = payload,
            readTimeoutMs = LOAD_READ_TIMEOUT_MS
        ).map { }
    }

    suspend fun unloadModel(
        baseUrl: String,
        apiKey: String,
        instanceId: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("instance_id", instanceId)
        }.toString()

        executeRequest(
            baseUrl = baseUrl,
            path = "/api/v1/models/unload",
            method = "POST",
            apiKey = apiKey,
            body = payload,
            readTimeoutMs = READ_TIMEOUT_MS
        ).map { }
    }

    private fun executeRequest(
        baseUrl: String,
        path: String,
        method: String,
        apiKey: String,
        body: String?,
        readTimeoutMs: Int
    ): Result<String> {
        val normalized = normalizeBaseUrl(baseUrl)
        if (normalized.isBlank()) {
            return Result.failure(IllegalArgumentException("Server URL is required."))
        }
        if (apiKey.isBlank()) {
            return Result.failure(IllegalArgumentException("API key is required."))
        }

        var connection: HttpURLConnection? = null
        return try {
            val url = URL("$normalized$path")
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = readTimeoutMs
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer ${apiKey.trim()}")
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                }
            }

            if (body != null) {
                OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(body)
                    writer.flush()
                }
            }

            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val responseText = stream?.let { input ->
                BufferedReader(InputStreamReader(input, Charsets.UTF_8)).use { it.readText() }
            }.orEmpty()

            if (code in 200..299) {
                Result.success(responseText)
            } else {
                val friendlyError = when (code) {
                    401, 403 -> "Authentication failed ($code). Check your LM Studio API key."
                    404 -> "Endpoint not found ($code). Ensure LM Studio 0.4.0+ server is running."
                    else -> extractServerError(responseText) ?: "Server returned HTTP $code."
                }
                Result.failure(IOException(friendlyError))
            }
        } catch (_: UnknownHostException) {
            Result.failure(IOException("Cannot resolve server host. Check the Server URL."))
        } catch (_: ConnectException) {
            Result.failure(IOException("Connection refused. Verify LM Studio server is running and reachable on your network."))
        } catch (_: SocketTimeoutException) {
            Result.failure(IOException("Request timed out. The server may still be busy loading the model."))
        } catch (e: Exception) {
            Result.failure(IOException(e.localizedMessage ?: "Network request failed."))
        } finally {
            connection?.disconnect()
        }
    }

    private fun extractServerError(responseText: String): String? {
        if (responseText.isBlank()) return null
        return try {
            val obj = JSONObject(responseText)
            obj.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                ?: obj.optString("error").takeIf { it.isNotBlank() && !it.startsWith("{") }
                ?: obj.optString("message").takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            responseText.take(180)
        }
    }
}
