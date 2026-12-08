package com.novogence.novochat.services

import com.novogence.novochat.services.parsers.OfficeDocumentParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import okhttp3.FormBody
import okhttp3.Request
import java.net.URI
import java.net.URLDecoder

data class DuckDuckGoResult(
    val title: String,
    val url: String,
    val snippet: String
)

class DuckDuckGoSearchService {
    private val userAgent =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    suspend fun search(query: String, maxResults: Int = 5): List<DuckDuckGoResult> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        require(trimmed.isNotEmpty()) { "Search query cannot be empty." }
        val limit = maxResults.coerceIn(1, 10)

        try {
            val html = postSearchForm("https://html.duckduckgo.com/html/", trimmed)
            val parsed = parseHTMLResults(html, limit)
            if (parsed.isNotEmpty()) return@withContext parsed
        } catch (_: Exception) {
            // Fall through to DuckDuckGo Lite
        }

        val liteHtml = postSearchForm("https://lite.duckduckgo.com/lite/", trimmed)
        parseLiteResults(liteHtml, limit)
    }

    fun formatSearchResults(results: List<DuckDuckGoResult>, query: String): String {
        if (results.isEmpty()) {
            return "No DuckDuckGo search results found for \"$query\"."
        }
        val lines = mutableListOf("DuckDuckGo search results for \"$query\":", "")
        results.forEachIndexed { idx, item ->
            lines.add("[${idx + 1}] ${item.title}")
            lines.add("URL: ${item.url}")
            if (item.snippet.isNotEmpty()) {
                lines.add("Snippet: ${item.snippet}")
            }
            lines.add("")
        }
        return lines.joinToString("\n")
    }

    suspend fun fetchWebpage(urlString: String, maxChars: Int = 8000): String = withContext(Dispatchers.IO) {
        val trimmed = urlString.trim()
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            throw IllegalArgumentException("Invalid URL: $urlString")
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            throw IllegalArgumentException("Invalid URL: $urlString")
        }

        val request = Request.Builder()
            .url(trimmed)
            .get()
            .header("User-Agent", userAgent)
            .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.8")
            .build()

        val client = HttpClientFactory.create(timeoutSeconds = 20.0)
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("HTTP ${response.code} for $urlString")
            }
            val raw = response.body?.string().orEmpty()
            val contentType = response.header("Content-Type")?.lowercase().orEmpty()
            val cleaned = if (contentType.contains("text/plain") || contentType.contains("application/json")) {
                raw
            } else {
                OfficeDocumentParser.stripHTMLToText(raw)
            }
            val limit = maxChars.coerceIn(500, 30_000)
            if (cleaned.length > limit) {
                cleaned.take(limit) + "\n\n[... Webpage content truncated at $limit characters ...]"
            } else {
                cleaned.ifEmpty { "(Page returned no readable text)" }
            }
        }
    }

    private fun postSearchForm(endpoint: String, query: String): String {
        val formBody = FormBody.Builder()
            .add("q", query)
            .add("kl", "wt-wt")
            .build()

        val request = Request.Builder()
            .url(endpoint)
            .post(formBody)
            .header("User-Agent", userAgent)
            .header("Accept-Language", "en-US,en;q=0.9")
            .build()

        val client = HttpClientFactory.create(timeoutSeconds = 20.0)
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("DuckDuckGo returned HTTP ${response.code}")
            }
            return response.body?.string().orEmpty()
        }
    }

    companion object {
        const val SEARCH_TOOL_NAME = "web_search"
        const val FETCH_TOOL_NAME = "fetch_webpage"

        val toolSchemas: List<OpenAIToolSchema> = listOf(
            OpenAIToolSchema(
                name = SEARCH_TOOL_NAME,
                description = "Search the web using DuckDuckGo to find current information, facts, documentation, or news. Returns titles, URLs, and snippets.",
                parameters = buildJsonObject {
                    put("type", JsonPrimitive("object"))
                    put("properties", buildJsonObject {
                        put("query", buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("The search query string."))
                        })
                        put("max_results", buildJsonObject {
                            put("type", JsonPrimitive("integer"))
                            put("description", JsonPrimitive("Maximum number of results to return (1 to 10, default 5)."))
                        })
                    })
                    put("required", buildJsonArray { add(JsonPrimitive("query")) })
                }
            ),
            OpenAIToolSchema(
                name = FETCH_TOOL_NAME,
                description = "Fetch and extract readable plain text from a specific webpage URL (such as one returned by web_search).",
                parameters = buildJsonObject {
                    put("type", JsonPrimitive("object"))
                    put("properties", buildJsonObject {
                        put("url", buildJsonObject {
                            put("type", JsonPrimitive("string"))
                            put("description", JsonPrimitive("The full http:// or https:// URL of the webpage to fetch."))
                        })
                        put("max_chars", buildJsonObject {
                            put("type", JsonPrimitive("integer"))
                            put("description", JsonPrimitive("Maximum characters of readable text to return (default 8000)."))
                        })
                    })
                    put("required", buildJsonArray { add(JsonPrimitive("url")) })
                }
            )
        )

        private val htmlLinkRegex = Regex(
            """<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val htmlSnippetRegex = Regex(
            """<(?:a|div)[^>]*class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</(?:a|div)>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val liteLinkRegex = Regex(
            """<a[^>]*class=['"][^'"]*result-link[^'"]*['"][^>]*href=['"]([^'"]+)['"][^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val liteAltLinkRegex = Regex(
            """<a[^>]*href=['"]([^'"]+)['"][^>]*class=['"][^'"]*result-link[^'"]*['"][^>]*>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val liteSnippetRegex = Regex(
            """<td[^>]*class=['"][^'"]*result-snippet[^'"]*['"][^>]*>(.*?)</td>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val tagRegex = Regex("""<[^>]+>""", RegexOption.DOT_MATCHES_ALL)
        private val wsRegex = Regex("""\s+""")

        fun parseHTMLResults(html: String, maxResults: Int = 5): List<DuckDuckGoResult> {
            val linkMatches = htmlLinkRegex.findAll(html).toList()
            val snippetMatches = htmlSnippetRegex.findAll(html).toList()
            val results = mutableListOf<DuckDuckGoResult>()
            for ((index, match) in linkMatches.withIndex()) {
                if (results.size >= maxResults) break
                val rawHref = OfficeDocumentParser.decodeHTMLEntities(match.groupValues[1])
                val resolvedURL = unwrapDuckDuckGoURL(rawHref)
                if (resolvedURL.contains("duckduckgo.com/y.js")) continue

                val title = cleanInlineHTML(match.groupValues[2])
                val snippet = if (index < snippetMatches.size) {
                    cleanInlineHTML(snippetMatches[index].groupValues[1])
                } else ""

                if (title.isNotEmpty() && resolvedURL.isNotEmpty()) {
                    results.add(DuckDuckGoResult(title = title, url = resolvedURL, snippet = snippet))
                }
            }
            return results
        }

        fun parseLiteResults(html: String, maxResults: Int = 5): List<DuckDuckGoResult> {
            var linkMatches = liteLinkRegex.findAll(html).toList()
            if (linkMatches.isEmpty()) {
                linkMatches = liteAltLinkRegex.findAll(html).toList()
            }
            val snippetMatches = liteSnippetRegex.findAll(html).toList()
            val results = mutableListOf<DuckDuckGoResult>()
            for ((index, match) in linkMatches.withIndex()) {
                if (results.size >= maxResults) break
                val rawHref = OfficeDocumentParser.decodeHTMLEntities(match.groupValues[1])
                val resolvedURL = unwrapDuckDuckGoURL(rawHref)
                if (resolvedURL.contains("duckduckgo.com/y.js")) continue

                val title = cleanInlineHTML(match.groupValues[2])
                val snippet = if (index < snippetMatches.size) {
                    cleanInlineHTML(snippetMatches[index].groupValues[1])
                } else ""

                if (title.isNotEmpty() && resolvedURL.isNotEmpty()) {
                    results.add(DuckDuckGoResult(title = title, url = resolvedURL, snippet = snippet))
                }
            }
            return results
        }

        fun unwrapDuckDuckGoURL(raw: String): String {
            var normalized = raw.trim()
            if (normalized.startsWith("//")) {
                normalized = "https:$normalized"
            } else if (normalized.startsWith("/l/?")) {
                normalized = "https://duckduckgo.com$normalized"
            }
            return try {
                val uri = URI(normalized)
                val query = uri.rawQuery ?: return normalized
                for (pair in query.split("&")) {
                    val parts = pair.split("=", limit = 2)
                    if (parts.size == 2 && parts[0] == "uddg") {
                        val decoded = URLDecoder.decode(parts[1], "UTF-8")
                        if (decoded.isNotEmpty()) return decoded
                    }
                }
                normalized
            } catch (_: Exception) {
                normalized
            }
        }

        private fun cleanInlineHTML(fragment: String): String {
            val stripped = tagRegex.replace(fragment, "")
            return OfficeDocumentParser.decodeHTMLEntities(stripped)
                .replace(wsRegex, " ")
                .trim()
        }
    }
}
