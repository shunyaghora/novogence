package com.novogence.novochat.services

import com.novogence.novochat.services.parsers.OfficeDocumentParser
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

object ApiErrorFormatter {
    private val json = Json { ignoreUnknownKeys = true }
    private val htmlTitleRegex = Regex(
        """<title[^>]*>(.*?)</title>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val htmlTagDetectRegex = Regex(
        """<(?:!doctype\s+html|html|head|body|title|div|h1|p|script)\b""",
        RegexOption.IGNORE_CASE
    )
    private val whitespaceRegex = Regex("""\s+""")

    fun looksLikeHtml(body: String, contentType: String? = null): Boolean {
        val ct = contentType?.lowercase().orEmpty()
        if (ct.contains("text/html") || ct.contains("application/xhtml")) return true
        val trimmed = body.trimStart()
        if (trimmed.isEmpty()) return false
        if (trimmed.startsWith("<!doctype html", ignoreCase = true) ||
            trimmed.startsWith("<html", ignoreCase = true)
        ) {
            return true
        }
        return trimmed.startsWith("<") && htmlTagDetectRegex.containsMatchIn(trimmed.take(1024))
    }

    fun formatHttpError(
        statusCode: Int,
        rawBody: String,
        contentType: String? = null
    ): String {
        val trimmed = rawBody.trim()

        // 1. HTML error pages (e.g., Cloudflare 502/521/522/524/530, nginx, reverse proxies)
        if (looksLikeHtml(trimmed, contentType)) {
            return formatHtmlErrorPage(statusCode, trimmed)
        }

        // 2. JSON API errors (OpenAI, LM Studio, Ollama, vLLM, FastAPI, Cloudflare JSON)
        val extractedJsonMsg = extractJsonErrorMessage(trimmed)
        if (!extractedJsonMsg.isNullOrBlank()) {
            val clean = collapseAndTruncate(extractedJsonMsg, 260)
            return "$clean (HTTP $statusCode)"
        }

        // 3. Empty body -> friendly status summary
        if (trimmed.isEmpty()) {
            return friendlyStatusSummary(statusCode)
        }

        // 4. Plain-text error body -> clean & truncate
        val cleanPlain = collapseAndTruncate(trimmed, 240)
        return "API error (HTTP $statusCode): $cleanPlain"
    }

    fun formatUnexpectedHtmlResponse(forStream: Boolean = false): String {
        return if (forStream) {
            "Server returned an HTML page instead of a chat stream. Check that your LLM server is online and verify your Base URL or proxy/Cloudflare Access headers."
        } else {
            "Server returned an HTML page instead of a JSON API response. Check that your LLM server is online and verify your Base URL or proxy/Cloudflare Access headers."
        }
    }

    fun formatThrowable(error: Throwable): String {
        return when (error) {
            is OpenAIClientException -> error.message ?: "API request failed."
            is UnknownHostException -> "Could not resolve server hostname. Check your internet connection and Base URL."
            is ConnectException, is NoRouteToHostException ->
                "Could not connect to the LLM server — check that it is running and reachable."
            is SocketTimeoutException ->
                "Request timed out — the LLM server did not respond in time."
            is SSLHandshakeException, is SSLException ->
                "SSL/TLS handshake failed — if using a self-signed certificate on LAN, enable 'Allow self-signed HTTPS certificates' in Settings."
            is SerializationException ->
                "Server returned an unexpected response format. Verify your Base URL points to an OpenAI-compatible API."
            is IOException -> {
                val detail = error.localizedMessage?.takeIf { it.isNotBlank() }
                if (detail != null) "Network error: ${collapseAndTruncate(detail, 180)}"
                else "Network connection error — check your connection and server status."
            }
            else -> {
                val msg = error.localizedMessage ?: error.message ?: "Request failed."
                if (looksLikeHtml(msg)) {
                    "Server unavailable — received an HTML error page instead of an API response."
                } else {
                    collapseAndTruncate(msg, 260)
                }
            }
        }
    }

    private fun formatHtmlErrorPage(statusCode: Int, html: String): String {
        val isCloudflare = html.contains("cloudflare", ignoreCase = true) ||
            html.contains("cf-error", ignoreCase = true) ||
            html.contains("cf-ray", ignoreCase = true) ||
            statusCode in 520..530

        val via = if (isCloudflare) " (via Cloudflare)" else ""
        return when (statusCode) {
            401 -> "Authentication required (HTTP 401)$via — check your API key or proxy access headers."
            403 -> "Access denied (HTTP 403)$via — check your API key, Cloudflare Access headers, or server permissions."
            404 -> "Endpoint not found (HTTP 404)$via — verify your Base URL (for example, ending in /v1)."
            429 -> "Too many requests (HTTP 429)$via — please wait a moment and try again."
            500 -> "Internal server error (HTTP 500)$via — check your LLM server logs."
            502 -> "LLM server unavailable (HTTP 502 Bad Gateway)$via — your remote server appears to be offline."
            503 -> "LLM server unavailable (HTTP 503 Service Unavailable)$via — your remote server is offline or overloaded."
            504 -> "Gateway timeout (HTTP 504)$via — your LLM server took too long to respond."
            521 -> "LLM server is offline (HTTP 521)$via — origin server refused the connection."
            522 -> "Connection timed out (HTTP 522)$via — could not reach your origin LLM server."
            523 -> "Origin server unreachable (HTTP 523)$via — check that your remote server is online."
            524 -> "Request timed out (HTTP 524)$via — your LLM server took too long to respond."
            530 -> "LLM server unavailable (HTTP 530)$via — your tunnel or remote server appears to be offline."
            in 520..529 -> "LLM server unavailable (HTTP $statusCode)$via — your remote server appears to be offline or unreachable."
            else -> {
                val pageTitle = extractHtmlTitle(html)
                if (!pageTitle.isNullOrBlank()) {
                    "Server error (HTTP $statusCode)$via: $pageTitle"
                } else {
                    friendlyStatusSummary(statusCode)
                }
            }
        }
    }

    private fun friendlyStatusSummary(statusCode: Int): String = when (statusCode) {
        400 -> "Bad request (HTTP 400) — check your model selection and request parameters."
        401 -> "Authentication failed (HTTP 401) — check your API key."
        403 -> "Access forbidden (HTTP 403) — check your API key or access permissions."
        404 -> "Endpoint not found (HTTP 404) — verify your Base URL."
        429 -> "Rate limit exceeded (HTTP 429) — please try again shortly."
        500 -> "Internal server error (HTTP 500)."
        502, 503, in 520..530 -> "LLM server unavailable (HTTP $statusCode) — verify that your server is running."
        504 -> "Gateway timeout (HTTP 504) — server took too long to respond."
        else -> "Server returned HTTP $statusCode."
    }

    private fun extractHtmlTitle(html: String): String? {
        val rawTitle = htmlTitleRegex.find(html)?.groupValues?.getOrNull(1) ?: return null
        val decoded = OfficeDocumentParser.decodeHTMLEntities(rawTitle)
            .replace(whitespaceRegex, " ")
            .trim()
        return decoded.takeIf { it.isNotEmpty() }?.take(120)
    }

    private fun extractJsonErrorMessage(raw: String): String? {
        if (!raw.startsWith("{")) return null
        val obj = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        val errField = obj["error"]
        when (errField) {
            is JsonObject -> {
                errField["message"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
                errField["detail"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
            }
            is JsonPrimitive -> {
                errField.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
            }
            else -> Unit
        }
        (obj["message"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
        (obj["detail"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
        return null
    }

    private fun collapseAndTruncate(text: String, maxLen: Int): String {
        val collapsed = text.replace(whitespaceRegex, " ").trim()
        return if (collapsed.length <= maxLen) collapsed else collapsed.take(maxLen - 1).trimEnd() + "…"
    }
}
