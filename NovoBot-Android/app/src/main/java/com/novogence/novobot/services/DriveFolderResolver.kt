package com.novogence.novobot.services

import com.novogence.novobot.data.models.AppConfig
import com.novogence.novobot.data.models.MCPServerConfig
import com.novogence.novobot.services.mcp.MCPManager
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class FolderIdParamSpec(
    val name: String,
    val isArray: Boolean
)

/**
 * Pure-JVM helpers for normalizing the default Google Drive folder name,
 * parsing `workspace-mcp` Drive search/create responses, and schema-aware
 * `folder_id` parameter injection.
 */
object DriveFolderUtils {
    const val DEFAULT_DRIVE_FOLDER = AppConfig.DEFAULT_DRIVE_FOLDER
    const val DRIVE_FOLDER_MIME_TYPE = "application/vnd.google-apps.folder"

    val FOLDER_ID_PARAM_CANDIDATES = listOf(
        "folder_id",
        "folderId",
        "parent_folder_id",
        "parentFolderId",
        "parent_id",
        "parentId",
        "parents"
    )

    private val SEARCH_TOOL_CANDIDATES = listOf(
        "search_drive_files",
        "list_drive_items"
    )
    private val CREATE_FOLDER_TOOL_CANDIDATES = listOf(
        "create_drive_folder",
        "create_folder"
    )

    private val PLAIN_TEXT_ID_REGEX = Regex(
        """(?:file\s*id|folder\s*id|\bid\b)\s*(?:[:=]|\s+)\s*["']?([A-Za-z0-9_-]{10,})["']?""",
        RegexOption.IGNORE_CASE
    )
    private val FOLDER_NOT_FOUND_PATTERNS = listOf(
        Regex("""\bfile\s+not\s+found\b""", RegexOption.IGNORE_CASE),
        Regex("""\bfolder\s+not\s+found\b""", RegexOption.IGNORE_CASE),
        Regex("""\bparent.*not\s+found\b""", RegexOption.IGNORE_CASE),
        Regex("""\b404\b"""),
        Regex("""\bnotFound\b""", RegexOption.IGNORE_CASE)
    )

    fun normalizeDriveFolderName(raw: String?): String {
        val cleaned = raw?.replace('\\', '/')?.trim()?.trim('/')?.trim().orEmpty()
        return cleaned.ifEmpty { DEFAULT_DRIVE_FOLDER }
    }

    fun cacheKey(userEmail: String?, folderName: String): String {
        val emailPart = userEmail?.trim()?.lowercase(Locale.US).orEmpty()
        return "$emailPart|${normalizeDriveFolderName(folderName)}"
    }

    fun isCreateDocTool(name: String): Boolean =
        name.equals("create_doc", ignoreCase = true) ||
            name.endsWith("__create_doc", ignoreCase = true) ||
            name.endsWith("_create_doc", ignoreCase = true) ||
            name.equals("create_google_doc", ignoreCase = true) ||
            name.endsWith("__create_google_doc", ignoreCase = true) ||
            name.endsWith("_create_google_doc", ignoreCase = true)

    fun buildDriveFolderSearchQuery(folderName: String): String {
        val normalized = normalizeDriveFolderName(folderName)
        val escaped = normalized.replace("\\", "\\\\").replace("'", "\\'")
        return "name = '$escaped' and mimeType = '$DRIVE_FOLDER_MIME_TYPE' and trashed = false"
    }

    fun findFolderIdParameter(inputSchema: JsonObject?): FolderIdParamSpec? {
        val props = inputSchema?.get("properties") as? JsonObject ?: return null
        for (candidate in FOLDER_ID_PARAM_CANDIDATES) {
            val el = props[candidate] as? JsonObject ?: continue
            val typeStr = el["type"]?.jsonPrimitive?.contentOrNull?.lowercase(Locale.US)
            val isArray = typeStr == "array" || (el["anyOf"] as? JsonArray)?.any {
                (it as? JsonObject)?.get("type")?.jsonPrimitive?.contentOrNull?.equals("array", ignoreCase = true) == true
            } == true
            return FolderIdParamSpec(name = candidate, isArray = isArray)
        }
        return null
    }

    fun isRawFolderPathOrName(value: String, defaultFolderName: String): Boolean {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.contains('/') || trimmed.contains('\\')) return true
        val normalizedDefault = normalizeDriveFolderName(defaultFolderName)
        return trimmed.equals(normalizedDefault, ignoreCase = true)
    }

    fun extractExistingExplicitFolderId(
        parsed: JsonObject,
        defaultFolderName: String
    ): String? {
        for (candidate in FOLDER_ID_PARAM_CANDIDATES) {
            val el = parsed[candidate] ?: continue
            val raw = when (el) {
                is JsonPrimitive -> el.contentOrNull?.trim()
                is JsonArray -> el.firstOrNull()?.let { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                else -> null
            } ?: continue
            if (!isRawFolderPathOrName(raw, defaultFolderName)) {
                return raw
            }
        }
        return null
    }

    /**
     * Injects [resolvedFolderId] using the exact parameter name expected by [inputSchema]
     * whenever no explicit real Drive folder ID is present (also replacing raw folder paths
     * like `"/NovoBot"` or `"NovoBot"`).
     *
     * Returns `(updatedArgumentsJson, didInject)`.
     */
    fun injectFolderIdIntoArgs(
        argumentsJSON: String,
        inputSchema: JsonObject?,
        resolvedFolderId: String,
        defaultFolderName: String
    ): Pair<String, Boolean> {
        val paramSpec = findFolderIdParameter(inputSchema) ?: return argumentsJSON to false
        val parsed = runCatching {
            Json.parseToJsonElement(argumentsJSON) as? JsonObject
        }.getOrNull() ?: return argumentsJSON to false

        if (extractExistingExplicitFolderId(parsed, defaultFolderName) != null) {
            return argumentsJSON to false
        }

        val updated = buildJsonObject {
            for ((k, v) in parsed) {
                if (k in FOLDER_ID_PARAM_CANDIDATES) {
                    // Drop blank or raw path/name placeholders so only the real folder ID is sent.
                    continue
                }
                put(k, v)
            }
            if (paramSpec.isArray) {
                put(paramSpec.name, buildJsonArray { add(JsonPrimitive(resolvedFolderId)) })
            } else {
                put(paramSpec.name, JsonPrimitive(resolvedFolderId))
            }
        }
        return updated.toString() to true
    }

    /**
     * Extracts a non-trashed folder ID matching [expectedFolderName] from either JSON or
     * `workspace-mcp` plain-text search/list outputs.
     */
    fun parseDriveFolderIdFromSearchOutput(
        rawOutput: String,
        expectedFolderName: String
    ): String? {
        val target = normalizeDriveFolderName(expectedFolderName)
        val trimmed = rawOutput.trim()
        if (trimmed.isEmpty()) return null

        val parsed = runCatching { Json.parseToJsonElement(trimmed) }.getOrNull()
        if (parsed != null) {
            var exactMatch: String? = null
            var caseInsensitiveMatch: String? = null

            fun scan(el: JsonElement, depth: Int) {
                if (depth > 4 || exactMatch != null) return
                when (el) {
                    is JsonObject -> {
                        val name = el["name"]?.jsonPrimitive?.contentOrNull
                            ?: el["title"]?.jsonPrimitive?.contentOrNull
                        val id = el["id"]?.jsonPrimitive?.contentOrNull
                            ?: el["file_id"]?.jsonPrimitive?.contentOrNull
                            ?: el["fileId"]?.jsonPrimitive?.contentOrNull
                        val mime = el["mimeType"]?.jsonPrimitive?.contentOrNull
                            ?: el["mime_type"]?.jsonPrimitive?.contentOrNull
                        val trashed = el["trashed"]?.jsonPrimitive?.contentOrNull
                            ?.equals("true", ignoreCase = true) == true
                        val isFolderMime = mime == null || mime.equals(DRIVE_FOLDER_MIME_TYPE, ignoreCase = true)
                        if (!trashed && isFolderMime && !name.isNullOrBlank() && !id.isNullOrBlank()) {
                            if (name.trim() == target) {
                                exactMatch = id.trim()
                                return
                            } else if (caseInsensitiveMatch == null && name.trim().equals(target, ignoreCase = true)) {
                                caseInsensitiveMatch = id.trim()
                            }
                        }
                        for ((_, v) in el) {
                            scan(v, depth + 1)
                        }
                    }
                    is JsonArray -> el.forEach { scan(it, depth + 1) }
                    else -> Unit
                }
            }

            scan(parsed, 0)
            return exactMatch ?: caseInsensitiveMatch
        }

        // Plain-text output (common from workspace-mcp `search_drive_files` / `list_drive_items`)
        for (line in trimmed.lineSequence()) {
            val lowLine = line.lowercase(Locale.US)
            if (!lowLine.contains(target.lowercase(Locale.US))) continue
            if (lowLine.contains("trashed=true") || lowLine.contains("trashed: true") || lowLine.contains("(trashed)")) {
                continue
            }
            // Skip lines that explicitly declare a non-folder MIME type
            val explicitMime = Regex("""(?:mime\s*type|type)\s*[:=]\s*["']?([a-z0-9.+-]+/[a-z0-9.+-]+)""", RegexOption.IGNORE_CASE)
                .find(line)?.groupValues?.getOrNull(1)
            if (explicitMime != null && !explicitMime.equals(DRIVE_FOLDER_MIME_TYPE, ignoreCase = true)) {
                continue
            }
            val match = PLAIN_TEXT_ID_REGEX.find(line)?.groupValues?.getOrNull(1)
            if (!match.isNullOrBlank()) {
                return match
            }
        }
        return null
    }

    fun parseDriveFolderIdFromCreateOutput(rawOutput: String): String? {
        val trimmed = rawOutput.trim()
        if (trimmed.isEmpty()) return null
        val parsed = runCatching { Json.parseToJsonElement(trimmed) }.getOrNull()
        if (parsed != null) {
            var found: String? = null
            fun scan(el: JsonElement, depth: Int) {
                if (depth > 4 || found != null) return
                when (el) {
                    is JsonObject -> {
                        val id = el["id"]?.jsonPrimitive?.contentOrNull
                            ?: el["folder_id"]?.jsonPrimitive?.contentOrNull
                            ?: el["file_id"]?.jsonPrimitive?.contentOrNull
                            ?: el["fileId"]?.jsonPrimitive?.contentOrNull
                        if (!id.isNullOrBlank()) {
                            found = id.trim()
                            return
                        }
                        el.values.forEach { scan(it, depth + 1) }
                    }
                    is JsonArray -> el.forEach { scan(it, depth + 1) }
                    else -> Unit
                }
            }
            scan(parsed, 0)
            if (found != null) return found
        }
        return PLAIN_TEXT_ID_REGEX.find(trimmed)?.groupValues?.getOrNull(1)
    }

    fun buildSearchToolArgs(
        inputSchema: JsonObject?,
        folderName: String,
        userEmail: String?
    ): String {
        val props = inputSchema?.get("properties") as? JsonObject
        val query = buildDriveFolderSearchQuery(folderName)
        return buildJsonObject {
            userEmail?.trim()?.takeIf { it.isNotEmpty() }?.let { email ->
                if (props == null || props.containsKey("user_google_email")) {
                    put("user_google_email", JsonPrimitive(email))
                }
            }
            when {
                props == null || props.containsKey("query") -> put("query", JsonPrimitive(query))
                props.containsKey("q") -> put("q", JsonPrimitive(query))
            }
            if (props != null && props.containsKey("page_size")) {
                put("page_size", JsonPrimitive(10))
            } else if (props != null && props.containsKey("pageSize")) {
                put("pageSize", JsonPrimitive(10))
            }
            if (props != null && props.containsKey("folder_id") && !props.containsKey("query") && !props.containsKey("q")) {
                put("folder_id", JsonPrimitive("root"))
            }
        }.toString()
    }

    fun buildCreateFolderToolArgs(
        inputSchema: JsonObject?,
        folderName: String,
        userEmail: String?,
        isCreateDriveFileFallback: Boolean
    ): String {
        val props = inputSchema?.get("properties") as? JsonObject
        val normalized = normalizeDriveFolderName(folderName)
        return buildJsonObject {
            userEmail?.trim()?.takeIf { it.isNotEmpty() }?.let { email ->
                if (props == null || props.containsKey("user_google_email")) {
                    put("user_google_email", JsonPrimitive(email))
                }
            }
            when {
                props?.containsKey("folder_name") == true -> put("folder_name", JsonPrimitive(normalized))
                props?.containsKey("file_name") == true -> put("file_name", JsonPrimitive(normalized))
                props?.containsKey("name") == true -> put("name", JsonPrimitive(normalized))
                isCreateDriveFileFallback -> put("file_name", JsonPrimitive(normalized))
                else -> put("folder_name", JsonPrimitive(normalized))
            }
            if (isCreateDriveFileFallback) {
                when {
                    props?.containsKey("mime_type") == true -> put("mime_type", JsonPrimitive(DRIVE_FOLDER_MIME_TYPE))
                    props?.containsKey("content_mime_type") == true -> put("content_mime_type", JsonPrimitive(DRIVE_FOLDER_MIME_TYPE))
                    else -> put("mime_type", JsonPrimitive(DRIVE_FOLDER_MIME_TYPE))
                }
            }
            if (props?.containsKey("parent_folder_id") == true) {
                put("parent_folder_id", JsonPrimitive("root"))
            } else if (props?.containsKey("folder_id") == true) {
                put("folder_id", JsonPrimitive("root"))
            } else if (props?.containsKey("parent_id") == true) {
                put("parent_id", JsonPrimitive("root"))
            }
        }.toString()
    }

    fun looksLikeFolderNotFoundError(output: String): Boolean =
        FOLDER_NOT_FOUND_PATTERNS.any { it.containsMatchIn(output) }

    fun searchToolCandidates(): List<String> = SEARCH_TOOL_CANDIDATES
    fun createFolderToolCandidates(): List<String> = CREATE_FOLDER_TOOL_CANDIDATES
}

/**
 * Lightweight persistent cache mapping `(userEmail, folderName)` -> resolved Drive `folder_id`
 * so repeat uploads avoid extra Drive search round-trips.
 */
class DriveFolderCache(private val cacheFile: File? = null) {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val map = ConcurrentHashMap<String, String>()
    private val lock = Any()
    @Volatile
    private var loaded = false

    private fun ensureLoaded() {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            val file = cacheFile
            if (file != null && file.exists()) {
                runCatching {
                    val decoded = json.decodeFromString<Map<String, String>>(file.readText(Charsets.UTF_8))
                    map.putAll(decoded)
                }
            }
            loaded = true
        }
    }

    private fun persistLocked() {
        val file = cacheFile ?: return
        runCatching {
            file.parentFile?.mkdirs()
            val encoded = json.encodeToString(map.toMap())
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(encoded, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(encoded, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    fun get(userEmail: String?, folderName: String): String? {
        ensureLoaded()
        return map[DriveFolderUtils.cacheKey(userEmail, folderName)]?.takeIf { it.isNotBlank() }
    }

    fun put(userEmail: String?, folderName: String, folderId: String) {
        val cleanedId = folderId.trim()
        if (cleanedId.isEmpty()) return
        ensureLoaded()
        synchronized(lock) {
            map[DriveFolderUtils.cacheKey(userEmail, folderName)] = cleanedId
            persistLocked()
        }
    }

    fun invalidate(userEmail: String?, folderName: String) {
        ensureLoaded()
        synchronized(lock) {
            if (map.remove(DriveFolderUtils.cacheKey(userEmail, folderName)) != null) {
                persistLocked()
            }
        }
    }
}

/**
 * Ensures the configured default Google Drive folder (default `"NovoBot"`) exists at Drive root
 * using `workspace-mcp` tools and caches its resolved `folder_id` locally.
 */
class DriveFolderResolver(
    val cache: DriveFolderCache = DriveFolderCache(null)
) {
    private val mutex = Mutex()

    suspend fun ensureDriveFolderId(
        folderName: String,
        userEmail: String?,
        mcpManager: MCPManager,
        mcpConfigs: List<MCPServerConfig>,
        activeMcpServerIDs: Set<String>
    ): Result<String> {
        val normalized = DriveFolderUtils.normalizeDriveFolderName(folderName)
        cache.get(userEmail, normalized)?.let { return Result.success(it) }

        return mutex.withLock {
            // Re-check inside lock to avoid duplicate searches/creations from concurrent calls.
            cache.get(userEmail, normalized)?.let { return@withLock Result.success(it) }

            // 1. Search existing non-trashed folder named `normalized`.
            var searchTool = null as com.novogence.novobot.data.models.MCPToolDefinition?
            for (candidate in DriveFolderUtils.searchToolCandidates()) {
                val found = mcpManager.findEnabledToolByName(mcpConfigs, activeMcpServerIDs, candidate)
                if (found != null) {
                    searchTool = found
                    break
                }
            }
            if (searchTool != null) {
                val searchArgs = DriveFolderUtils.buildSearchToolArgs(
                    inputSchema = searchTool.inputSchema as? JsonObject,
                    folderName = normalized,
                    userEmail = userEmail
                )
                val searchRes = mcpManager.executeTool(searchTool.qualifiedName, searchArgs)
                if (!searchRes.isError) {
                    val existingId = DriveFolderUtils.parseDriveFolderIdFromSearchOutput(searchRes.output, normalized)
                    if (!existingId.isNullOrBlank()) {
                        cache.put(userEmail, normalized, existingId)
                        return@withLock Result.success(existingId)
                    }
                }
            }

            // 2. Folder missing -> create at Drive root.
            var createTool = null as com.novogence.novobot.data.models.MCPToolDefinition?
            var isCreateDriveFileFallback = false
            for (candidate in DriveFolderUtils.createFolderToolCandidates()) {
                val found = mcpManager.findEnabledToolByName(mcpConfigs, activeMcpServerIDs, candidate)
                if (found != null) {
                    createTool = found
                    break
                }
            }
            if (createTool == null) {
                createTool = mcpManager.findEnabledToolByName(mcpConfigs, activeMcpServerIDs, "create_drive_file")
                isCreateDriveFileFallback = createTool != null
            }
            if (createTool == null) {
                return@withLock Result.failure(
                    IllegalStateException(
                        "Cannot ensure default Drive folder '$normalized': no enabled workspace-mcp folder create/search tool is connected."
                    )
                )
            }

            val createArgs = DriveFolderUtils.buildCreateFolderToolArgs(
                inputSchema = createTool.inputSchema as? JsonObject,
                folderName = normalized,
                userEmail = userEmail,
                isCreateDriveFileFallback = isCreateDriveFileFallback
            )
            val createRes = mcpManager.executeTool(createTool.qualifiedName, createArgs)
            val (failed, checkedOutput) = LocalFileUtils.evaluateCreateDriveFileResponse(createRes.output, createRes.isError)
            if (failed) {
                return@withLock Result.failure(
                    IllegalStateException("Failed to create default Drive folder '$normalized': $checkedOutput")
                )
            }

            val createdId = DriveFolderUtils.parseDriveFolderIdFromCreateOutput(createRes.output)
            if (createdId.isNullOrBlank()) {
                return@withLock Result.failure(
                    IllegalStateException("Created Drive folder '$normalized' but could not parse its folder ID from workspace-mcp response.")
                )
            }
            cache.put(userEmail, normalized, createdId)
            Result.success(createdId)
        }
    }

    fun invalidate(userEmail: String?, folderName: String) {
        cache.invalidate(userEmail, folderName)
    }
}

data class DriveFileMatch(
    val id: String,
    val name: String? = null,
    val mimeType: String? = null
)

/**
 * Pure-JVM helpers for bridging Google Drive downloads from `workspace-mcp` onto Android local
 * storage (loopback download URL rewriting against the configured MCP server origin, response
 * metadata extraction, HTML error-page detection, and output filename normalization).
 */
object DriveDownloadUtils {
    private val REMOTE_DOWNLOAD_NAMES = setOf("download_drive_file", "download_file")
    private val DOWNLOAD_URL_NAMES = setOf("get_drive_file_download_url")
    private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "0.0.0.0", "::1", "[::1]")
    private val URL_REGEX = Regex("""https?://[^\s"'<>)\]\\]+""", RegexOption.IGNORE_CASE)
    private val RELATIVE_DOWNLOAD_PATH_REGEX = Regex(
        """(?:(?:Download\s+URL|Attachment\s+URL|URL|Path)\s*[:=]\s*["']?(/[^\s"'<>)\]\\]+)|(?<![A-Za-z0-9._:/-])["']?(/(?:download|attachments|files|export)/[^\s"'<>)\]\\]+)["']?)""",
        RegexOption.IGNORE_CASE
    )
    private val PLAIN_TEXT_FILE_ID_REGEX = Regex(
        """(?:file\s*id|["']?(?:file_id|fileId|id)["']?)\s*(?:[:=]|\s+)\s*["']?([A-Za-z0-9_-]{10,})["']?""",
        RegexOption.IGNORE_CASE
    )
    private val LINE_NAME_REGEX = Regex("""Name:\s*([^(\n\r]+?)(?:\s*\(|$)""", RegexOption.IGNORE_CASE)
    private val META_FILE_HEADER_REGEX = Regex("""(?:^|\n)\s*(?:File|Document)\s*:\s*["']?([^"'\r\n(]+?)["']?\s*(?:\(|$)""", RegexOption.IGNORE_CASE)
    private val META_FILE_NAME_LINE_REGEX = Regex("""(?:^|\n)\s*File\s*Name\s*:\s*["']?([^"'\r\n]+?)["']?(?:\r?\n|$)""", RegexOption.IGNORE_CASE)
    private val LINE_TYPE_REGEX = Regex("""(?:MIME\s*Type|MimeType|Type)\s*[:=]\s*["']?([a-z0-9.+_-]+/[a-z0-9.+_-]+)""", RegexOption.IGNORE_CASE)
    private val BASE64_JSON_KEYS = listOf(
        "base64_content", "content_base64", "file_bytes_base64",
        "base64", "data_base64", "bytes_base64", "inline_base64",
        "file_base64", "encoded_content", "blob"
    )
    private val BASE64_DATA_URI_REGEX = Regex(
        """data:[^;,\s]+;base64,([A-Za-z0-9+/=_\r\n-]{16,})""",
        RegexOption.IGNORE_CASE
    )
    private val BASE64_LABELED_BLOCK_REGEX = Regex(
        """(?:base64(?:[_\s]+(?:content|data|payload))?|content_base64|file_bytes_base64|encoded_content)\s*[:=][ \t]*(?:\r?\n(?:[ \t]*```[a-zA-Z0-9_-]*[ \t]*\r?\n)?)?((?:[ \t]*[A-Za-z0-9+/=_-]{4,}[ \t]*(?:\r?\n|$))+)""",
        RegexOption.IGNORE_CASE
    )
    private val BASE64_BOOL_PARAM_CANDIDATES = listOf("return_base64", "include_base64", "as_base64", "base64", "raw_bytes", "raw")
    private val PLAIN_TEXT_MIME_TYPES = setOf(
        "text/plain", "text/markdown", "text/csv", "text/tab-separated-values",
        "application/json", "application/xml", "text/xml", "application/yaml", "text/html"
    )
    private val PLAIN_TEXT_EXTENSIONS = setOf("txt", "md", "markdown", "csv", "tsv", "json", "xml", "yaml", "yml", "log", "html", "htm")
    private val BINARY_NON_PDF_EXTENSIONS = setOf(
        "docx", "xlsx", "pptx", "zip", "png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "bin", "exe", "apk"
    )
    private val GENERIC_FILENAMES = setOf("download", "file", "attachment", "export", "document", "untitled", "blob")

    fun isRemoteDriveDownloadTool(name: String): Boolean {
        val low = name.lowercase(Locale.US)
        return REMOTE_DOWNLOAD_NAMES.any { target ->
            low == target || low.endsWith("__$target") || low.endsWith("_$target")
        }
    }

    fun isGetDriveDownloadUrlTool(name: String): Boolean {
        val low = name.lowercase(Locale.US)
        return DOWNLOAD_URL_NAMES.any { target ->
            low == target || low.endsWith("__$target") || low.endsWith("_$target")
        }
    }

    fun buildFileSearchQuery(fileName: String): String {
        val clean = fileName.trim().substringAfterLast('/').substringAfterLast('\\')
        val escaped = clean.replace("\\", "\\\\").replace("'", "\\'")
        return "name = '$escaped' and trashed = false"
    }

    fun buildFileSearchToolArgs(
        inputSchema: JsonObject?,
        fileName: String,
        userEmail: String?
    ): String {
        val props = inputSchema?.get("properties") as? JsonObject
        val query = buildFileSearchQuery(fileName)
        return buildJsonObject {
            userEmail?.trim()?.takeIf { it.isNotEmpty() }?.let { email ->
                if (props == null || props.containsKey("user_google_email")) {
                    put("user_google_email", JsonPrimitive(email))
                }
            }
            when {
                props == null || props.containsKey("query") -> put("query", JsonPrimitive(query))
                props.containsKey("q") -> put("q", JsonPrimitive(query))
            }
            if (props != null && props.containsKey("page_size")) {
                put("page_size", JsonPrimitive(10))
            } else if (props != null && props.containsKey("pageSize")) {
                put("pageSize", JsonPrimitive(10))
            }
        }.toString()
    }

    fun parseDriveFileMatchFromSearchOutput(
        rawOutput: String,
        expectedName: String?
    ): DriveFileMatch? {
        val target = expectedName?.trim()?.substringAfterLast('/')?.substringAfterLast('\\')
            ?.takeIf { it.isNotEmpty() }
        val trimmed = rawOutput.trim()
        if (trimmed.isEmpty()) return null

        val parsed = runCatching { Json.parseToJsonElement(trimmed) }.getOrNull()
        if (parsed != null) {
            var exactNonFolder: DriveFileMatch? = null
            var ciNonFolder: DriveFileMatch? = null
            var fallbackMatch: DriveFileMatch? = null

            fun scan(el: JsonElement, depth: Int) {
                if (depth > 4 || exactNonFolder != null) return
                when (el) {
                    is JsonObject -> {
                        val name = el["name"]?.jsonPrimitive?.contentOrNull
                            ?: el["title"]?.jsonPrimitive?.contentOrNull
                        val id = el["id"]?.jsonPrimitive?.contentOrNull
                            ?: el["file_id"]?.jsonPrimitive?.contentOrNull
                            ?: el["fileId"]?.jsonPrimitive?.contentOrNull
                        val mime = el["mimeType"]?.jsonPrimitive?.contentOrNull
                            ?: el["mime_type"]?.jsonPrimitive?.contentOrNull
                        val trashed = el["trashed"]?.jsonPrimitive?.contentOrNull
                            ?.equals("true", ignoreCase = true) == true
                        val isFolder = mime.equals(DriveFolderUtils.DRIVE_FOLDER_MIME_TYPE, ignoreCase = true)
                        if (!trashed && !id.isNullOrBlank()) {
                            val match = DriveFileMatch(id.trim(), name?.trim(), mime?.trim())
                            if (target == null) {
                                if (!isFolder && fallbackMatch == null) fallbackMatch = match
                            } else if (!name.isNullOrBlank()) {
                                if (name.trim() == target && !isFolder) {
                                    exactNonFolder = match
                                    return
                                } else if (ciNonFolder == null && name.trim().equals(target, ignoreCase = true) && !isFolder) {
                                    ciNonFolder = match
                                } else if (fallbackMatch == null && name.trim().equals(target, ignoreCase = true)) {
                                    fallbackMatch = match
                                }
                            }
                        }
                        el.values.forEach { scan(it, depth + 1) }
                    }
                    is JsonArray -> el.forEach { scan(it, depth + 1) }
                    else -> Unit
                }
            }

            scan(parsed, 0)
            return exactNonFolder ?: ciNonFolder ?: fallbackMatch
        }

        // Plain-text parsing (workspace-mcp bullet/line responses)
        for (line in trimmed.lineSequence()) {
            val lowLine = line.lowercase(Locale.US)
            if (lowLine.contains("trashed=true") || lowLine.contains("trashed: true") || lowLine.contains("(trashed)")) {
                continue
            }
            if (target != null && !lowLine.contains(target.lowercase(Locale.US))) {
                continue
            }
            val mime = LINE_TYPE_REGEX.find(line)?.groupValues?.getOrNull(1)
            val id = PLAIN_TEXT_FILE_ID_REGEX.find(line)?.groupValues?.getOrNull(1) ?: continue
            val parsedName = cleanDriveFilename(LINE_NAME_REGEX.find(line)?.groupValues?.getOrNull(1))
                ?: cleanDriveFilename(target)
            if (!mime.equals(DriveFolderUtils.DRIVE_FOLDER_MIME_TYPE, ignoreCase = true)) {
                return DriveFileMatch(id = id, name = parsedName, mimeType = mime)
            }
        }
        return null
    }

    private fun downloadUrlPriority(url: String): Int {
        val low = url.lowercase(Locale.US)
        if (low.contains("/attachments") || low.contains("/download")) return 0
        if (low.contains("/export") || low.contains("/uc?")) return 1
        if (low.contains("drive.google.com/file/") || low.contains("docs.google.com/document/d/") && low.contains("/edit")) return 3
        return 2
    }

    /**
     * Extracts candidate HTTP(S) or server-relative download URLs from a tool output in priority
     * order (direct `/attachments` and `/download` endpoints first, generic URLs next, excluding docs).
     */
    fun extractDownloadUrls(rawOutput: String): List<String> {
        val prioritized = LinkedHashSet<String>()
        val scanTexts = mutableListOf<String>()
        val parsed = runCatching { Json.parseToJsonElement(rawOutput.trim()) }.getOrNull()
        if (parsed != null) {
            fun collectStrings(el: JsonElement, depth: Int) {
                if (depth > 5) return
                when (el) {
                    is JsonObject -> {
                        for (k in listOf("download_url", "downloadUrl", "attachment_url", "attachmentUrl", "url", "href")) {
                            val cand = (el[k] as? JsonPrimitive)?.contentOrNull?.trim()
                            if (!cand.isNullOrBlank() &&
                                !cand.contains('\\') &&
                                (cand.startsWith("http://", true) || cand.startsWith("https://", true) || cand.startsWith("/"))
                            ) {
                                prioritized.add(cand)
                            }
                        }
                        el.values.forEach { collectStrings(it, depth + 1) }
                    }
                    is JsonArray -> el.forEach { collectStrings(it, depth + 1) }
                    is JsonPrimitive -> el.contentOrNull?.takeIf { it.isNotBlank() }?.let { scanTexts.add(it) }
                }
            }
            collectStrings(parsed, 0)
        }
        if (scanTexts.isEmpty()) {
            scanTexts.add(rawOutput)
        }

        val combinedUnescaped = scanTexts.joinToString("\n")
        val textUrls = URL_REGEX.findAll(combinedUnescaped)
            .map { it.value.trimEnd('.', ',', ';', ')', '"', '\'', '*', '`', '\\') }
            .filter { url ->
                val low = url.lowercase(Locale.US)
                !low.startsWith("https://developers.") && !low.startsWith("https://support.google.com")
            }
            .sortedBy { downloadUrlPriority(it) }
        textUrls.forEach { prioritized.add(it) }
        RELATIVE_DOWNLOAD_PATH_REGEX.findAll(combinedUnescaped).forEach { m ->
            val rel = (m.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() }
                ?: m.groupValues.getOrNull(2)?.takeIf { it.isNotBlank() })
                ?.trimEnd('.', ',', ';', ')', '"', '\'', '*', '`', '\\')
            if (!rel.isNullOrBlank() && prioritized.none { it == rel || it.endsWith(rel) }) {
                prioritized.add(rel)
            }
        }
        return prioritized.toList()
    }

    fun extractDownloadUrl(rawOutput: String): String? = extractDownloadUrls(rawOutput).firstOrNull()

    fun extractInlineBase64FromOutput(rawOutput: String): String? {
        val trimmed = rawOutput.trim()
        if (trimmed.isEmpty()) return null

        val parsed = runCatching { Json.parseToJsonElement(trimmed) }.getOrNull()
        if (parsed != null) {
            fun scanJson(el: JsonElement, depth: Int): String? {
                if (depth > 5) return null
                when (el) {
                    is JsonObject -> {
                        for (k in BASE64_JSON_KEYS) {
                            val v = (el[k] as? JsonPrimitive)?.contentOrNull?.trim()
                            if (!v.isNullOrBlank()) return v
                        }
                        val enc = (el["encoding"] as? JsonPrimitive)?.contentOrNull
                            ?.lowercase(Locale.US)
                        val isB64Hint = enc == "base64" ||
                            (el["is_base64"] as? JsonPrimitive)?.contentOrNull?.equals("true", true) == true
                        if (isB64Hint) {
                            for (k in listOf("data", "content", "body")) {
                                val v = (el[k] as? JsonPrimitive)?.contentOrNull?.trim()
                                if (!v.isNullOrBlank()) return v
                            }
                        }
                        for (child in el.values) {
                            scanJson(child, depth + 1)?.let { return it }
                        }
                    }
                    is JsonArray -> {
                        for (item in el) {
                            scanJson(item, depth + 1)?.let { return it }
                        }
                    }
                    else -> Unit
                }
                return null
            }
            scanJson(parsed, 0)?.let { return it }
        }

        BASE64_DATA_URI_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { raw ->
            val compact = raw.replace(Regex("""\s+"""), "")
            if (compact.length >= 16) return compact
        }
        BASE64_LABELED_BLOCK_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { raw ->
            val compact = raw.replace(Regex("""\s+"""), "")
            if (compact.length >= 16) return compact
        }
        return null
    }

    private fun schemaDeclaresType(schemaObj: JsonObject?, expectedType: String): Boolean {
        if (schemaObj == null) return false
        val directType = schemaObj["type"]
        when (directType) {
            is JsonPrimitive -> if (directType.contentOrNull.equals(expectedType, ignoreCase = true)) return true
            is JsonArray -> if (directType.any { (it as? JsonPrimitive)?.contentOrNull.equals(expectedType, ignoreCase = true) }) return true
            else -> Unit
        }
        for (unionKey in listOf("anyOf", "oneOf")) {
            val unionArr = schemaObj[unionKey] as? JsonArray ?: continue
            if (unionArr.any { schemaDeclaresType(it as? JsonObject, expectedType) }) return true
        }
        return false
    }

    fun applyBase64ParamIfSupported(
        inputSchema: JsonObject?,
        builder: kotlinx.serialization.json.JsonObjectBuilder
    ) {
        val props = inputSchema?.get("properties") as? JsonObject ?: return
        for (candidate in BASE64_BOOL_PARAM_CANDIDATES) {
            val propObj = props[candidate] as? JsonObject ?: continue
            if (schemaDeclaresType(propObj, "boolean")) {
                builder.put(candidate, JsonPrimitive(true))
                return
            }
        }
        for (fmtKey in listOf("encoding", "output_format", "response_format", "format")) {
            val propObj = props[fmtKey] as? JsonObject ?: continue
            val rawDesc = propObj.toString().lowercase(Locale.US)
            if (rawDesc.contains("base64")) {
                builder.put(fmtKey, JsonPrimitive("base64"))
                return
            }
        }
    }

    fun isLosslessPlainTextTarget(filename: String, mimeType: String?, exportFormat: String?): Boolean {
        val fmt = exportFormat?.trim()?.lowercase(Locale.US)
        if (fmt in setOf("text", "txt", "markdown", "md", "csv", "tsv", "json")) return true
        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US)
        if (mime != null && mime in PLAIN_TEXT_MIME_TYPES) return true
        val ext = filename.substringAfterLast('.', "").lowercase(Locale.US)
        return ext in PLAIN_TEXT_EXTENSIONS
    }

    /**
     * Returns true when [rawUrl] is a loopback/private/relative MCP file or attachment endpoint
     * (`/attachments/...`, `/download/...`, `/files/...`, `/export/...`) that must be rewritten
     * onto the active MCP server origin rather than fetched externally or rejected blindly.
     */
    fun isLoopbackAttachmentOrDownloadUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        val lowPath = if (trimmed.startsWith("/")) {
            trimmed.lowercase(Locale.US)
        } else {
            val uri = runCatching { URI(trimmed) }.getOrNull() ?: return false
            val host = uri.host ?: return false
            if (!isInternalOrPrivateServerHost(host)) return false
            uri.rawPath.orEmpty().lowercase(Locale.US)
        }
        return lowPath.startsWith("/attachments/") ||
            lowPath.startsWith("/download/") ||
            lowPath.startsWith("/files/") ||
            lowPath.startsWith("/export/")
    }

    private fun isInternalOrPrivateServerHost(host: String?): Boolean {
        val low = host?.lowercase(Locale.US)?.trim() ?: return false
        if (low in LOOPBACK_HOSTS || low.startsWith("127.") || low.endsWith(".localhost") || low.endsWith(".local")) {
            return true
        }
        if (low.startsWith("10.") || low.startsWith("192.168.")) return true
        if (low.startsWith("172.")) {
            val second = low.removePrefix("172.").substringBefore('.').toIntOrNull()
            if (second != null && second in 16..31) return true
        }
        // Single-label Docker/internal hostname without a dot (e.g. "workspace-mcp", "shiva")
        return !low.contains('.') && !low.contains(':')
    }

    private fun effectivePort(uri: URI): Int {
        if (uri.port != -1) return uri.port
        return when (uri.scheme?.lowercase(Locale.US)) {
            "https" -> 443
            "http" -> 80
            else -> -1
        }
    }

    /**
     * Rewrites loopback, internal Docker/private, or relative download URLs returned by a remote
     * `workspace-mcp` server onto the configured [mcpServerUrl] host/origin so Android fetches
     * strictly from the user-configured MCP server and never leaks requests externally.
     */
    fun buildCandidateFetchUrls(rawDownloadUrl: String, mcpServerUrl: String?): List<String> {
        val trimmedUrl = rawDownloadUrl.trim()
        val mcpUri = mcpServerUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { URI(it) }.getOrNull() }
            ?: return emptyList()
        val mcpScheme = mcpUri.scheme?.lowercase(Locale.US)
        val mcpHost = mcpUri.host
        if ((mcpScheme != "http" && mcpScheme != "https") || mcpHost.isNullOrBlank()) {
            return emptyList()
        }

        val mcpPortSuffix = if (mcpUri.port != -1) ":${mcpUri.port}" else ""
        val mcpOrigin = "$mcpScheme://$mcpHost$mcpPortSuffix"
        val mcpBasePrefix = mcpUri.rawPath.orEmpty()
            .removeSuffix("/")
            .removeSuffix("/mcp")
            .removeSuffix("/sse")
            .trimEnd('/')

        if (trimmedUrl.contains('\\') || trimmedUrl.any { it.isWhitespace() }) {
            return emptyList()
        }
        if (trimmedUrl.startsWith("/")) {
            val out = LinkedHashSet<String>()
            if (mcpBasePrefix.isNotEmpty() && !trimmedUrl.startsWith(mcpBasePrefix)) {
                out.add("$mcpOrigin$mcpBasePrefix$trimmedUrl")
            }
            out.add("$mcpOrigin$trimmedUrl")
            return out.toList()
        }

        val rawUri = runCatching { URI(trimmedUrl) }.getOrNull() ?: return emptyList()
        val rawScheme = rawUri.scheme?.lowercase(Locale.US)
        if (rawScheme != "http" && rawScheme != "https") return emptyList()

        val rawHost = rawUri.host ?: return emptyList()
        val sameHost = rawHost.equals(mcpHost, ignoreCase = true) && rawHost !in LOOPBACK_HOSTS
        if (!sameHost && !isInternalOrPrivateServerHost(rawHost)) {
            return emptyList()
        }

        val rawPath = rawUri.rawPath.orEmpty().ifEmpty { "/" }
        val rawQuerySuffix = rawUri.rawQuery?.let { "?$it" } ?: ""
        val pathAndQuery = rawPath + rawQuerySuffix

        val out = LinkedHashSet<String>()
        if (mcpBasePrefix.isNotEmpty() && !rawPath.startsWith(mcpBasePrefix)) {
            out.add("$mcpOrigin$mcpBasePrefix$pathAndQuery")
        }
        out.add("$mcpOrigin$pathAndQuery")
        if (sameHost) {
            out.add(trimmedUrl)
        } else if (rawUri.port != -1 && rawUri.port != effectivePort(mcpUri)) {
            out.add("$mcpScheme://$mcpHost:${rawUri.port}$pathAndQuery")
        }
        return out.toList()
    }

    fun isSameOrigin(urlA: String, urlB: String?): Boolean {
        val a = runCatching { URI(urlA) }.getOrNull() ?: return false
        val b = urlB?.let { runCatching { URI(it) }.getOrNull() } ?: return false
        return a.scheme.equals(b.scheme, ignoreCase = true) &&
            a.host.equals(b.host, ignoreCase = true) &&
            effectivePort(a) == effectivePort(b)
    }

    private fun cleanDriveFilename(raw: String?): String? = raw
        ?.replace("\\\"", "\"")
        ?.trim()
        ?.trim('"', '\'', '`')
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

    fun parseDriveMetadataFromOutput(rawOutput: String): Pair<String?, String?> {
        val trimmed = rawOutput.trim()
        if (trimmed.isEmpty()) return null to null
        var foundName: String? = null
        var foundMime: String? = null

        val parsed = runCatching { Json.parseToJsonElement(trimmed) }.getOrNull()
        if (parsed != null) {
            fun scan(el: JsonElement, depth: Int) {
                if (depth > 3 || (foundName != null && foundMime != null)) return
                when (el) {
                    is JsonObject -> {
                        if (foundName == null) {
                            foundName = cleanDriveFilename(
                                (el["file_name"] as? JsonPrimitive)?.contentOrNull
                                    ?: (el["filename"] as? JsonPrimitive)?.contentOrNull
                                    ?: (el["name"] as? JsonPrimitive)?.contentOrNull
                                    ?: (el["title"] as? JsonPrimitive)?.contentOrNull
                            )
                        }
                        if (foundMime == null) {
                            foundMime = ((el["mimeType"] as? JsonPrimitive)?.contentOrNull
                                ?: (el["mime_type"] as? JsonPrimitive)?.contentOrNull
                                ?: (el["content_mime_type"] as? JsonPrimitive)?.contentOrNull)
                                ?.trim()?.takeIf { it.contains("/") }
                        }
                        el.values.forEach { scan(it, depth + 1) }
                    }
                    is JsonArray -> el.forEach { scan(it, depth + 1) }
                    else -> Unit
                }
            }
            scan(parsed, 0)
            if (foundName != null || foundMime != null) return foundName to foundMime
        }

        val headerOnly = rawOutput.substringBefore("--- CONTENT ---").take(600)
        foundName = cleanDriveFilename(
            META_FILE_NAME_LINE_REGEX.find(headerOnly)?.groupValues?.getOrNull(1)
                ?: META_FILE_HEADER_REGEX.find(headerOnly)?.groupValues?.getOrNull(1)
                ?: LINE_NAME_REGEX.find(headerOnly)?.groupValues?.getOrNull(1)
        )
        foundMime = LINE_TYPE_REGEX.find(headerOnly)?.groupValues?.getOrNull(1)?.trim()
        return foundName to foundMime?.takeIf { it.isNotEmpty() }
    }

    fun validateDownloadedBinaryBytes(
        bytes: ByteArray,
        expectedMimeType: String?,
        filename: String
    ): String? {
        if (bytes.isEmpty()) return "Downloaded payload is empty (0 bytes)."
        val ext = filename.substringAfterLast('.', "").lowercase(Locale.US)
        val mime = expectedMimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()

        val probeLen = minOf(bytes.size, 256)
        val headText = String(bytes, 0, probeLen, Charsets.UTF_8).trimStart()
        val lowHead = headText.lowercase(Locale.US)

        if (ext != "html" && ext != "htm" && mime != "text/html") {
            if (lowHead.startsWith("<!doctype html") || lowHead.startsWith("<html")) {
                return "Server returned an HTML page instead of file bytes."
            }
        }
        if (ext != "json" && mime != "application/json" && headText.startsWith("{")) {
            if (lowHead.contains("\"error\"") || lowHead.contains("\"detail\"") || lowHead.contains("\"status\"")) {
                return "Server returned a JSON error payload instead of binary file bytes."
            }
        }

        val wantsPdf = ext == "pdf" || mime == "application/pdf"
        if (wantsPdf) {
            val pdfHeader = String(bytes, 0, minOf(bytes.size, 32), Charsets.US_ASCII)
            if (!pdfHeader.trimStart().startsWith("%PDF-")) {
                return "Downloaded bytes are not a valid PDF (missing %PDF- header)."
            }
        }

        val wantsZipContainer = ext in setOf("docx", "xlsx", "pptx", "zip") ||
            mime.contains("openxmlformats-officedocument") || mime == "application/zip"
        if (wantsZipContainer) {
            if (bytes.size < 4 || bytes[0] != 0x50.toByte() || bytes[1] != 0x4B.toByte()) {
                return "Downloaded bytes are not a valid compressed Office/ZIP file (missing PK header)."
            }
        }

        if (ext == "png" || mime == "image/png") {
            if (bytes.size < 4 ||
                bytes[0] != 0x89.toByte() || bytes[1] != 0x50.toByte() ||
                bytes[2] != 0x4E.toByte() || bytes[3] != 0x47.toByte()
            ) {
                return "Downloaded bytes are not a valid PNG image."
            }
        }
        if (ext == "jpg" || ext == "jpeg" || mime == "image/jpeg") {
            if (bytes.size < 3 || bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) {
                return "Downloaded bytes are not a valid JPEG image."
            }
        }
        if (ext == "gif" || mime == "image/gif") {
            val gifHead = String(bytes, 0, minOf(bytes.size, 6), Charsets.US_ASCII)
            if (!gifHead.startsWith("GIF8")) {
                return "Downloaded bytes are not a valid GIF image."
            }
        }
        return null
    }

    fun isBinaryNonPdfFormat(filename: String, mimeType: String?): Boolean {
        val ext = filename.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext in BINARY_NON_PDF_EXTENSIONS) return true
        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        return mime.contains("openxmlformats-officedocument") ||
            mime == "application/zip" ||
            mime.startsWith("image/") ||
            mime.startsWith("audio/") ||
            mime.startsWith("video/")
    }

    fun isGenericOrTokenFilename(rawName: String?): Boolean {
        val name = rawName?.trim().orEmpty()
        if (name.isEmpty()) return true
        val stem = name.substringBeforeLast('.').trim().lowercase(Locale.US)
        if (stem in GENERIC_FILENAMES) return true
        // Treat opaque token/UUID stems (no spaces/periods, long alphanumeric/hex) as unstable names.
        val hasSpaces = name.contains(' ')
        if (!hasSpaces && !name.contains('.') && stem.length >= 16 && stem.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
            return true
        }
        return Regex("""^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}(\.[a-z0-9]+)?$""", RegexOption.IGNORE_CASE)
            .matches(name)
    }

    fun isHtmlErrorOrLoginPage(contentType: String?, bodyPrefixBytes: ByteArray): Boolean {
        val lowCt = contentType?.lowercase(Locale.US).orEmpty()
        if (lowCt.contains("text/html") || lowCt.contains("application/xhtml")) return true
        val probeLen = minOf(bodyPrefixBytes.size, 256)
        val probe = String(bodyPrefixBytes, 0, probeLen, Charsets.UTF_8).trimStart().lowercase(Locale.US)
        return probe.startsWith("<!doctype html") || probe.startsWith("<html")
    }

    /**
     * Strips `workspace-mcp` metadata preambles (e.g., `"--- CONTENT ---\n"`) from
     * `get_drive_file_content` / `get_doc_content` responses while preserving the file body.
     */
    fun extractDriveContentBody(rawOutput: String): String {
        val trimmed = rawOutput.trim()
        if (trimmed.isEmpty()) return ""
        val parsed = runCatching { Json.parseToJsonElement(trimmed) }.getOrNull()
        if (parsed is JsonObject) {
            for (k in listOf("content", "text", "body")) {
                val v = parsed[k]?.jsonPrimitive?.contentOrNull
                if (!v.isNullOrBlank()) return v
            }
        }
        val marker = "--- CONTENT ---"
        val idx = rawOutput.indexOf(marker, ignoreCase = true)
        if (idx >= 0) {
            return rawOutput.substring(idx + marker.length).trimStart('\r', '\n')
        }
        // Handle `workspace-mcp` single header line `Document: "Title" (ID: ...)\n---\n<body>`
        val firstBreak = rawOutput.indexOf("\n---\n")
        if (firstBreak in 1..400) {
            val head = rawOutput.substring(0, firstBreak).lowercase(Locale.US)
            if (head.contains("id:") || head.contains("document:") || head.contains("file:") || head.contains("mime")) {
                return rawOutput.substring(firstBreak + 5).trimStart('\r', '\n')
            }
        }
        return rawOutput
    }

    fun parseFilenameFromContentDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        // Prefer RFC 5987 `filename*=` with URL decoding before plain `filename=`.
        val extMatch = Regex("""filename\*\s*=\s*([^;\r\n]+)""", RegexOption.IGNORE_CASE).find(header)
        if (extMatch != null) {
            val rawVal = extMatch.groupValues[1].trim().trim('"', '\'')
            val encodedPart = if (rawVal.contains("''")) rawVal.substringAfter("''") else rawVal
            val decoded = runCatching { URLDecoder.decode(encodedPart, Charsets.UTF_8.name()) }
                .getOrDefault(encodedPart)
                .trim()
            if (decoded.isNotEmpty()) return decoded
        }
        val plainMatch = Regex("""filename\s*=\s*["']?([^"';\r\n]+)["']?""", RegexOption.IGNORE_CASE)
            .find(header)
        val plain = plainMatch?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (plain.contains('%')) {
            runCatching { URLDecoder.decode(plain, Charsets.UTF_8.name()) }.getOrDefault(plain).trim()
        } else {
            plain
        }
    }

    fun extensionForMimeType(mimeType: String?): String? = when (mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.US)) {
        "application/pdf" -> "pdf"
        "text/markdown" -> "md"
        "text/plain" -> "txt"
        "text/csv" -> "csv"
        "text/tab-separated-values" -> "tsv"
        "application/json" -> "json"
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" -> "xlsx"
        "application/vnd.openxmlformats-officedocument.presentationml.presentation" -> "pptx"
        "image/png" -> "png"
        "image/jpeg" -> "jpg"
        else -> null
    }

    /**
     * Picks the cleanest destination filename while preserving the original Drive filename
     * (never letting opaque download tokens or percent-encoded strings override real metadata names).
     */
    fun resolveDownloadFilename(
        explicitLocalName: String?,
        contentDispositionFilename: String?,
        searchMatchedName: String?,
        exportFormat: String?,
        responseMimeType: String?,
        fallbackId: String?
    ): String {
        val cleanExplicit = cleanDriveFilename(explicitLocalName)
        val cleanMeta = cleanDriveFilename(searchMatchedName)?.takeIf { !isGenericOrTokenFilename(it) }
        val cleanCd = cleanDriveFilename(contentDispositionFilename)?.takeIf { !isGenericOrTokenFilename(it) }

        val chosenBase = when {
            cleanExplicit != null -> cleanExplicit
            cleanMeta != null -> {
                val metaHasExt = cleanMeta.contains('.') && cleanMeta.substringAfterLast('.').isNotEmpty()
                if (!metaHasExt && cleanCd != null && cleanCd.contains('.') &&
                    cleanCd.substringBeforeLast('.').equals(cleanMeta, ignoreCase = true)
                ) {
                    cleanCd
                } else {
                    cleanMeta
                }
            }
            cleanCd != null -> cleanCd
            !fallbackId.isNullOrBlank() -> "drive_$fallbackId"
            else -> "drive_download"
        }

        val cleanBase = LocalFileUtils.sanitizeDownloadFilename(chosenBase, exportFormat ?: "auto")
        if (cleanBase.contains('.') && cleanBase.substringAfterLast('.').isNotEmpty()) {
            return cleanBase
        }
        val inferredExt = extensionForMimeType(responseMimeType) ?: "txt"
        return "$cleanBase.$inferredExt"
    }
}
