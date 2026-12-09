package com.novogence.novotunes.services

import com.novogence.novotunes.data.models.AudioFileSupport
import com.novogence.novotunes.data.models.FolderNode
import com.novogence.novotunes.data.models.FolderTreeBuilder
import com.novogence.novotunes.data.models.MusicSource
import com.novogence.novotunes.data.models.Track
import com.novogence.novotunes.data.models.TrackLocation
import com.novogence.novotunes.data.storage.RemoteCacheManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

data class WebDAVEntry(
    val url: String,
    val displayName: String,
    val isCollection: Boolean,
    val contentLength: Long? = null
)

object WebDAVXmlParser {
    fun parse(xmlBytes: ByteArray, baseUrl: String): List<WebDAVEntry> {
        val baseUri = try {
            URI(baseUrl)
        } catch (_: Exception) {
            return emptyList()
        }

        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val doc = try {
            factory.newDocumentBuilder().parse(ByteArrayInputStream(xmlBytes))
        } catch (_: Exception) {
            return emptyList()
        }

        val entries = mutableListOf<WebDAVEntry>()
        val allNodes = doc.getElementsByTagName("*")
        for (i in 0 until allNodes.length) {
            val node = allNodes.item(i)
            if (node.nodeType != Node.ELEMENT_NODE) continue
            val elem = node as Element
            if (!localName(elem).equals("response", ignoreCase = true)) continue

            var rawHref: String? = null
            var displayName: String? = null
            var isCollection = false
            var contentLength: Long? = null

            val descendants = elem.getElementsByTagName("*")
            for (j in 0 until descendants.length) {
                val child = descendants.item(j) as? Element ?: continue
                when (localName(child).lowercase(Locale.ROOT)) {
                    "href" -> {
                        val txt = child.textContent?.trim()
                        if (!txt.isNullOrEmpty() && rawHref == null) rawHref = txt
                    }
                    "displayname" -> {
                        val txt = child.textContent?.trim()
                        if (!txt.isNullOrEmpty() && displayName == null) displayName = txt
                    }
                    "collection" -> {
                        isCollection = true
                    }
                    "getcontentlength" -> {
                        val txt = child.textContent?.trim()
                        if (!txt.isNullOrEmpty() && contentLength == null) {
                            contentLength = txt.toLongOrNull()
                        }
                    }
                }
            }

            if (rawHref != null) {
                val resolved = resolveUrl(rawHref, baseUri) ?: continue
                val fallbackName = lastPathSegment(resolved)
                val finalName = if (!displayName.isNullOrBlank()) displayName else fallbackName
                val isDir = isCollection || rawHref.endsWith("/")
                entries.add(
                    WebDAVEntry(
                        url = resolved,
                        displayName = finalName,
                        isCollection = isDir,
                        contentLength = contentLength
                    )
                )
            }
        }
        return entries
    }

    private fun localName(elem: Element): String {
        val local = elem.localName
        if (!local.isNullOrEmpty()) return local
        val name = elem.tagName
        val colon = name.lastIndexOf(':')
        return if (colon >= 0) name.substring(colon + 1) else name
    }

    private fun resolveUrl(rawHref: String, baseUri: URI): String? {
        return try {
            val cleaned = rawHref.replace(" ", "%20")
            val candidate = URI(cleaned)
            val resolved = if (candidate.isAbsolute) candidate else baseUri.resolve(candidate)
            resolved.toString()
        } catch (_: Exception) {
            null
        }
    }

    fun lastPathSegment(url: String): String {
        val rawPath = try {
            URI(url).rawPath ?: ""
        } catch (_: Exception) {
            url
        }
        val trimmed = rawPath.trimEnd('/')
        val segment = trimmed.substringAfterLast('/', trimmed)
        return try {
            URLDecoder.decode(segment, "UTF-8")
        } catch (_: Exception) {
            segment
        }
    }
}

class WebDAVService(
    private val httpClient: OkHttpClient,
    private val cacheManager: RemoteCacheManager
) {
    companion object {
        private val PROPFIND_BODY = """
            <?xml version="1.0" encoding="utf-8" ?>
            <D:propfind xmlns:D="DAV:">
                <D:prop>
                    <D:displayname/>
                    <D:resourcetype/>
                    <D:getcontentlength/>
                </D:prop>
            </D:propfind>
        """.trimIndent()

        fun authorizationHeaders(username: String?, password: String?): Map<String, String> {
            if (username.isNullOrEmpty()) return emptyMap()
            val raw = "$username:${password.orEmpty()}"
            val encoded = Base64.getEncoder().encodeToString(raw.toByteArray(Charsets.UTF_8))
            return mapOf("Authorization" to "Basic $encoded")
        }
    }

    suspend fun scan(source: MusicSource, password: String? = null): FolderNode =
        withContext(Dispatchers.IO) {
            val trimmed = source.location.trim()
            val uri = try {
                URI(trimmed)
            } catch (_: Exception) {
                throw IllegalArgumentException("Invalid WebDAV URL: $trimmed. Use an http:// or https:// URL.")
            }
            val scheme = uri.scheme?.lowercase(Locale.ROOT)
            if ((scheme != "http" && scheme != "https") || uri.host.isNullOrEmpty()) {
                throw IllegalArgumentException("Invalid WebDAV URL: $trimmed. Use an http:// or https:// URL.")
            }

            val rootUrl = if (trimmed.endsWith("/")) trimmed else "$trimmed/"
            val headers = authorizationHeaders(source.username, password)
            val tracks = mutableListOf<Track>()
            val visited = hashSetOf<String>()

            walkCollection(
                collectionUrl = rootUrl,
                relativeFolderPath = "",
                source = source,
                headers = headers,
                recursive = source.recursive,
                visited = visited,
                tracks = tracks
            )

            FolderTreeBuilder.buildTree(source, tracks)
        }

    suspend fun ensureLocalCachedFile(
        source: MusicSource,
        remoteUrl: String,
        password: String? = null
    ): File = withContext(Dispatchers.IO) {
        val fileName = WebDAVXmlParser.lastPathSegment(remoteUrl)
        val ext = AudioFileSupport.extensionOf(fileName)
        cacheManager.existingCachedFile(source.id, remoteUrl, ext)?.let { return@withContext it }

        val reqBuilder = Request.Builder().url(remoteUrl).get()
        for ((k, v) in authorizationHeaders(source.username, password)) {
            reqBuilder.header(k, v)
        }

        val dest = cacheManager.cachedFile(source.id, remoteUrl, ext)
        val part = File(dest.parentFile, "${dest.name}.part")
        if (part.exists()) part.delete()

        httpClient.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("WebDAV server returned HTTP ${response.code} for $remoteUrl")
            }
            val body = response.body ?: throw IllegalStateException("Empty response from WebDAV server")
            body.byteStream().use { input ->
                part.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        }

        if (dest.exists()) dest.delete()
        if (!part.renameTo(dest)) {
            part.copyTo(dest, overwrite = true)
            part.delete()
        }
        cacheManager.pruneIfNeeded()
        dest
    }

    suspend fun fetchBytes(url: String, username: String?, password: String?): ByteArray? =
        withContext(Dispatchers.IO) {
            try {
                val reqBuilder = Request.Builder().url(url).get()
                for ((k, v) in authorizationHeaders(username, password)) {
                    reqBuilder.header(k, v)
                }
                httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.bytes() else null
                }
            } catch (_: Exception) {
                null
            }
        }

    private fun walkCollection(
        collectionUrl: String,
        relativeFolderPath: String,
        source: MusicSource,
        headers: Map<String, String>,
        recursive: Boolean,
        visited: MutableSet<String>,
        tracks: MutableList<Track>
    ) {
        val canonical = normalizedCollectionKey(collectionUrl)
        if (!visited.add(canonical)) return

        val entries = propfind(collectionUrl, headers)
        val childCollections = mutableListOf<Pair<String, String>>()
        val audioEntries = mutableListOf<WebDAVEntry>()
        var coverUrl: String? = null

        for (entry in entries) {
            if (normalizedCollectionKey(entry.url) == canonical) continue
            val name = entry.displayName.trim('/')
            if (name.isEmpty()) continue

            if (entry.isCollection) {
                if (!AudioFileSupport.shouldSkipDirectory(name)) {
                    val childUrl = if (entry.url.endsWith("/")) entry.url else "${entry.url}/"
                    childCollections.add(childUrl to name)
                }
            } else {
                if (AudioFileSupport.shouldSkipFile(name)) continue
                val fileName = WebDAVXmlParser.lastPathSegment(entry.url).ifEmpty { name }
                if (coverUrl == null && AudioFileSupport.isCoverImage(fileName)) {
                    coverUrl = entry.url
                } else if (AudioFileSupport.isSupportedAudioFile(fileName)) {
                    audioEntries.add(entry)
                }
            }
        }

        for (item in audioEntries) {
            val fileName = WebDAVXmlParser.lastPathSegment(item.url).ifEmpty { item.displayName }
            tracks.add(
                Track.create(
                    sourceId = source.id,
                    sourceName = source.name,
                    relativeFolderPath = relativeFolderPath,
                    fileName = fileName,
                    location = TrackLocation.WebDav(source.id, item.url),
                    fileSize = item.contentLength,
                    folderArtworkUri = coverUrl
                )
            )
        }

        if (!recursive) return

        childCollections.sortWith { a, b -> AudioFileSupport.naturalCompare(a.second, b.second) }
        for ((childUrl, childName) in childCollections) {
            val nextRel = if (relativeFolderPath.isEmpty()) childName else "$relativeFolderPath/$childName"
            walkCollection(
                collectionUrl = childUrl,
                relativeFolderPath = nextRel,
                source = source,
                headers = headers,
                recursive = true,
                visited = visited,
                tracks = tracks
            )
        }
    }

    private fun propfind(url: String, headers: Map<String, String>): List<WebDAVEntry> {
        val body = PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType())
        val reqBuilder = Request.Builder()
            .url(url)
            .method("PROPFIND", body)
            .header("Depth", "1")
        for ((k, v) in headers) {
            reqBuilder.header(k, v)
        }
        httpClient.newCall(reqBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException(
                    "WebDAV server returned HTTP ${response.code} for $url. Check credentials and permissions."
                )
            }
            val bytes = response.body?.bytes() ?: throw IllegalStateException("Empty WebDAV response.")
            return WebDAVXmlParser.parse(bytes, url)
        }
    }

    private fun normalizedCollectionKey(url: String): String {
        return try {
            val uri = URI(url)
            val decodedPath = URLDecoder.decode(uri.rawPath ?: "", "UTF-8").trim('/')
            val host = (uri.host ?: "").lowercase(Locale.ROOT)
            val port = if (uri.port > 0) ":${uri.port}" else ""
            "${uri.scheme?.lowercase(Locale.ROOT) ?: "http"}://$host$port/$decodedPath"
        } catch (_: Exception) {
            url.trimEnd('/')
        }
    }
}
