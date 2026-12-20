package com.novogence.novobot.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration

/**
 * Extracts, normalizes, and safely opens HTTP/HTTPS URLs (such as MCP OAuth authorization links)
 * from both plain prose and JSON payloads displayed inside dialogs and overlays.
 */
object LinkUtils {
    private val RAW_URL_REGEX = Regex("""https?(?::\/\/|:\\/\\/)\S+""", RegexOption.IGNORE_CASE)
    private val TRAILING_TRIM_CHARS = charArrayOf('"', '\'', ',', '.', ';', ':', ')', ']', '}', '>', '`', '\\', '*', '|')
    private val AUTH_KEYWORDS = listOf(
        "oauth", "authorize", "authorization", "login", "signin", "sign-in",
        "auth", "consent", "device/code", "accounts.google.com", "openid", "sso",
        "client_id="
    )
    private val DOC_HOST_PREFIXES = listOf(
        "https://developers.",
        "http://developers.",
        "https://support.google.com",
        "http://support.google.com",
        "https://docs.github.com",
        "https://cloud.google.com/docs",
        "https://developer.android.com",
        "https://developer.mozilla.org",
        "https://en.wikipedia.org"
    )

    data class UrlMatch(val start: Int, val endExclusive: Int, val url: String)

    fun normalizeJsonUrl(raw: String): String = raw
        .replace("\\/", "/")
        .replace("\\u002f", "/", ignoreCase = true)
        .replace("\\u0026", "&", ignoreCase = true)
        .replace("\\u003d", "=", ignoreCase = true)
        .replace("\\u003f", "?", ignoreCase = true)
        .replace("&amp;", "&", ignoreCase = true)

    fun findHttpUrlMatches(text: String): List<UrlMatch> {
        if (text.isEmpty() || !text.contains("http", ignoreCase = true)) return emptyList()
        val matches = mutableListOf<UrlMatch>()
        for (m in RAW_URL_REGEX.findAll(text)) {
            val raw = m.value
            val cutAtJson = raw.indexOfFirst { it == '"' || it == '\'' || it == '\n' || it == '\r' }
            var trimmed = if (cutAtJson >= 0) raw.substring(0, cutAtJson) else raw
            val escapedBreak = listOf("\\n", "\\r", "\\t", "\\u0022", "\\u0027")
                .mapNotNull { seq -> trimmed.indexOf(seq, ignoreCase = true).takeIf { it >= 0 } }
                .minOrNull()
            if (escapedBreak != null) {
                trimmed = trimmed.substring(0, escapedBreak)
            }
            while (trimmed.isNotEmpty() && trimmed.last() in TRAILING_TRIM_CHARS) {
                trimmed = trimmed.dropLast(1)
            }
            val normalized = normalizeJsonUrl(trimmed)
            if (isAllowedHttpUrl(normalized)) {
                matches.add(UrlMatch(m.range.first, m.range.first + trimmed.length, normalized))
            }
        }
        return matches
    }

    fun extractHttpUrls(text: String): List<String> =
        findHttpUrlMatches(text).map { it.url }.distinct()

    fun isAllowedHttpUrl(url: String): Boolean {
        val low = url.lowercase()
        return (low.startsWith("https://") || low.startsWith("http://")) && url.length > 10
    }

    fun isDocumentationUrl(url: String): Boolean {
        val low = url.lowercase()
        if (DOC_HOST_PREFIXES.any { low.startsWith(it) }) return true
        return low.contains("/docs/") || low.contains("/documentation/") || low.contains("…")
    }

    fun isOAuthOrAuthUrl(url: String): Boolean {
        if (isDocumentationUrl(url)) return false
        val low = url.lowercase()
        return AUTH_KEYWORDS.any { low.contains(it) }
    }

    fun openHttpUrl(context: Context, url: String): Boolean {
        if (!isAllowedHttpUrl(url)) return false
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun buildLinkifiedAnnotatedString(
        text: String,
        linkColor: Color,
        onOpenUrl: ((String) -> Unit)? = null
    ): AnnotatedString {
        val urlMatches = findHttpUrlMatches(text)
        if (urlMatches.isEmpty()) return AnnotatedString(text)
        val linkStyle = TextLinkStyles(
            style = SpanStyle(
                color = linkColor,
                textDecoration = TextDecoration.Underline
            )
        )
        return buildAnnotatedString {
            append(text)
            for (match in urlMatches) {
                if (match.start in 0..text.length && match.endExclusive in match.start..text.length) {
                    val annotation = if (onOpenUrl != null) {
                        LinkAnnotation.Url(
                            url = match.url,
                            styles = linkStyle,
                            linkInteractionListener = { onOpenUrl(match.url) }
                        )
                    } else {
                        LinkAnnotation.Url(url = match.url, styles = linkStyle)
                    }
                    addLink(
                        url = annotation,
                        start = match.start,
                        end = match.endExclusive
                    )
                }
            }
        }
    }
}
