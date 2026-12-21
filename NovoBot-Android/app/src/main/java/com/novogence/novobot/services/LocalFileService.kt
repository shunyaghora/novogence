package com.novogence.novobot.services

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.core.content.FileProvider
import com.novogence.novobot.data.models.AppConfig
import com.novogence.novobot.data.models.MCPServerConfig
import com.novogence.novobot.services.mcp.MCPManager
import com.novogence.novobot.services.parsers.OfficeDocumentParser
import com.novogence.novobot.services.parsers.PDFParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.URI
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale

data class LocalFileReference(
    val uri: String? = null,
    val path: String? = null,
    val mimeType: String? = null,
    val displayName: String? = null
)

data class LocalToolExecResult(
    val output: String,
    val isError: Boolean,
    val fileRef: LocalFileReference? = null
)

data class LocalDirEntry(
    val name: String,
    val relativePath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedEpochMs: Long,
    val extension: String
)

data class DirectoryListing(
    val directoryPath: String,
    val entries: List<LocalDirEntry>,
    val truncated: Boolean
)

data class PdfReadResult(
    val text: String,
    val pageCount: Int,
    val rawTextLength: Int = text.length,
    val scannedPageCount: Int = if (pageCount > 0 && rawTextLength < 25) pageCount else 0,
    val ocrApplied: Boolean = false
)

data class ExtractedFileContent(
    val text: String,
    val mimeType: String,
    val pageCount: Int? = null,
    val isScannedOrImageOnly: Boolean = false,
    val pdfStatus: String? = null,
    val truncated: Boolean = false,
    val originalCharCount: Int = text.length,
    val supportedText: Boolean = true
)

enum class PdfLineStyle {
    H1, H2, H3, BODY, BULLET, CODE, RULE, BLANK
}

data class PdfStyledLine(
    val style: PdfLineStyle,
    val text: String
)

/**
 * Pure-JVM helpers for local path resolution, directory listing, text/PDF content
 * normalization, Markdown-to-PDF line layout, and loopback URL checks.
 */
object LocalFileUtils {
    const val READ_TOOL_NAME = "read_local_file"
    const val SAVE_TOOL_NAME = "save_to_destination"
    const val LEGACY_SAVE_TOOL_NAME = "save_to_downloads"
    const val UPLOAD_TO_DRIVE_TOOL_NAME = "upload_local_file_to_drive"
    const val DOWNLOAD_FROM_DRIVE_TOOL_NAME = "download_drive_file_to_local"
    const val DEFAULT_SOURCE_DIR = AppConfig.DEFAULT_SOURCE_DIR
    const val DEFAULT_DESTINATION_DIR = AppConfig.DEFAULT_DESTINATION_DIR
    const val DEFAULT_MAX_CHARS = 50_000
    const val MIN_MAX_CHARS = 500
    const val MAX_ALLOWED_CHARS = 200_000
    const val MAX_READ_BYTES = 25 * 1024 * 1024
    const val MAX_BASE64_BYTES = 5 * 1024 * 1024
    const val MAX_DIRECT_UPLOAD_BYTES = 10 * 1024 * 1024
    const val MAX_DIR_ENTRIES = 200

    private val PLAIN_TEXT_EXTENSIONS = setOf(
        "txt", "md", "markdown", "json", "xml", "yaml", "yml",
        "log", "ini", "cfg", "conf", "sql", "sh", "kt", "java", "py", "js", "ts"
    )

    private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "0.0.0.0", "::1", "[::1]")
    private val ANDROID_LOCAL_PATH_PREFIXES = listOf(
        "/storage/emulated/",
        "/storage/",
        "/sdcard/",
        "/mnt/sdcard/",
        "/data/user/",
        "/data/data/",
        "file://",
        "content://"
    )
    private val PATH_ARGUMENT_KEYS = setOf(
        "path", "filepath", "file_path", "localpath", "local_path",
        "sourcepath", "source_path", "fileurl", "file_url", "fileuri", "file_uri",
        "uri", "url", "src", "source", "file", "attachment"
    )
    private val BASE64_HINT_KEYWORDS = listOf(
        "base64", "binary", "bytes", "data_uri", "datauri", "encoded"
    )

    /**
     * Scans a JSON tool-arguments string for Android local filesystem paths or `content://`/`file://`
     * URIs so remote MCP servers (such as `workspace-mcp`) are never called with unreachable device paths.
     * Multi-line document text fields that merely mention a path in prose are not blocked.
     */
    fun detectAndroidLocalPathInJson(argumentsJSON: String): String? {
        val root = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(argumentsJSON) }.getOrNull()
            ?: return null
        return findAndroidLocalPath(key = null, element = root)
    }

    private fun findAndroidLocalPath(
        key: String?,
        element: kotlinx.serialization.json.JsonElement
    ): String? {
        return when (element) {
            is kotlinx.serialization.json.JsonObject -> {
                for ((k, v) in element) {
                    val found = findAndroidLocalPath(k, v)
                    if (found != null) return found
                }
                null
            }
            is kotlinx.serialization.json.JsonArray -> {
                for (item in element) {
                    val found = findAndroidLocalPath(key, item)
                    if (found != null) return found
                }
                null
            }
            is kotlinx.serialization.json.JsonPrimitive -> {
                if (!element.isString) return null
                val value = element.content.trim()
                if (value.isEmpty()) return null
                val lowerVal = value.lowercase(Locale.US)
                val isSingleLine = !value.contains('\n') && !value.contains('\r')
                val startsWithLocal = ANDROID_LOCAL_PATH_PREFIXES.any { lowerVal.startsWith(it) }
                if (isSingleLine && startsWithLocal) {
                    return value
                }
                val normalizedKey = key?.lowercase(Locale.US).orEmpty()
                if (normalizedKey in PATH_ARGUMENT_KEYS && ANDROID_LOCAL_PATH_PREFIXES.any { lowerVal.contains(it) }) {
                    return value
                }
                null
            }
        }
    }

    /**
     * Inspects an MCP tool's JSON input schema to report whether it advertises any inline
     * base64/binary parameter (used when guiding PDF/binary uploads from Android).
     */
    fun schemaAcceptsInlineBinary(inputSchema: JsonObject?): Boolean {
        val props = inputSchema?.get("properties") as? JsonObject ?: return false
        for ((propName, propEl) in props) {
            val lowName = propName.lowercase(Locale.US)
            if (BASE64_HINT_KEYWORDS.any { lowName.contains(it) }) return true
            val desc = (propEl as? JsonObject)?.get("description")?.jsonPrimitive?.contentOrNull?.lowercase(Locale.US).orEmpty()
            if (BASE64_HINT_KEYWORDS.any { desc.contains(it) }) return true
        }
        return false
    }

    fun buildRemotePathBlockedMessage(
        toolDisplayName: String,
        blockedValue: String,
        acceptsInlineBinary: Boolean
    ): String {
        val binaryGuidance = if (acceptsInlineBinary) {
            "Use `upload_local_file_to_drive` so NovoBot reads, base64-encodes, and dispatches the file directly in Kotlin without passing `base64_content` through the LLM."
        } else {
            "For Google Drive uploads, call `upload_local_file_to_drive` instead. If the remote MCP tool does not support inline binary uploads, clearly inform the user—do NOT retry the Android path and do NOT silently save raw text as a broken `.pdf`."
        }
        return """
BLOCKED: Refused to pass Android local path/URI `$blockedValue` to remote MCP tool `$toolDisplayName`.
`workspace-mcp` runs on a remote server and cannot access Android device storage.
Required workflow for uploading a local file to Google Drive:
1. Call `upload_local_file_to_drive` directly with `path`/`filename` (or `uri`), optional `driveFileName`, and optional `mimeType`.
2. Never pass `base64_content` through the LLM or call `create_drive_file` directly for local Android files.
3. Additional guidance: $binaryGuidance
""".trim()
    }

    private val DATA_URI_BASE64_PREFIX_REGEX = Regex("""^data:[^;,]+;base64,""", RegexOption.IGNORE_CASE)
    private val DRIVE_UPLOAD_ERROR_PATTERNS = listOf(
        Regex("""\btraceback\b""", RegexOption.IGNORE_CASE),
        Regex("""\bexception\b""", RegexOption.IGNORE_CASE),
        Regex("""\bhttp\s*[45]\d\d\b""", RegexOption.IGNORE_CASE),
        Regex("""\berror\s*:""", RegexOption.IGNORE_CASE),
        Regex("""\"error\"\s*:""", RegexOption.IGNORE_CASE),
        Regex("""\"isError\"\s*:\s*true""", RegexOption.IGNORE_CASE),
        Regex("""\bfailed\s+to\s+(upload|write|update|set|decode|convert)""", RegexOption.IGNORE_CASE),
        Regex("""\bcould\s+not\s+(upload|write|update|decode|convert)""", RegexOption.IGNORE_CASE),
        Regex("""\binvalid\s+(base64|mime|content_mime_type)""", RegexOption.IGNORE_CASE),
        Regex("""\bcontent_mime_type\b.*\b(required|missing|empty)""", RegexOption.IGNORE_CASE),
        Regex("""\bpartial(?:ly)?\s+(created|uploaded|written)""", RegexOption.IGNORE_CASE),
        Regex("""\b(0\s+bytes|empty\s+file|empty\s+content)\b""", RegexOption.IGNORE_CASE)
    )

    data class CreateDriveFileValidation(
        val blockedError: String? = null,
        val sanitizedArgumentsJSON: String,
        val strippedDataUriPrefix: Boolean = false
    )

    fun isCreateDriveFileTool(name: String): Boolean =
        name.equals("create_drive_file", ignoreCase = true) ||
            name.endsWith("__create_drive_file", ignoreCase = true) ||
            name.endsWith("_create_drive_file", ignoreCase = true)

    fun stripDataUriBase64Prefix(raw: String): Pair<String, Boolean> {
        val trimmed = raw.trim()
        val match = DATA_URI_BASE64_PREFIX_REGEX.find(trimmed)
        return if (match != null) {
            trimmed.substring(match.range.last + 1).trim() to true
        } else {
            val generic = if (trimmed.startsWith("data:", ignoreCase = true) && trimmed.contains(";base64,", ignoreCase = true)) {
                trimmed.substringAfter(";base64,").trim()
            } else {
                trimmed
            }
            generic to (generic != trimmed)
        }
    }

    /**
     * Pre-dispatch validator and sanitizer for `workspace-mcp`'s `create_drive_file`:
     * - Rejects calls missing a non-empty `file_name` (and malformed JSON payloads).
     * - Rejects calls that supply non-empty `base64_content` without a non-empty `content_mime_type`.
     * - Returns a structured JSON validation error listing missing/required fields before retrying.
     * - Strips any `data:*;base64,` prefix from `base64_content` on valid calls.
     */
    fun validateAndSanitizeCreateDriveFileArgs(argumentsJSON: String): CreateDriveFileValidation {
        val parsed = runCatching {
            kotlinx.serialization.json.Json.parseToJsonElement(argumentsJSON) as? JsonObject
        }.getOrNull() ?: run {
            val errJson = buildJsonObject {
                put("status", JsonPrimitive("blocked"))
                put("error", JsonPrimitive("validation_failed"))
                put("tool", JsonPrimitive("create_drive_file"))
                put("missing_fields", buildJsonArray {
                    add(JsonPrimitive("file_name"))
                })
                put("required_fields", buildJsonArray {
                    add(JsonPrimitive("user_google_email"))
                    add(JsonPrimitive("file_name"))
                    add(JsonPrimitive("content_mime_type"))
                    add(JsonPrimitive("base64_content"))
                })
                put("message", JsonPrimitive("Arguments must be a valid JSON object containing required fields before retrying create_drive_file."))
            }.toString()
            return CreateDriveFileValidation(blockedError = errJson, sanitizedArgumentsJSON = argumentsJSON)
        }

        val fileName = parsed["file_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val rawBase64 = parsed["base64_content"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val mime = parsed["content_mime_type"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val userEmail = parsed["user_google_email"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val (cleanBase64, stripped) = if (rawBase64.isNotEmpty()) {
            stripDataUriBase64Prefix(rawBase64)
        } else {
            "" to false
        }

        val missingFields = mutableListOf<String>()
        if (fileName.isEmpty()) {
            missingFields.add("file_name")
        }
        if (rawBase64.isNotEmpty() && mime.isEmpty()) {
            missingFields.add("content_mime_type")
        }

        if (missingFields.isNotEmpty()) {
            val fileNameHint = fileName
                .ifEmpty { parsed["filename"]?.jsonPrimitive?.contentOrNull.orEmpty() }
                .ifEmpty { parsed["name"]?.jsonPrimitive?.contentOrNull.orEmpty() }
            val suggestedMime = if (rawBase64.isNotEmpty() && mime.isEmpty()) {
                parsed["mime_type"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                    ?: rawBase64.takeIf { it.startsWith("data:", ignoreCase = true) }
                        ?.substringAfter("data:")?.substringBefore(";")?.substringBefore(",")
                        ?.trim()?.takeIf { it.contains("/") }
                    ?: fileNameHint.takeIf { it.contains(".") }?.let { guessMimeType(it) }
                        ?.takeIf { it != "application/octet-stream" }
                    ?: "application/pdf"
            } else {
                null
            }
            val message = buildString {
                append("Validation failed before dispatching `create_drive_file`: missing required field(s) ")
                append(missingFields.joinToString(", ") { "`$it`" })
                append(". Supply `user_google_email`, `file_name`, `content_mime_type`, and `base64_content` together in one call before retrying")
                if (suggestedMime != null) {
                    append(" (suggested `content_mime_type`: \"$suggestedMime\"; e.g., `application/pdf` for `.pdf`, `text/markdown` for `.md`, `text/plain` for `.txt`)")
                }
                if (stripped) {
                    append(". Strip the `data:*;base64,` prefix from `base64_content` and pass raw base64 only")
                }
                if (userEmail.isEmpty()) {
                    append(". Also ensure `user_google_email` is included")
                }
                append(".")
            }
            val errJson = buildJsonObject {
                put("status", JsonPrimitive("blocked"))
                put("error", JsonPrimitive("validation_failed"))
                put("tool", JsonPrimitive("create_drive_file"))
                put("missing_fields", buildJsonArray {
                    missingFields.forEach { add(JsonPrimitive(it)) }
                })
                put("required_fields", buildJsonArray {
                    add(JsonPrimitive("user_google_email"))
                    add(JsonPrimitive("file_name"))
                    add(JsonPrimitive("content_mime_type"))
                    add(JsonPrimitive("base64_content"))
                })
                if (userEmail.isEmpty()) {
                    put("missing_recommended_fields", buildJsonArray {
                        add(JsonPrimitive("user_google_email"))
                    })
                }
                if (suggestedMime != null) {
                    put("suggested_content_mime_type", JsonPrimitive(suggestedMime))
                }
                if (rawBase64.isNotEmpty()) {
                    put("strip_data_uri_prefix", JsonPrimitive(stripped))
                }
                put("message", JsonPrimitive(message))
            }.toString()
            return CreateDriveFileValidation(
                blockedError = errJson,
                sanitizedArgumentsJSON = argumentsJSON,
                strippedDataUriPrefix = stripped
            )
        }

        if (rawBase64.isEmpty()) {
            return CreateDriveFileValidation(sanitizedArgumentsJSON = argumentsJSON)
        }

        if (!stripped && cleanBase64 == parsed["base64_content"]?.jsonPrimitive?.contentOrNull) {
            return CreateDriveFileValidation(sanitizedArgumentsJSON = argumentsJSON)
        }

        val updated = buildJsonObject {
            for ((k, v) in parsed) {
                if (k == "base64_content") {
                    put(k, JsonPrimitive(cleanBase64))
                } else {
                    put(k, v)
                }
            }
        }
        return CreateDriveFileValidation(
            sanitizedArgumentsJSON = updated.toString(),
            strippedDataUriPrefix = stripped
        )
    }

    /**
     * Ensures `create_drive_file` errors—including partial creations that still echo a file ID or
     * return an error message inside a non-error MCP payload—are flagged unambiguously as failures.
     */
    fun evaluateCreateDriveFileResponse(output: String, isError: Boolean): Pair<Boolean, String> {
        val text = output.trim()
        val looksFailed = isError || DRIVE_UPLOAD_ERROR_PATTERNS.any { it.containsMatchIn(text) }
        if (!looksFailed) {
            return false to output
        }
        val banner = "UPLOAD FAILED (do NOT claim upload success to the user): `create_drive_file` returned an error. " +
            "A partial or empty file may have been created on Google Drive—report the failure clearly and mention checking/cleaning up any partial file before retrying."
        val combined = if (text.isEmpty()) banner else "$banner\n\n$output"
        return true to combined
    }

    private val DRIVE_ID_REGEX = Regex(
        """(?:file\s*id\s*(?:[:=]|\s+)\s*|["']?(?:file_id|fileId|id)["']?\s*[:=]\s*)["']?([A-Za-z0-9_-]{12,})["']?""",
        RegexOption.IGNORE_CASE
    )
    private val DRIVE_LINK_REGEX = Regex(
        """https://drive\.google\.com/[^\s"'<>)]+""",
        RegexOption.IGNORE_CASE
    )

    fun extractUserGoogleEmailFromJson(argumentsJSON: String): String? {
        val parsed = runCatching {
            kotlinx.serialization.json.Json.parseToJsonElement(argumentsJSON) as? JsonObject
        }.getOrNull() ?: return null
        val raw = parsed["user_google_email"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: parsed["userGoogleEmail"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: return null
        return raw.takeIf { it.contains('@') && !it.contains(' ') }
    }

    fun schemaDefaultString(inputSchema: JsonObject?, propertyName: String): String? {
        val props = inputSchema?.get("properties") as? JsonObject ?: return null
        val prop = props[propertyName] as? JsonObject ?: return null
        return prop["default"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun schemaRequiresField(inputSchema: JsonObject?, propertyName: String): Boolean {
        val req = inputSchema?.get("required") as? kotlinx.serialization.json.JsonArray ?: return false
        return req.any {
            (it as? JsonPrimitive)?.contentOrNull?.equals(propertyName, ignoreCase = false) == true
        }
    }

    /**
     * Builds the `create_drive_file` MCP JSON payload inside Kotlin using raw RFC 4648 base64
     * (no `data:*;base64,` prefix and no newlines) so file bytes never enter the LLM context.
     */
    fun buildDriveUploadBridgeArgs(
        userGoogleEmail: String?,
        driveFileName: String,
        mimeType: String,
        rawBytes: ByteArray
    ): String {
        val rawBase64 = encodeBase64Payload(rawBytes)
        return buildJsonObject {
            userGoogleEmail?.trim()?.takeIf { it.isNotEmpty() }?.let {
                put("user_google_email", JsonPrimitive(it))
            }
            put("file_name", JsonPrimitive(driveFileName))
            put("content_mime_type", JsonPrimitive(mimeType))
            put("base64_content", JsonPrimitive(rawBase64))
        }.toString()
    }

    private fun extractDriveMetadata(rawOutput: String): Pair<String?, String?> {
        var foundId: String? = null
        var foundLink: String? = null

        fun scan(el: kotlinx.serialization.json.JsonElement, depth: Int) {
            if (depth > 3 || (foundId != null && foundLink != null)) return
            when (el) {
                is JsonObject -> {
                    for ((k, v) in el) {
                        val prim = v as? JsonPrimitive
                        if (prim != null && prim.isString) {
                            val str = prim.content.trim()
                            if (str.isNotEmpty()) {
                                val low = k.lowercase(Locale.US)
                                if (foundId == null && (low == "id" || low == "file_id" || low == "fileid")) {
                                    foundId = str
                                }
                                if (foundLink == null && (low == "webviewlink" || low == "web_view_link" || low == "link")) {
                                    foundLink = str
                                }
                            }
                        } else {
                            scan(v, depth + 1)
                        }
                    }
                }
                is kotlinx.serialization.json.JsonArray -> {
                    el.forEach { scan(it, depth + 1) }
                }
                else -> Unit
            }
        }

        val parsed = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(rawOutput.trim()) }.getOrNull()
        if (parsed != null) {
            scan(parsed, 0)
        }
        if (foundId == null) {
            foundId = DRIVE_ID_REGEX.find(rawOutput)?.groupValues?.getOrNull(1)
        }
        if (foundLink == null) {
            foundLink = DRIVE_LINK_REGEX.find(rawOutput)?.value?.trimEnd('.', ',', ';', ')')
        }
        return foundId to foundLink
    }

    /**
     * Produces a compact JSON result for the LLM after direct Kotlin `create_drive_file` upload,
     * never echoing base64 bytes.
     */
    fun buildDriveUploadBridgeResult(
        rawMcpOutput: String,
        rawIsError: Boolean,
        fileName: String,
        mimeType: String,
        bytesUploaded: Int,
        folderId: String? = null
    ): Pair<Boolean, String> {
        val (failed, checkedOutput) = evaluateCreateDriveFileResponse(rawMcpOutput, rawIsError)
        val (driveId, webViewLink) = extractDriveMetadata(rawMcpOutput)
        val resultJson = buildJsonObject {
            put("status", JsonPrimitive(if (failed) "error" else "success"))
            put("file_name", JsonPrimitive(fileName))
            put("mime_type", JsonPrimitive(mimeType))
            put("bytes_uploaded", JsonPrimitive(if (failed) 0 else bytesUploaded))
            folderId?.takeIf { it.isNotBlank() }?.let { put("folder_id", JsonPrimitive(it)) }
            driveId?.let { put("id", JsonPrimitive(it)) }
            webViewLink?.let { put("webViewLink", JsonPrimitive(it)) }
            if (failed) {
                if (driveId != null) {
                    put("partial_file_warning", JsonPrimitive(true))
                }
                val conciseError = checkedOutput
                    .replace(Regex("""\s+"""), " ")
                    .trim()
                    .take(400)
                put("error", JsonPrimitive(conciseError))
            }
        }.toString()
        return failed to resultJson
    }

    fun isLocalFileTool(name: String): Boolean =
        name == READ_TOOL_NAME ||
            name == SAVE_TOOL_NAME ||
            name == LEGACY_SAVE_TOOL_NAME ||
            name == UPLOAD_TO_DRIVE_TOOL_NAME ||
            name == DOWNLOAD_FROM_DRIVE_TOOL_NAME

    fun displayNameFor(name: String): String = when (name) {
        READ_TOOL_NAME -> "Read Local File"
        SAVE_TOOL_NAME, LEGACY_SAVE_TOOL_NAME -> "Save to Destination"
        UPLOAD_TO_DRIVE_TOOL_NAME -> "Upload Local File to Drive"
        DOWNLOAD_FROM_DRIVE_TOOL_NAME -> "Download from Drive to Local"
        else -> name
    }

    /**
     * Converts an Android SAF `OpenDocumentTree` URI string into an absolute filesystem path
     * when it refers to primary/removable shared storage or Downloads.
     */
    fun resolveTreeUriToPath(
        treeUriString: String,
        primaryStorageRoot: String = "/storage/emulated/0"
    ): String? {
        val raw = treeUriString.trim()
        if (raw.isEmpty()) return null
        val root = primaryStorageRoot.trimEnd('/').ifEmpty { "/storage/emulated/0" }
        val marker = "/tree/"
        val afterTree = raw.substringAfter(marker, "").substringBefore("/document/").substringBefore('?')
        if (afterTree.isEmpty()) return null
        val docId = runCatching { URLDecoder.decode(afterTree, Charsets.UTF_8.name()) }.getOrDefault(afterTree)

        if (raw.contains("com.android.providers.downloads.documents")) {
            return when {
                docId == "downloads" -> "$root/Download"
                docId.startsWith("raw:") -> docId.removePrefix("raw:").trimEnd('/').ifEmpty { "$root/Download" }
                else -> null
            }
        }
        if (raw.contains("com.android.externalstorage.documents")) {
            val sep = docId.indexOf(':')
            if (sep < 0) return null
            val volume = docId.substring(0, sep)
            val subPath = docId.substring(sep + 1).trim('/').replace('\\', '/')
            if (subPath.split('/').any { it == ".." }) return null
            val base = when {
                volume.equals("primary", ignoreCase = true) -> root
                volume.equals("home", ignoreCase = true) -> "$root/Documents"
                volume.matches(Regex("""[A-Za-z0-9._-]+""")) -> "/storage/$volume"
                else -> return null
            }
            return if (subPath.isEmpty()) base else "$base/$subPath"
        }
        return null
    }

    /**
     * Returns the relative subpath of [targetDir] under [parentDir] (empty string if equal),
     * or `null` if [targetDir] is outside [parentDir].
     */
    fun relativePathUnder(parentDir: String, targetDir: String): String? {
        val parentClean = parentDir.trim().replace('\\', '/').trimEnd('/')
        val targetClean = targetDir.trim().replace('\\', '/').trimEnd('/')
        if (parentClean.isEmpty() || targetClean.isEmpty()) return null
        if (targetClean == parentClean) return ""
        val prefix = "$parentClean/"
        return if (targetClean.startsWith(prefix)) targetClean.removePrefix(prefix) else null
    }

    fun normalizeSourceDir(raw: String?, fallback: String = DEFAULT_SOURCE_DIR): String {
        val candidate = raw?.trim().orEmpty()
        if (candidate.isEmpty()) return fallback
        return if (candidate == "/") "/" else candidate.trimEnd('/')
    }

    /**
     * Resolves a relative filename/subpath or direct absolute path inside [baseDir].
     * Rejects path traversal (`..`) and absolute paths outside [baseDir] to keep reads
     * strictly bounded to the user-configured source directory.
     */
    fun resolveTargetFile(baseDir: String, path: String?, filename: String?): Result<File> {
        val baseCanonical = runCatching {
            File(normalizeSourceDir(baseDir)).canonicalFile
        }.getOrElse { err ->
            return Result.failure(IllegalArgumentException("Invalid default source directory: ${err.message}"))
        }

        val rawCandidate = path?.trim()?.takeIf { it.isNotEmpty() }
            ?: filename?.trim()?.takeIf { it.isNotEmpty() }
            ?: return Result.success(baseCanonical)

        val candidateFile = File(rawCandidate)
        val targetCanonical = runCatching {
            if (candidateFile.isAbsolute) candidateFile.canonicalFile
            else File(baseCanonical, rawCandidate).canonicalFile
        }.getOrElse { err ->
            return Result.failure(IllegalArgumentException("Invalid path '$rawCandidate': ${err.message}"))
        }

        val basePrefix = if (baseCanonical.path.endsWith(File.separator)) {
            baseCanonical.path
        } else {
            baseCanonical.path + File.separator
        }
        val inside = targetCanonical.path == baseCanonical.path || targetCanonical.path.startsWith(basePrefix)
        if (!inside) {
            return Result.failure(
                SecurityException(
                    "Path '$rawCandidate' is outside defaultSourceDir (${baseCanonical.path}). " +
                        "Move the file into that directory or update Default Source Directory in Settings -> Tools & Parsing."
                )
            )
        }
        return Result.success(targetCanonical)
    }

    fun sanitizeSubfolder(raw: String?): String? {
        val trimmed = raw?.trim()?.replace('\\', '/')?.trim('/') ?: return null
        if (trimmed.isEmpty()) return null
        val segments = trimmed.split('/')
            .map { seg -> seg.trim() }
            .filter { it.isNotEmpty() && it != "." }
        if (segments.isEmpty()) return null
        if (segments.any { it == ".." }) {
            throw SecurityException("Subfolder cannot contain '..' path traversal segments.")
        }
        val cleaned = segments.map { seg ->
            seg.replace(Regex("""[<>:"|?*\x00-\x1F]"""), "_").trim().trimEnd('.')
        }.filter { it.isNotEmpty() }
        return cleaned.takeIf { it.isNotEmpty() }?.joinToString("/")
    }

    fun sanitizeDownloadFilename(raw: String, format: String = "auto"): String {
        val base = raw.trim()
            .replace('\\', '/')
            .substringAfterLast('/')
            .replace(Regex("""[<>:"|?*\x00-\x1F]"""), "_")
            .trim()
            .trimEnd('.')
        val nonEmpty = base.ifEmpty { "novobot_output" }
        val fmt = format.trim().lowercase(Locale.US)
        val hasExt = nonEmpty.contains('.') && nonEmpty.substringAfterLast('.').isNotEmpty()
        return when {
            fmt == "pdf" && !nonEmpty.lowercase(Locale.US).endsWith(".pdf") -> "$nonEmpty.pdf"
            (fmt == "markdown" || fmt == "md") && !hasExt -> "$nonEmpty.md"
            (fmt == "text" || fmt == "txt") && !hasExt -> "$nonEmpty.txt"
            else -> nonEmpty
        }
    }

    fun listDirectory(
        dir: File,
        baseDir: File? = null,
        maxEntries: Int = MAX_DIR_ENTRIES
    ): Result<DirectoryListing> {
        if (!dir.exists()) {
            return Result.failure(IllegalArgumentException("Directory does not exist: ${dir.path}"))
        }
        if (!dir.isDirectory) {
            return Result.failure(IllegalArgumentException("Path is not a directory: ${dir.path}"))
        }
        val children = dir.listFiles()
            ?: return Result.failure(
                SecurityException(
                    "Unable to list directory '${dir.path}'. Ensure All files access is granted in Settings -> Tools & Parsing."
                )
            )
        val baseCanonical = (baseDir ?: dir).canonicalFile
        val sorted = children.sortedWith(
            compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.US) }
        )
        val limit = maxEntries.coerceIn(1, 1000)
        val truncated = sorted.size > limit
        val entries = sorted.take(limit).map { f ->
            val rel = runCatching {
                f.canonicalFile.relativeTo(baseCanonical).path.replace(File.separatorChar, '/')
            }.getOrDefault(f.name)
            LocalDirEntry(
                name = f.name,
                relativePath = rel.ifEmpty { f.name },
                isDirectory = f.isDirectory,
                sizeBytes = if (f.isFile) f.length() else 0L,
                lastModifiedEpochMs = f.lastModified(),
                extension = if (f.isFile) f.name.substringAfterLast('.', "").lowercase(Locale.US) else ""
            )
        }
        return Result.success(
            DirectoryListing(
                directoryPath = dir.canonicalPath,
                entries = entries,
                truncated = truncated
            )
        )
    }

    fun formatDirectoryListing(listing: DirectoryListing): String {
        val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val lines = mutableListOf(
            "Directory: ${listing.directoryPath}",
            "Entries: ${listing.entries.size}${if (listing.truncated) " (truncated)" else ""}"
        )
        if (listing.entries.isEmpty()) {
            lines.add("(Empty directory)")
            return lines.joinToString("\n")
        }
        lines.add("")
        for (entry in listing.entries) {
            val modified = if (entry.lastModifiedEpochMs > 0L) dateFmt.format(Date(entry.lastModifiedEpochMs)) else "unknown"
            if (entry.isDirectory) {
                lines.add("[DIR]  ${entry.relativePath}/  (modified $modified)")
            } else {
                lines.add("[FILE] ${entry.relativePath}  (${formatBytes(entry.sizeBytes)}, modified $modified)")
            }
        }
        return lines.joinToString("\n")
    }

    fun formatBytes(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    }

    fun decodeText(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val decoded = try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) {
            String(bytes, Charsets.ISO_8859_1)
        }
        return if (decoded.startsWith('\uFEFF')) decoded.substring(1) else decoded
    }

    fun looksBinary(bytes: ByteArray): Boolean {
        val probeLen = minOf(bytes.size, 1024)
        for (i in 0 until probeLen) {
            if (bytes[i].toInt() == 0) return true
        }
        return false
    }

    fun extractContent(
        filename: String,
        bytes: ByteArray,
        mimeTypeOverride: String? = null,
        maxChars: Int = DEFAULT_MAX_CHARS,
        pdfExtractor: (ByteArray) -> PdfReadResult
    ): ExtractedFileContent {
        val ext = filename.substringAfterLast('.', "").lowercase(Locale.US)
        val mime = mimeTypeOverride?.takeIf { it.isNotBlank() } ?: guessMimeType(filename)
        val isPdf = ext == "pdf" || mime.equals("application/pdf", ignoreCase = true)
        val limit = maxChars.coerceIn(MIN_MAX_CHARS, MAX_ALLOWED_CHARS)

        if (isPdf) {
            val res = pdfExtractor(bytes)
            val trimmed = res.text.trim()
            val scanned = res.pageCount > 0 && res.rawTextLength < 25
            val status = when {
                res.pageCount == 0 -> "empty_pdf (0 pages)"
                scanned && trimmed.isEmpty() ->
                    "scanned_or_image_only (no embedded text across ${res.pageCount} page(s); OCR returned no readable text)"
                scanned && res.ocrApplied ->
                    "scanned_or_image_only (${res.scannedPageCount}/${res.pageCount} page(s) lacked embedded text; on-device OCR applied)"
                res.scannedPageCount > 0 && res.ocrApplied ->
                    "mixed_text_and_scanned (${res.scannedPageCount}/${res.pageCount} page(s) used on-device OCR)"
                res.scannedPageCount > 0 ->
                    "partial_scanned (${res.scannedPageCount}/${res.pageCount} page(s) had little or no embedded text)"
                else -> "text_pdf (${res.pageCount} page(s) with embedded text)"
            }
            val truncated = trimmed.length > limit
            val finalText = if (truncated) {
                trimmed.take(limit) + "\n\n[... Truncated at $limit of ${trimmed.length} characters ...]"
            } else {
                trimmed
            }
            return ExtractedFileContent(
                text = finalText,
                mimeType = mime,
                pageCount = res.pageCount,
                isScannedOrImageOnly = scanned,
                pdfStatus = status,
                truncated = truncated,
                originalCharCount = trimmed.length,
                supportedText = trimmed.isNotEmpty()
            )
        }

        val extracted = when {
            ext == "csv" -> OfficeDocumentParser.parseDelimitedText(decodeText(bytes), ',')
            ext == "tsv" -> OfficeDocumentParser.parseDelimitedText(decodeText(bytes), '\t')
            ext == "html" || ext == "htm" -> OfficeDocumentParser.stripHTMLToText(decodeText(bytes))
            ext == "rtf" -> OfficeDocumentParser.parseRTF(decodeText(bytes))
            ext == "docx" -> OfficeDocumentParser.parseDOCX(ByteArrayInputStream(bytes))
            ext == "xlsx" -> OfficeDocumentParser.parseXLSX(ByteArrayInputStream(bytes))
            ext == "pptx" -> OfficeDocumentParser.parsePPTX(ByteArrayInputStream(bytes))
            ext == "odt" -> OfficeDocumentParser.parseODT(ByteArrayInputStream(bytes))
            ext in PLAIN_TEXT_EXTENSIONS || mime.startsWith("text/") || mime == "application/json" -> decodeText(bytes)
            !looksBinary(bytes) -> decodeText(bytes)
            else -> return ExtractedFileContent(
                text = "",
                mimeType = mime,
                supportedText = false
            )
        }

        val originalCount = extracted.length
        val truncated = originalCount > limit
        val finalText = if (truncated) {
            extracted.take(limit) + "\n\n[... Truncated at $limit of $originalCount characters ...]"
        } else {
            extracted
        }
        return ExtractedFileContent(
            text = finalText,
            mimeType = mime,
            truncated = truncated,
            originalCharCount = originalCount,
            supportedText = true
        )
    }

    fun decodeBase64Payload(raw: String): ByteArray {
        val cleaned = if (raw.startsWith("data:", ignoreCase = true) && raw.contains(",")) {
            raw.substringAfter(",")
        } else {
            raw
        }.trim()
        return Base64.getMimeDecoder().decode(cleaned)
    }

    fun encodeBase64Payload(bytes: ByteArray): String =
        Base64.getEncoder().encodeToString(bytes)

    fun guessMimeType(filename: String): String = when (filename.substringAfterLast('.', "").lowercase(Locale.US)) {
        "pdf" -> "application/pdf"
        "txt", "log", "ini", "cfg", "conf" -> "text/plain"
        "md", "markdown" -> "text/markdown"
        "csv" -> "text/csv"
        "tsv" -> "text/tab-separated-values"
        "json" -> "application/json"
        "xml" -> "application/xml"
        "yaml", "yml" -> "application/yaml"
        "html", "htm" -> "text/html"
        "rtf" -> "application/rtf"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "odt" -> "application/vnd.oasis.opendocument.text"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        else -> "application/octet-stream"
    }

    /**
     * Returns true when [url] points at a loopback address (`localhost`, `127.0.0.1`, `0.0.0.0`,
     * `::1`, or `127.x.x.x`) that is unreachable from the Android device.
     */
    fun isLoopbackOrUnreachableUrl(url: String): Boolean {
        val host = runCatching { URI(url.trim()).host?.lowercase(Locale.US) }.getOrNull() ?: return false
        return host in LOOPBACK_HOSTS || host.startsWith("127.") || host.endsWith(".localhost")
    }

    fun stripInlineMarkdown(raw: String): String = raw
        .replace(Regex("""\*\*(.+?)\*\*"""), "$1")
        .replace(Regex("""__(.+?)__"""), "$1")
        .replace(Regex("""(?<!\*)\*(?!\*)(.+?)(?<!\*)\*(?!\*)"""), "$1")
        .replace(Regex("""`([^`]+)`"""), "$1")
        .replace(Regex("""\[([^\]]+)]\(([^)]+)\)"""), "$1 ($2)")

    fun wrapLine(text: String, maxChars: Int): List<String> {
        val limit = maxChars.coerceAtLeast(16)
        if (text.length <= limit) return listOf(text)
        val out = mutableListOf<String>()
        var remaining = text
        while (remaining.length > limit) {
            val splitAt = remaining.lastIndexOf(' ', limit).takeIf { it > limit / 3 } ?: limit
            out.add(remaining.substring(0, splitAt).trimEnd())
            remaining = remaining.substring(splitAt).trimStart()
        }
        if (remaining.isNotEmpty()) out.add(remaining)
        return out
    }

    fun buildPdfStyledLines(rawContent: String, isMarkdown: Boolean): List<PdfStyledLine> {
        val lines = rawContent.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = mutableListOf<PdfStyledLine>()
        var inCodeBlock = false
        for (line in lines) {
            val trimmed = line.trim()
            if (isMarkdown && trimmed.startsWith("```")) {
                inCodeBlock = !inCodeBlock
                continue
            }
            if (inCodeBlock) {
                wrapLine(line, 78).forEach { out.add(PdfStyledLine(PdfLineStyle.CODE, it)) }
                continue
            }
            if (trimmed.isEmpty()) {
                out.add(PdfStyledLine(PdfLineStyle.BLANK, ""))
                continue
            }
            if (isMarkdown) {
                when {
                    trimmed.matches(Regex("""^[-*_]{3,}$""")) ->
                        out.add(PdfStyledLine(PdfLineStyle.RULE, ""))
                    trimmed.startsWith("### ") ->
                        wrapLine(stripInlineMarkdown(trimmed.removePrefix("### ").trim()), 68)
                            .forEach { out.add(PdfStyledLine(PdfLineStyle.H3, it)) }
                    trimmed.startsWith("## ") ->
                        wrapLine(stripInlineMarkdown(trimmed.removePrefix("## ").trim()), 58)
                            .forEach { out.add(PdfStyledLine(PdfLineStyle.H2, it)) }
                    trimmed.startsWith("# ") ->
                        wrapLine(stripInlineMarkdown(trimmed.removePrefix("# ").trim()), 46)
                            .forEach { out.add(PdfStyledLine(PdfLineStyle.H1, it)) }
                    trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                        val body = stripInlineMarkdown(trimmed.drop(2).trim())
                        val wrapped = wrapLine(body, 78)
                        wrapped.forEachIndexed { idx, seg ->
                            val prefix = if (idx == 0) "• " else "  "
                            out.add(PdfStyledLine(PdfLineStyle.BULLET, prefix + seg))
                        }
                    }
                    else -> wrapLine(stripInlineMarkdown(line), 84)
                        .forEach { out.add(PdfStyledLine(PdfLineStyle.BODY, it)) }
                }
            } else {
                wrapLine(line, 84).forEach { out.add(PdfStyledLine(PdfLineStyle.BODY, it)) }
            }
        }
        return out
    }

    fun buildRoutingInstructions(
        defaultSourceDir: String,
        defaultDestinationDir: String,
        allFilesAccessGranted: Boolean,
        defaultDriveFolder: String = AppConfig.DEFAULT_DRIVE_FOLDER
    ): String {
        val normalizedDriveFolder = DriveFolderUtils.normalizeDriveFolderName(defaultDriveFolder)
        val accessState = if (allFilesAccessGranted) {
            "All files access is GRANTED for direct reads under $defaultSourceDir and writes under $defaultDestinationDir."
        } else {
            "All files access is NOT yet granted; direct access outside Downloads requires enabling All files access in Settings -> Tools & Parsing (or supplying a content:// URI from the document picker fallback)."
        }
        return """
Local File Access & MCP Export/Upload Routing:
- Configured Default Source Directory: `$defaultSourceDir`
- Configured Default Destination Directory: `$defaultDestinationDir`
- Configured Default Google Drive Folder: `$normalizedDriveFolder` (NovoBot automatically resolves/creates, caches, and injects this folder's Drive `folder_id` into `upload_local_file_to_drive`, `create_drive_file`, and `create_doc` whenever no explicit Drive folder ID is specified; never pass raw paths like `"/$normalizedDriveFolder"` as a folder ID.)
- Storage permission: $accessState
- Use `read_local_file` to list files (`listDir=true`) or read local documents (`.txt`, `.md`, `.csv`, `.json`, `.pdf`, plus Office/HTML/RTF text formats). Pass `filename`/`path` relative to the Default Source Directory, an absolute path inside it, or a `content://` `uri` fallback.
- Use `save_to_destination` to write files directly into the Default Destination Directory (plain text, Markdown, rendered PDF via `format="pdf"` or `.pdf` extension, or raw binary via `base64`). Leave `subfolder` unset unless the user explicitly requested a subdirectory—never invent folders like `NovoBot`, `Drive`, or `Downloads` inside `$defaultDestinationDir`.
- Use `download_drive_file_to_local` whenever downloading or saving ANY Google Drive file or Google Doc onto Android. NovoBot fetches the original binary/exported file from `workspace-mcp` inside Kotlin and writes it directly into `$defaultDestinationDir` with no invented subfolder. NEVER call `workspace-mcp`'s `download_drive_file` directly or stop at `get_drive_file_download_url`—those leave files on the remote `workspace-mcp` server instead of Android storage.
- Treat ALL `localhost`, `127.0.0.1`, `0.0.0.0`, `::1`, or auth-gated export/download URLs returned by `workspace-mcp` (or any MCP server) as UNREACHABLE directly from Android tools/browsers. Never try to open those URLs in a browser; use `download_drive_file_to_local` (for Drive downloads) or fetch via MCP + `save_to_destination`.
- NEVER pass Android local file paths or URIs (e.g., `/storage/emulated/0/...`, `/sdcard/...`, `file://...`, or `content://...`) to remote `workspace-mcp` tools (`create_drive_file`, etc.). `workspace-mcp` runs on a remote server and cannot access Android storage.
- When uploading ANY local Android file to Google Drive:
  1. ALWAYS call `upload_local_file_to_drive` directly with `path`/`filename` (resolved against Default Source Directory) or `uri` (`content://`), plus optional `driveFileName`, optional `mimeType`, optional `folderId` (real Drive ID only—omit to use the `$normalizedDriveFolder` default automatically), and optional `user_google_email`.
  2. NovoBot reads, base64-encodes, and invokes `workspace-mcp`'s `create_drive_file` directly inside Kotlin so base64 bytes never enter the LLM context window.
  3. NEVER call `read_local_file(returnBase64 = true)` to upload files, NEVER attempt to pass `base64_content` through the LLM, and NEVER call `create_drive_file` directly for local Android files.
  4. If `upload_local_file_to_drive` (or any `create_drive_file` call) returns an error or `partial_file_warning: true`, report the failure clearly and warn that a partial file may exist on Google Drive; NEVER claim upload success.
  5. For non-local text-only documents generated directly in chat (no local Android file), you may pass text directly to `create_doc` / `create_drive_file` with `file_name` and `user_google_email` (and NovoBot will automatically target the `$normalizedDriveFolder` folder by ID when no folder ID is specified). If any `create_drive_file` call ever uses `base64_content`, `user_google_email`, `file_name`, `content_mime_type`, and raw `base64_content` must all be supplied together in one call.
- For local file reads and saves, ALWAYS use `read_local_file` and `save_to_destination`—never open the Files app, Chrome, or ask the user to perform manual browser/export steps.
""".trim()
    }

    val toolSchemas: List<OpenAIToolSchema> = listOf(
        OpenAIToolSchema(
            name = READ_TOOL_NAME,
            description = "Read a local file or list files from NovoBot's configured defaultSourceDir on-device (with optional content:// URI fallback). Extracts text from .txt, .md, .csv, .json, .pdf (reporting scanned/image-only PDF status and applying on-device OCR when enabled), and common document formats. Do NOT use this to ferry base64 bytes for Google Drive uploads—call upload_local_file_to_drive instead.",
            parameters = buildJsonObject {
                put("type", JsonPrimitive("object"))
                put("properties", buildJsonObject {
                    put("path", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Relative path under defaultSourceDir or absolute path inside defaultSourceDir (or directory subpath when listDir=true)."))
                    })
                    put("filename", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Filename (or relative subpath) inside defaultSourceDir. Alias for path."))
                    })
                    put("listDir", buildJsonObject {
                        put("type", JsonPrimitive("boolean"))
                        put("description", JsonPrimitive("Set true to list files and folders in defaultSourceDir (or in path if specified)."))
                    })
                    put("uri", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Optional content:// URI fallback when All files access is not yet granted."))
                    })
                    put("maxChars", buildJsonObject {
                        put("type", JsonPrimitive("integer"))
                        put("description", JsonPrimitive("Optional maximum characters of extracted text to return (default 50000)."))
                    })
                    put("returnBase64", buildJsonObject {
                        put("type", JsonPrimitive("boolean"))
                        put("description", JsonPrimitive("Optional. Default false. When true, also returns raw file bytes encoded as base64 (up to 5 MB)."))
                    })
                })
                put("required", buildJsonArray { })
            }
        ),
        OpenAIToolSchema(
            name = SAVE_TOOL_NAME,
            description = "Save text, Markdown, rendered PDF, or base64 binary data directly to NovoBot's configured Default Destination Directory (defaults to Android Downloads/). Always use this after fetching content from workspace-mcp instead of opening localhost or auth-gated export URLs.",
            parameters = buildJsonObject {
                put("type", JsonPrimitive("object"))
                put("properties", buildJsonObject {
                    put("filename", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Target filename, e.g. summary.pdf, notes.md, or report.txt."))
                    })
                    put("content", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Text or Markdown content to save (automatically rendered to PDF when format='pdf' or filename ends with .pdf)."))
                    })
                    put("base64", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Optional base64-encoded binary content (overrides content)."))
                    })
                    put("format", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("enum", buildJsonArray {
                            add(JsonPrimitive("auto"))
                            add(JsonPrimitive("text"))
                            add(JsonPrimitive("markdown"))
                            add(JsonPrimitive("pdf"))
                        })
                        put("description", JsonPrimitive("Output format: auto (default; renders PDF if filename ends with .pdf), text, markdown, or pdf."))
                    })
                    put("mimeType", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Optional MIME type override."))
                    })
                    put("subfolder", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Optional relative subfolder inside the Default Destination Directory. Leave unset unless the user explicitly asked to save into a subdirectory."))
                    })
                })
                put("required", buildJsonArray {
                    add(JsonPrimitive("filename"))
                })
            }
        ),
        OpenAIToolSchema(
            name = UPLOAD_TO_DRIVE_TOOL_NAME,
            description = "Directly upload any local Android file (PDF, text, Markdown, CSV, JSON, Office doc, image, etc.) to Google Drive via workspace-mcp's create_drive_file tool inside Kotlin. Base64 encoding happens strictly on-device without passing base64 bytes through the LLM context window. Always prefer this over read_local_file + create_drive_file for local files.",
            parameters = buildJsonObject {
                put("type", JsonPrimitive("object"))
                put("properties", buildJsonObject {
                    put("path", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Relative path under defaultSourceDir or absolute path inside defaultSourceDir."))
                    })
                    put("filename", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Filename (or relative subpath) inside defaultSourceDir. Alias for path."))
                    })
                    put("uri", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Optional content:// URI fallback when All files access is not yet granted."))
                    })
                    put("driveFileName", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Optional target filename in Google Drive (defaults to the local filename)."))
                    })
                    put("mimeType", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Optional MIME type override (inferred from extension by default, e.g. application/pdf, text/markdown, text/plain)."))
                    })
                    put("user_google_email", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Optional target Google Workspace email address if required by workspace-mcp and not already established in this conversation."))
                    })
                    put("folderId", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Optional explicit Google Drive folder ID. Omit to automatically target the configured default Drive folder (e.g. NovoBot) by ID."))
                    })
                })
                put("required", buildJsonArray { })
            }
        ),
        OpenAIToolSchema(
            name = DOWNLOAD_FROM_DRIVE_TOOL_NAME,
            description = "Download any Google Drive file or Google Doc from workspace-mcp directly onto Android in NovoBot's configured Default Destination Directory (no extra subfolder), preserving original binary/exported formatting. Always use this instead of remote download_drive_file (which writes to the MCP server instead of Android).",
            parameters = buildJsonObject {
                put("type", JsonPrimitive("object"))
                put("properties", buildJsonObject {
                    put("fileId", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Google Drive file ID to download (optional if fileName is provided)."))
                    })
                    put("fileName", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Filename to look up in Google Drive when fileId is not provided."))
                    })
                    put("localFileName", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Optional output filename in Android's Default Destination Directory."))
                    })
                    put("exportFormat", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Optional export format for native Google Workspace docs (e.g. pdf, docx, xlsx, pptx, csv, markdown, text). Defaults to pdf/docx/xlsx/pptx to preserve formatting."))
                    })
                    put("user_google_email", buildJsonObject {
                        put("type", JsonPrimitive("string"))
                        put("description", JsonPrimitive("Optional target Google Workspace email address if required by workspace-mcp."))
                    })
                })
                put("required", buildJsonArray { })
            }
        )
    )
}

/**
 * Android runtime bridge for `read_local_file`, `save_to_destination`, and `upload_local_file_to_drive`.
 */
class LocalFileService(
    private val context: Context,
    private val sourceDirProvider: () -> String,
    private val destinationDirProvider: () -> String = { LocalFileUtils.DEFAULT_DESTINATION_DIR },
    private val defaultDriveFolderProvider: () -> String = { AppConfig.DEFAULT_DRIVE_FOLDER },
    private val enableScannedPdfOcrProvider: () -> Boolean = { true },
    val driveFolderResolver: DriveFolderResolver = DriveFolderResolver(
        DriveFolderCache(File(context.filesDir, "drive_folder_cache.json"))
    )
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun hasAllFilesAccess(): Boolean = Companion.hasAllFilesAccess(context)

    fun resolveDriveFolder(): String =
        DriveFolderUtils.normalizeDriveFolderName(defaultDriveFolderProvider())

    fun resolveSourceDir(): String {
        val systemDownloads = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)?.absolutePath
        }.getOrNull() ?: LocalFileUtils.DEFAULT_SOURCE_DIR
        return LocalFileUtils.normalizeSourceDir(sourceDirProvider(), systemDownloads)
    }

    fun resolveDestinationDir(): String {
        val systemDownloads = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)?.absolutePath
        }.getOrNull() ?: LocalFileUtils.DEFAULT_DESTINATION_DIR
        return LocalFileUtils.normalizeSourceDir(destinationDirProvider(), systemDownloads)
    }

    suspend fun execute(name: String, argumentsJSON: String): LocalToolExecResult {
        val args = runCatching { json.parseToJsonElement(argumentsJSON) as? JsonObject }.getOrNull()
            ?: buildJsonObject { }
        return when (name) {
            LocalFileUtils.READ_TOOL_NAME -> executeReadLocalFile(args)
            LocalFileUtils.SAVE_TOOL_NAME, LocalFileUtils.LEGACY_SAVE_TOOL_NAME -> executeSaveToDestination(args)
            LocalFileUtils.UPLOAD_TO_DRIVE_TOOL_NAME, LocalFileUtils.DOWNLOAD_FROM_DRIVE_TOOL_NAME -> LocalToolExecResult(
                output = "$name requires an active MCPManager bridge context.",
                isError = true
            )
            else -> LocalToolExecResult("Unknown local file tool: $name", isError = true)
        }
    }

    private data class LocalBinaryPayload(
        val bytes: ByteArray,
        val displayName: String,
        val resolvedPath: String?,
        val resolvedUri: String?,
        val mimeType: String
    )

    private fun readLocalFileBytesForUpload(
        path: String?,
        filename: String?,
        uriString: String?,
        maxBytes: Int = LocalFileUtils.MAX_DIRECT_UPLOAD_BYTES
    ): Result<LocalBinaryPayload> {
        val baseDir = resolveSourceDir()
        if (!uriString.isNullOrEmpty() && path.isNullOrEmpty() && filename.isNullOrEmpty()) {
            val uri = runCatching { Uri.parse(uriString) }.getOrNull()
                ?: return Result.failure(IllegalArgumentException("Invalid URI '$uriString'."))
            if (uri.scheme?.lowercase(Locale.US) != "content") {
                return Result.failure(IllegalArgumentException("Invalid URI '$uriString'. Expected a content:// URI."))
            }
            val displayName = resolveContentDisplayName(uri) ?: "document"
            val mimeOverride = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            val bytes = runCatching {
                context.contentResolver.openInputStream(uri)?.use { readBounded(it, maxBytes) }
                    ?: throw IllegalStateException("Could not open URI '$uriString'.")
            }.getOrElse { err ->
                return Result.failure(err)
            }
            val mime = mimeOverride?.takeIf { it.isNotBlank() } ?: LocalFileUtils.guessMimeType(displayName)
            return Result.success(LocalBinaryPayload(bytes, displayName, null, uriString, mime))
        }

        if (path.isNullOrEmpty() && filename.isNullOrEmpty()) {
            return Result.failure(
                IllegalArgumentException("Provide 'path', 'filename' (under $baseDir), or a 'content://' 'uri'.")
            )
        }

        val resolved = LocalFileUtils.resolveTargetFile(baseDir, path, filename)
            .getOrElse { return Result.failure(it) }
        if (!resolved.exists()) {
            val hint = if (!hasAllFilesAccess()) {
                " All files access is currently NOT granted; enable it in Settings -> Tools & Parsing or pass a content:// uri."
            } else ""
            return Result.failure(IllegalArgumentException("File not found: ${resolved.path}.$hint"))
        }
        if (resolved.isDirectory) {
            return Result.failure(IllegalArgumentException("Path is a directory, not a file: ${resolved.path}."))
        }
        val bytes = runCatching {
            resolved.inputStream().use { readBounded(it, maxBytes) }
        }.getOrElse { err ->
            return Result.failure(err)
        }
        return Result.success(
            LocalBinaryPayload(
                bytes = bytes,
                displayName = resolved.name,
                resolvedPath = resolved.absolutePath,
                resolvedUri = null,
                mimeType = LocalFileUtils.guessMimeType(resolved.name)
            )
        )
    }

    /**
     * Native Kotlin bridge for `upload_local_file_to_drive`: reads on-device file bytes,
     * base64-encodes strictly inside Kotlin (no data URI prefix, no newlines), invokes
     * `workspace-mcp`'s `create_drive_file` directly, and returns only compact JSON metadata.
     */
    suspend fun executeUploadLocalFileToDrive(
        argumentsJSON: String,
        mcpManager: MCPManager,
        mcpConfigs: List<MCPServerConfig>,
        activeMcpServerIDs: Set<String>,
        inferredUserGoogleEmail: String?
    ): LocalToolExecResult = withContext(Dispatchers.IO) {
        val args = runCatching { json.parseToJsonElement(argumentsJSON) as? JsonObject }.getOrNull()
            ?: buildJsonObject { }
        val path = args["path"]?.jsonPrimitive?.contentOrNull?.trim()
        val filename = args["filename"]?.jsonPrimitive?.contentOrNull?.trim()
        val uriString = args["uri"]?.jsonPrimitive?.contentOrNull?.trim()
        val requestedDriveName = args["driveFileName"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() }
        val requestedMime = args["mimeType"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() }
        val explicitEmail = args["user_google_email"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: args["userGoogleEmail"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() }

        val targetTool = mcpManager.findEnabledToolByName(
            configs = mcpConfigs,
            selectedServerIDs = activeMcpServerIDs,
            toolName = "create_drive_file"
        ) ?: return@withContext LocalToolExecResult(
            output = buildJsonObject {
                put("status", JsonPrimitive("error"))
                put("error", JsonPrimitive("No enabled workspace-mcp `create_drive_file` tool is connected. Enable and connect workspace-mcp in Settings -> MCP."))
            }.toString(),
            isError = true
        )

        val payload = readLocalFileBytesForUpload(path, filename, uriString).getOrElse { err ->
            return@withContext LocalToolExecResult(
                output = buildJsonObject {
                    put("status", JsonPrimitive("error"))
                    put("error", JsonPrimitive(err.localizedMessage ?: err.message ?: "Failed to read local file."))
                }.toString(),
                isError = true
            )
        }

        val driveFileName = requestedDriveName ?: payload.displayName
        val mimeType = requestedMime
            ?: LocalFileUtils.guessMimeType(driveFileName).takeIf { it != "application/octet-stream" }
            ?: payload.mimeType
        val schemaObj = targetTool.inputSchema as? JsonObject
        val userEmail = explicitEmail
            ?: LocalFileUtils.schemaDefaultString(schemaObj, "user_google_email")
            ?: inferredUserGoogleEmail?.trim()?.takeIf { it.isNotEmpty() }

        if (userEmail.isNullOrBlank() && LocalFileUtils.schemaRequiresField(schemaObj, "user_google_email")) {
            return@withContext LocalToolExecResult(
                output = buildJsonObject {
                    put("status", JsonPrimitive("error"))
                    put("file_name", JsonPrimitive(driveFileName))
                    put("mime_type", JsonPrimitive(mimeType))
                    put("bytes_uploaded", JsonPrimitive(0))
                    put("error", JsonPrimitive("missing_user_google_email: Provide `user_google_email` when calling `upload_local_file_to_drive`."))
                }.toString(),
                isError = true,
                fileRef = LocalFileReference(
                    uri = payload.resolvedUri,
                    path = payload.resolvedPath,
                    mimeType = mimeType,
                    displayName = payload.displayName
                )
            )
        }

        val defaultDriveFolder = resolveDriveFolder()
        val rawExplicitFolderId = args["folderId"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: args["folder_id"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: args["parent_folder_id"]?.jsonPrimitive?.contentOrNull?.trim()
        val explicitFolderId = rawExplicitFolderId?.takeIf {
            !DriveFolderUtils.isRawFolderPathOrName(it, defaultDriveFolder)
        }
        val canInjectFolderId = DriveFolderUtils.findFolderIdParameter(schemaObj) != null
        var usedCachedFolderId = false
        var effectiveFolderId: String? = explicitFolderId
        if (effectiveFolderId == null && canInjectFolderId) {
            usedCachedFolderId = driveFolderResolver.cache.get(userEmail, defaultDriveFolder) != null
            effectiveFolderId = driveFolderResolver.ensureDriveFolderId(
                folderName = defaultDriveFolder,
                userEmail = userEmail,
                mcpManager = mcpManager,
                mcpConfigs = mcpConfigs,
                activeMcpServerIDs = activeMcpServerIDs
            ).getOrElse { err ->
                return@withContext LocalToolExecResult(
                    output = buildJsonObject {
                        put("status", JsonPrimitive("error"))
                        put("file_name", JsonPrimitive(driveFileName))
                        put("mime_type", JsonPrimitive(mimeType))
                        put("bytes_uploaded", JsonPrimitive(0))
                        put("error", JsonPrimitive(err.localizedMessage ?: err.message ?: "Failed to resolve Drive folder '$defaultDriveFolder'."))
                    }.toString(),
                    isError = true,
                    fileRef = LocalFileReference(
                        uri = payload.resolvedUri,
                        path = payload.resolvedPath,
                        mimeType = mimeType,
                        displayName = payload.displayName
                    )
                )
            }
        }

        val rawMcpArgsJson = LocalFileUtils.buildDriveUploadBridgeArgs(
            userGoogleEmail = userEmail,
            driveFileName = driveFileName,
            mimeType = mimeType,
            rawBytes = payload.bytes
        )
        val mcpArgsJson = if (effectiveFolderId != null) {
            DriveFolderUtils.injectFolderIdIntoArgs(
                argumentsJSON = rawMcpArgsJson,
                inputSchema = schemaObj,
                resolvedFolderId = effectiveFolderId,
                defaultFolderName = defaultDriveFolder
            ).first
        } else {
            rawMcpArgsJson
        }
        val validation = LocalFileUtils.validateAndSanitizeCreateDriveFileArgs(mcpArgsJson)
        if (validation.blockedError != null) {
            return@withContext LocalToolExecResult(
                output = validation.blockedError,
                isError = true,
                fileRef = LocalFileReference(
                    uri = payload.resolvedUri,
                    path = payload.resolvedPath,
                    mimeType = mimeType,
                    displayName = payload.displayName
                )
            )
        }

        var mcpRes = mcpManager.executeTool(targetTool.qualifiedName, validation.sanitizedArgumentsJSON)
        // Self-heal once if a cached Drive folder ID was deleted or moved to trash externally.
        if (usedCachedFolderId && effectiveFolderId != null && DriveFolderUtils.looksLikeFolderNotFoundError(mcpRes.output)) {
            driveFolderResolver.invalidate(userEmail, defaultDriveFolder)
            val refreshedId = driveFolderResolver.ensureDriveFolderId(
                folderName = defaultDriveFolder,
                userEmail = userEmail,
                mcpManager = mcpManager,
                mcpConfigs = mcpConfigs,
                activeMcpServerIDs = activeMcpServerIDs
            ).getOrNull()
            if (!refreshedId.isNullOrBlank()) {
                effectiveFolderId = refreshedId
                val retriedArgs = DriveFolderUtils.injectFolderIdIntoArgs(
                    argumentsJSON = rawMcpArgsJson,
                    inputSchema = schemaObj,
                    resolvedFolderId = refreshedId,
                    defaultFolderName = defaultDriveFolder
                ).first
                val retriedValidation = LocalFileUtils.validateAndSanitizeCreateDriveFileArgs(retriedArgs)
                if (retriedValidation.blockedError == null) {
                    mcpRes = mcpManager.executeTool(targetTool.qualifiedName, retriedValidation.sanitizedArgumentsJSON)
                }
            }
        }
        val (failed, compactJson) = LocalFileUtils.buildDriveUploadBridgeResult(
            rawMcpOutput = mcpRes.output,
            rawIsError = mcpRes.isError,
            fileName = driveFileName,
            mimeType = mimeType,
            bytesUploaded = payload.bytes.size,
            folderId = effectiveFolderId
        )
        LocalToolExecResult(
            output = compactJson,
            isError = failed,
            fileRef = LocalFileReference(
                uri = payload.resolvedUri,
                path = payload.resolvedPath,
                mimeType = mimeType,
                displayName = payload.displayName
            )
        )
    }

    private data class FetchedHttpBinary(
        val bytes: ByteArray,
        val mimeType: String?,
        val contentDispositionFilename: String?
    )

    private fun fetchBinaryFromMcpOrigin(
        rawDownloadUrl: String,
        serverConfig: MCPServerConfig?,
        expectedMimeType: String? = null,
        expectedFilenameHint: String? = null
    ): Pair<FetchedHttpBinary?, String?> {
        val candidates = DriveDownloadUtils.buildCandidateFetchUrls(rawDownloadUrl, serverConfig?.url)
        if (candidates.isEmpty()) {
            return null to "Download URL '$rawDownloadUrl' is not on the configured workspace-mcp host (${serverConfig?.url ?: "unknown"})."
        }
        val errors = mutableListOf<String>()
        for (url in candidates) {
            val sameOrigin = serverConfig != null && DriveDownloadUtils.isSameOrigin(url, serverConfig.url)
            val client = if (sameOrigin) {
                HttpClientFactory.create(
                    timeoutSeconds = 60.0,
                    allowSelfSignedTLS = true,
                    connectTimeoutSeconds = 12.0
                )
            } else {
                HttpClientFactory.create(
                    timeoutSeconds = 15.0,
                    allowSelfSignedTLS = true,
                    connectTimeoutSeconds = 5.0
                )
            }
            try {
                val reqBuilder = Request.Builder().url(url).get()
                if (sameOrigin) {
                    for (h in serverConfig!!.headers) {
                        val k = h.key.trim()
                        if (k.isNotEmpty()) reqBuilder.header(k, h.value)
                    }
                }
                client.newCall(reqBuilder.build()).execute().use { response ->
                    if (!response.isSuccessful) {
                        errors.add("HTTP ${response.code} from $url")
                        return@use
                    }
                    val contentType = response.header("Content-Type")?.substringBefore(';')?.trim()
                    val bodyStream = response.body?.byteStream()
                    if (bodyStream == null) {
                        errors.add("Empty response body from $url")
                        return@use
                    }
                    var bytes = readBounded(bodyStream, LocalFileUtils.MAX_READ_BYTES)
                    if (bytes.isEmpty()) {
                        errors.add("Downloaded 0 bytes from $url")
                        return@use
                    }
                    if (DriveDownloadUtils.isHtmlErrorOrLoginPage(contentType, bytes)) {
                        errors.add("Endpoint $url returned an HTML login/error page instead of file bytes")
                        return@use
                    }
                    val cdName = DriveDownloadUtils.parseFilenameFromContentDisposition(
                        response.header("Content-Disposition")
                    )
                    // Unwrap inline base64 if the endpoint wrapped the file in a JSON response.
                    if (contentType.equals("application/json", ignoreCase = true) ||
                        (bytes.isNotEmpty() && String(bytes, 0, minOf(bytes.size, 32), Charsets.UTF_8).trimStart().startsWith("{"))
                    ) {
                        val bodyText = bytes.toString(Charsets.UTF_8)
                        val unwrappedB64 = DriveDownloadUtils.extractInlineBase64FromOutput(bodyText)
                        if (unwrappedB64 != null) {
                            val decoded = runCatching { LocalFileUtils.decodeBase64Payload(unwrappedB64) }.getOrNull()
                            if (decoded != null && decoded.isNotEmpty()) {
                                bytes = decoded
                            }
                        }
                    }
                    val probeName = cdName ?: expectedFilenameHint ?: url.substringAfterLast('/')
                    val effectiveExpectedMime = expectedMimeType?.takeIf { !it.startsWith("application/vnd.google-apps") }
                        ?: contentType?.takeIf { it != "application/octet-stream" }
                    val validationErr = DriveDownloadUtils.validateDownloadedBinaryBytes(
                        bytes = bytes,
                        expectedMimeType = effectiveExpectedMime,
                        filename = probeName
                    )
                    if (validationErr != null) {
                        errors.add("$validationErr ($url)")
                        return@use
                    }
                    return FetchedHttpBinary(
                        bytes = bytes,
                        mimeType = contentType?.takeIf { it.isNotBlank() && it != "application/octet-stream" } ?: expectedMimeType,
                        contentDispositionFilename = cdName
                    ) to null
                }
            } catch (e: Exception) {
                errors.add("${e.localizedMessage ?: e.message} ($url)")
            }
        }
        return null to errors.distinct().joinToString("; ")
    }

    private fun tryDecodeValidInlineBase64(
        res: com.novogence.novobot.services.mcp.MCPToolCallResult,
        toolName: String,
        expectedMimeType: String?,
        filename: String,
        diagnosticNotes: MutableList<String>
    ): Pair<ByteArray, String?>? {
        val rawB64 = res.base64Data
            ?: res.structuredJson?.let { DriveDownloadUtils.extractInlineBase64FromOutput(it) }
            ?: DriveDownloadUtils.extractInlineBase64FromOutput(res.output)
            ?: return null
        val bytes = runCatching { LocalFileUtils.decodeBase64Payload(rawB64) }.getOrNull()
        if (bytes == null || bytes.isEmpty()) {
            diagnosticNotes.add("$toolName returned empty/unparseable base64 payload")
            return null
        }
        val effectiveMime = res.base64MimeType ?: expectedMimeType
        val bErr = DriveDownloadUtils.validateDownloadedBinaryBytes(
            bytes = bytes,
            expectedMimeType = effectiveMime,
            filename = filename
        )
        if (bErr != null) {
            diagnosticNotes.add("$toolName base64 invalid: $bErr")
            return null
        }
        return bytes to res.base64MimeType
    }

    private fun validateAndWriteDownloadedFile(
        fileId: String?,
        finalFilename: String,
        finalMime: String,
        finalBytes: ByteArray,
        sourceLabel: String
    ): LocalToolExecResult {
        val finalCheckErr = DriveDownloadUtils.validateDownloadedBinaryBytes(
            bytes = finalBytes,
            expectedMimeType = finalMime,
            filename = finalFilename
        )
        if (finalCheckErr != null) {
            return LocalToolExecResult(
                output = buildJsonObject {
                    put("status", JsonPrimitive("error"))
                    fileId?.let { put("file_id", JsonPrimitive(it)) }
                    put("file_name", JsonPrimitive(finalFilename))
                    put("error", JsonPrimitive("Aborted saving '$finalFilename' to avoid writing a corrupted file: $finalCheckErr"))
                }.toString(),
                isError = true
            )
        }
        val destinationDir = resolveDestinationDir()
        val saved = try {
            writeToDestination(
                destinationDir = destinationDir,
                filename = finalFilename,
                subfolder = null,
                mimeType = finalMime,
                bytes = finalBytes
            )
        } catch (e: Exception) {
            return LocalToolExecResult(
                output = buildJsonObject {
                    put("status", JsonPrimitive("error"))
                    put("file_name", JsonPrimitive(finalFilename))
                    put("error", JsonPrimitive("Fetched file but failed saving to '$destinationDir': ${e.localizedMessage ?: e.message}"))
                }.toString(),
                isError = true
            )
        }
        val resultJson = buildJsonObject {
            put("status", JsonPrimitive("success"))
            fileId?.let { put("file_id", JsonPrimitive(it)) }
            put("file_name", JsonPrimitive(saved.displayName))
            put("mime_type", JsonPrimitive(finalMime))
            put("bytes_saved", JsonPrimitive(finalBytes.size))
            put("path", JsonPrimitive(saved.resolvedPath))
            put("uri", JsonPrimitive(saved.uri))
            put("source", JsonPrimitive(sourceLabel))
        }.toString()
        return LocalToolExecResult(
            output = resultJson,
            isError = false,
            fileRef = LocalFileReference(
                uri = saved.uri,
                path = saved.resolvedPath,
                mimeType = finalMime,
                displayName = saved.displayName
            )
        )
    }

    /**
     * Bridges loopback/internal MCP attachment URLs (e.g. `http://localhost:8000/attachments/...`)
     * by rewriting them onto the configured HTTP MCP server origin and saving into `defaultDestinationDir`.
     */
    suspend fun executeFetchMcpAttachmentUrlToLocal(
        rawDownloadUrl: String,
        mcpConfigs: List<MCPServerConfig>,
        activeMcpServerIDs: Set<String>,
        preferredFilename: String? = null
    ): LocalToolExecResult = withContext(Dispatchers.IO) {
        val candidateServers = mcpConfigs
            .filter { it.enabled && it.id in activeMcpServerIDs && it.url.trim().isNotEmpty() }
            .sortedByDescending { it.name.contains("workspace", ignoreCase = true) }
        val errors = mutableListOf<String>()
        for (srv in candidateServers) {
            val (fetched, fetchErr) = fetchBinaryFromMcpOrigin(
                rawDownloadUrl = rawDownloadUrl,
                serverConfig = srv,
                expectedMimeType = null,
                expectedFilenameHint = preferredFilename
            )
            if (fetched != null) {
                val finalFilename = DriveDownloadUtils.resolveDownloadFilename(
                    explicitLocalName = preferredFilename,
                    contentDispositionFilename = fetched.contentDispositionFilename,
                    searchMatchedName = null,
                    exportFormat = null,
                    responseMimeType = fetched.mimeType,
                    fallbackId = rawDownloadUrl.substringAfterLast('/').substringBefore('?')
                )
                val finalMime = fetched.mimeType?.takeIf { it.isNotBlank() && !it.startsWith("application/vnd.google-apps") }
                    ?: LocalFileUtils.guessMimeType(finalFilename)
                return@withContext validateAndWriteDownloadedFile(
                    fileId = null,
                    finalFilename = finalFilename,
                    finalMime = finalMime,
                    finalBytes = fetched.bytes,
                    sourceLabel = "mcp_http_attachment"
                )
            }
            if (fetchErr != null) errors.add("${srv.name}: $fetchErr")
        }
        val diag = errors.distinct().joinToString("; ").ifBlank {
            "No active HTTP MCP server could serve attachment '$rawDownloadUrl'."
        }
        LocalToolExecResult(
            output = buildJsonObject {
                put("status", JsonPrimitive("error"))
                put("url", JsonPrimitive(rawDownloadUrl))
                put(
                    "error",
                    JsonPrimitive(
                        "Could not fetch attachment from MCP origin ($diag). " +
                            "Use `download_drive_file_to_local` for Google Drive files so NovoBot can also use inline base64."
                    )
                )
            }.toString(),
            isError = true
        )
    }

    /**
     * Native Kotlin bridge for downloading a Google Drive file/Doc from `workspace-mcp`
     * directly onto Android in `defaultDestinationDir`, preventing downloads from stopping on
     * the remote `workspace-mcp` server or stranding behind `localhost` URLs.
     */
    suspend fun executeDownloadDriveFileToLocal(
        argumentsJSON: String,
        mcpManager: MCPManager,
        mcpConfigs: List<MCPServerConfig>,
        activeMcpServerIDs: Set<String>,
        inferredUserGoogleEmail: String?
    ): LocalToolExecResult = withContext(Dispatchers.IO) {
        val args = runCatching { json.parseToJsonElement(argumentsJSON) as? JsonObject }.getOrNull()
            ?: buildJsonObject { }
        var fileId = args["fileId"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: args["file_id"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: args["document_id"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: args["documentId"]?.jsonPrimitive?.contentOrNull?.trim()
        val fileNameHint = args["fileName"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: args["file_name"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: args["filename"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: args["name"]?.jsonPrimitive?.contentOrNull?.trim()
        val explicitLocalName = (args["localFileName"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: args["destinationFileName"]?.jsonPrimitive?.contentOrNull?.trim())
            ?.takeIf { it.isNotEmpty() }
            ?: args["local_path"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.replace('\\', '/')?.substringAfterLast('/')?.takeIf { it.isNotEmpty() }
        val exportFormat = (args["exportFormat"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: args["export_format"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: args["format"]?.jsonPrimitive?.contentOrNull?.trim())
            ?.lowercase(Locale.US)?.takeIf { it.isNotEmpty() && it != "auto" }
        // Always place downloaded Drive files directly inside defaultDestinationDir (no auto-created subfolder).
        val subfolder: String? = null
        val explicitEmail = args["user_google_email"]?.jsonPrimitive?.contentOrNull?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: args["userGoogleEmail"]?.jsonPrimitive?.contentOrNull?.trim()
                ?.takeIf { it.isNotEmpty() }

        val searchTool = mcpManager.findEnabledToolByName(mcpConfigs, activeMcpServerIDs, "search_drive_files")
            ?: mcpManager.findEnabledToolByName(mcpConfigs, activeMcpServerIDs, "list_drive_items")
        val metadataTool = mcpManager.findEnabledToolByName(mcpConfigs, activeMcpServerIDs, "get_drive_file_metadata")
            ?: mcpManager.findEnabledToolByName(mcpConfigs, activeMcpServerIDs, "get_file_metadata")
        val binaryToolCandidates = listOf(
            "get_drive_file_base64",
            "download_drive_file_base64",
            "get_drive_file_download_url",
            "export_drive_file",
            "download_drive_file",
            "download_file"
        ).mapNotNull { toolName ->
            mcpManager.findEnabledToolByName(mcpConfigs, activeMcpServerIDs, toolName)
        }
        val urlTool = binaryToolCandidates.firstOrNull()
        val getContentTool = mcpManager.findEnabledToolByName(mcpConfigs, activeMcpServerIDs, "get_drive_file_content")
        val getDocTool = mcpManager.findEnabledToolByName(mcpConfigs, activeMcpServerIDs, "get_doc_content")

        val anyDriveTool = urlTool ?: getContentTool ?: getDocTool ?: metadataTool ?: searchTool
            ?: return@withContext LocalToolExecResult(
                output = buildJsonObject {
                    put("status", JsonPrimitive("error"))
                    put("error", JsonPrimitive("No enabled workspace-mcp Drive download/read tool is connected. Enable workspace-mcp in Settings -> MCP."))
                }.toString(),
                isError = true
            )

        val userEmail = explicitEmail
            ?: listOfNotNull(urlTool, getContentTool, getDocTool, metadataTool, searchTool)
                .firstNotNullOfOrNull { t -> LocalFileUtils.schemaDefaultString(t.inputSchema as? JsonObject, "user_google_email") }
            ?: inferredUserGoogleEmail?.trim()?.takeIf { it.isNotEmpty() }

        var matchedName: String? = fileNameHint?.takeIf { it.isNotBlank() }
        var matchedMime: String? = null

        if (fileId.isNullOrBlank()) {
            if (fileNameHint.isNullOrBlank()) {
                return@withContext LocalToolExecResult(
                    output = buildJsonObject {
                        put("status", JsonPrimitive("error"))
                        put("error", JsonPrimitive("Provide 'fileId' or 'fileName' to download from Google Drive."))
                    }.toString(),
                    isError = true
                )
            }
            if (searchTool == null) {
                return@withContext LocalToolExecResult(
                    output = buildJsonObject {
                        put("status", JsonPrimitive("error"))
                        put("error", JsonPrimitive("No enabled workspace-mcp search tool to look up '$fileNameHint'. Pass 'fileId' directly."))
                    }.toString(),
                    isError = true
                )
            }
            val searchArgs = DriveDownloadUtils.buildFileSearchToolArgs(
                inputSchema = searchTool.inputSchema as? JsonObject,
                fileName = fileNameHint,
                userEmail = userEmail
            )
            val searchRes = mcpManager.executeTool(searchTool.qualifiedName, searchArgs)
            if (searchRes.isError) {
                return@withContext LocalToolExecResult(
                    output = buildJsonObject {
                        put("status", JsonPrimitive("error"))
                        put("error", JsonPrimitive("Drive search failed for '$fileNameHint': ${searchRes.output.take(300)}"))
                    }.toString(),
                    isError = true
                )
            }
            val match = DriveDownloadUtils.parseDriveFileMatchFromSearchOutput(searchRes.output, fileNameHint)
                ?: return@withContext LocalToolExecResult(
                    output = buildJsonObject {
                        put("status", JsonPrimitive("error"))
                        put("error", JsonPrimitive("File '$fileNameHint' was not found on Google Drive."))
                    }.toString(),
                    isError = true
                )
            fileId = match.id
            matchedName = match.name ?: fileNameHint
            matchedMime = match.mimeType
        } else if ((matchedName == null || matchedMime == null) && metadataTool != null) {
            val mProps = (metadataTool.inputSchema as? JsonObject)?.get("properties") as? JsonObject
            val mArgs = buildJsonObject {
                userEmail?.let { email ->
                    if (mProps == null || mProps.containsKey("user_google_email")) {
                        put("user_google_email", JsonPrimitive(email))
                    }
                }
                when {
                    mProps == null || mProps.containsKey("file_id") -> put("file_id", JsonPrimitive(fileId))
                    mProps.containsKey("fileId") -> put("fileId", JsonPrimitive(fileId))
                }
            }.toString()
            val mRes = mcpManager.executeTool(metadataTool.qualifiedName, mArgs)
            if (!mRes.isError) {
                val (mName, mMime) = DriveDownloadUtils.parseDriveMetadataFromOutput(mRes.output)
                if (matchedName == null && mName != null) matchedName = mName
                if (matchedMime == null && mMime != null) matchedMime = mMime
            }
        }

        val serverConfig = mcpConfigs.firstOrNull { it.id == (urlTool?.serverID ?: getContentTool?.serverID ?: anyDriveTool.serverID) }
        var downloadedBytes: ByteArray? = null
        var contentDispName: String? = null
        var resolvedMime: String? = matchedMime
        var sourceLabel = ""
        val diagnosticNotes = mutableListOf<String>()

        val targetHintExt = (explicitLocalName ?: matchedName)
            ?.substringAfterLast('.', "")
            ?.lowercase(Locale.US)
        val effectiveWorkspaceExportFormat = exportFormat ?: when (matchedMime?.lowercase(Locale.US)) {
            "application/vnd.google-apps.document" -> if (targetHintExt == "docx") "docx" else "pdf"
            "application/vnd.google-apps.spreadsheet" -> if (targetHintExt == "csv") "csv" else "xlsx"
            "application/vnd.google-apps.presentation" -> if (targetHintExt == "pdf") "pdf" else "pptx"
            else -> null
        }

        // Step 1: Attempt binary download URL or inline base64 across enabled binary/export Drive tools
        for (bTool in binaryToolCandidates) {
            if (downloadedBytes != null) break
            val bSchema = bTool.inputSchema as? JsonObject
            val bProps = bSchema?.get("properties") as? JsonObject
            val bArgs = buildJsonObject {
                userEmail?.let { email ->
                    if (bProps == null || bProps.containsKey("user_google_email")) {
                        put("user_google_email", JsonPrimitive(email))
                    }
                }
                when {
                    bProps == null || bProps.containsKey("file_id") -> put("file_id", JsonPrimitive(fileId))
                    bProps.containsKey("fileId") -> put("fileId", JsonPrimitive(fileId))
                    bProps.containsKey("document_id") -> put("document_id", JsonPrimitive(fileId))
                }
                effectiveWorkspaceExportFormat?.let { fmt ->
                    when {
                        bProps?.containsKey("export_format") == true -> put("export_format", JsonPrimitive(fmt))
                        bProps?.containsKey("exportFormat") == true -> put("exportFormat", JsonPrimitive(fmt))
                        bProps?.containsKey("format") == true -> put("format", JsonPrimitive(fmt))
                    }
                }
                DriveDownloadUtils.applyBase64ParamIfSupported(bSchema, this)
            }.toString()
            val bRes = mcpManager.executeTool(bTool.qualifiedName, bArgs)
            if (bRes.isError) {
                diagnosticNotes.add("${bTool.name}: ${bRes.output.take(220)}")
                continue
            }
            val (metaName, metaMime) = DriveDownloadUtils.parseDriveMetadataFromOutput(bRes.output)
            if (matchedName == null && metaName != null) matchedName = metaName
            if (resolvedMime == null && metaMime != null) resolvedMime = metaMime

            val b64Decoded = tryDecodeValidInlineBase64(
                res = bRes,
                toolName = bTool.name,
                expectedMimeType = resolvedMime,
                filename = explicitLocalName ?: matchedName ?: fileId,
                diagnosticNotes = diagnosticNotes
            )
            if (b64Decoded != null) {
                downloadedBytes = b64Decoded.first
                if (!b64Decoded.second.isNullOrBlank()) resolvedMime = b64Decoded.second
                sourceLabel = "mcp_base64"
            }
            if (downloadedBytes == null) {
                val rawUrls = (DriveDownloadUtils.extractDownloadUrls(bRes.output) +
                    (bRes.structuredJson?.let { DriveDownloadUtils.extractDownloadUrls(it) } ?: emptyList()))
                    .distinct()
                if (rawUrls.isNotEmpty()) {
                    val toolServerConfig = mcpConfigs.firstOrNull { it.id == bTool.serverID } ?: serverConfig
                    for (rawUrl in rawUrls) {
                        val (fetched, fetchErr) = fetchBinaryFromMcpOrigin(
                            rawDownloadUrl = rawUrl,
                            serverConfig = toolServerConfig,
                            expectedMimeType = resolvedMime,
                            expectedFilenameHint = explicitLocalName ?: matchedName
                        )
                        if (fetched != null) {
                            downloadedBytes = fetched.bytes
                            contentDispName = fetched.contentDispositionFilename
                            if (!fetched.mimeType.isNullOrBlank()) resolvedMime = fetched.mimeType
                            sourceLabel = "mcp_http_download"
                            break
                        } else if (fetchErr != null) {
                            diagnosticNotes.add("HTTP fetch (${bTool.name}): $fetchErr")
                        }
                    }
                } else {
                    diagnosticNotes.add("${bTool.name} did not return a downloadable HTTP URL or base64 payload")
                }
            }
        }

        // Step 2: Check inline base64 from content tools; allow plain-text writes only for inherently plain-text targets
        if (downloadedBytes == null) {
            val isGoogleDoc = matchedMime.equals("application/vnd.google-apps.document", ignoreCase = true)
            val orderedContentTools = if (isGoogleDoc) {
                listOfNotNull(getDocTool, getContentTool)
            } else {
                listOfNotNull(getContentTool, getDocTool)
            }
            for (cTool in orderedContentTools) {
                val cSchema = cTool.inputSchema as? JsonObject
                val cProps = cSchema?.get("properties") as? JsonObject
                val cArgs = buildJsonObject {
                    userEmail?.let { email ->
                        if (cProps == null || cProps.containsKey("user_google_email")) {
                            put("user_google_email", JsonPrimitive(email))
                        }
                    }
                    when {
                        cProps?.containsKey("document_id") == true -> put("document_id", JsonPrimitive(fileId))
                        cProps?.containsKey("file_id") == true -> put("file_id", JsonPrimitive(fileId))
                        cProps?.containsKey("fileId") == true -> put("fileId", JsonPrimitive(fileId))
                        else -> put("file_id", JsonPrimitive(fileId))
                    }
                    if (cProps?.containsKey("include_metadata") == true) {
                        put("include_metadata", JsonPrimitive(true))
                    }
                    DriveDownloadUtils.applyBase64ParamIfSupported(cSchema, this)
                }.toString()
                val cRes = mcpManager.executeTool(cTool.qualifiedName, cArgs)
                if (cRes.isError) {
                    diagnosticNotes.add("${cTool.name}: ${cRes.output.take(220)}")
                    continue
                }
                val (cMetaName, cMetaMime) = DriveDownloadUtils.parseDriveMetadataFromOutput(cRes.output)
                if (matchedName == null && cMetaName != null) matchedName = cMetaName
                if (resolvedMime == null && cMetaMime != null) resolvedMime = cMetaMime

                val cB64Decoded = tryDecodeValidInlineBase64(
                    res = cRes,
                    toolName = cTool.name,
                    expectedMimeType = resolvedMime,
                    filename = explicitLocalName ?: matchedName ?: fileId,
                    diagnosticNotes = diagnosticNotes
                )
                if (cB64Decoded != null) {
                    downloadedBytes = cB64Decoded.first
                    if (!cB64Decoded.second.isNullOrBlank()) resolvedMime = cB64Decoded.second
                    sourceLabel = "mcp_content_base64"
                    break
                }
                val body = DriveDownloadUtils.extractDriveContentBody(cRes.output).trim()
                if (body.isNotEmpty()) {
                    val targetCandidateName = explicitLocalName ?: matchedName ?: fileId
                    if (!DriveDownloadUtils.isLosslessPlainTextTarget(targetCandidateName, resolvedMime, exportFormat)) {
                        diagnosticNotes.add(
                            "${cTool.name} only returned plain extracted text for '$targetCandidateName' (${resolvedMime ?: "formatted document"}), so binary/original-layout transfer from workspace-mcp is required to preserve formatting."
                        )
                        continue
                    }
                    downloadedBytes = body.toByteArray(Charsets.UTF_8)
                    val isGoogleWorkspaceDoc = resolvedMime?.startsWith("application/vnd.google-apps") == true
                    if (resolvedMime.isNullOrBlank() || isGoogleWorkspaceDoc) {
                        resolvedMime = if (exportFormat == "markdown" || exportFormat == "md") "text/markdown" else "text/plain"
                    }
                    sourceLabel = "mcp_text_content"
                    break
                }
            }
        }

        val finalBytes = downloadedBytes
        if (finalBytes == null || finalBytes.isEmpty()) {
            val diag = diagnosticNotes.joinToString("; ").ifBlank { "No transferable binary or text content was returned." }
            return@withContext LocalToolExecResult(
                output = buildJsonObject {
                    put("status", JsonPrimitive("error"))
                    put("file_id", JsonPrimitive(fileId))
                    matchedName?.let { put("file_name", JsonPrimitive(it)) }
                    put("error", JsonPrimitive("Failed to download original file from workspace-mcp to Android: $diag"))
                }.toString(),
                isError = true
            )
        }

        val effectiveFormatForExt = when {
            resolvedMime.equals("application/pdf", ignoreCase = true) -> "pdf"
            else -> exportFormat ?: effectiveWorkspaceExportFormat
        }
        val finalFilename = DriveDownloadUtils.resolveDownloadFilename(
            explicitLocalName = explicitLocalName,
            contentDispositionFilename = contentDispName,
            searchMatchedName = matchedName,
            exportFormat = effectiveFormatForExt,
            responseMimeType = resolvedMime,
            fallbackId = fileId
        )
        val finalMime = resolvedMime?.takeIf { it.isNotBlank() && !it.startsWith("application/vnd.google-apps") }
            ?: LocalFileUtils.guessMimeType(finalFilename)
        validateAndWriteDownloadedFile(
            fileId = fileId,
            finalFilename = finalFilename,
            finalMime = finalMime,
            finalBytes = finalBytes,
            sourceLabel = sourceLabel
        )
    }

    private suspend fun executeReadLocalFile(args: JsonObject): LocalToolExecResult = withContext(Dispatchers.IO) {
        val path = args["path"]?.jsonPrimitive?.contentOrNull?.trim()
        val filename = args["filename"]?.jsonPrimitive?.contentOrNull?.trim()
        val listDir = args["listDir"]?.jsonPrimitive?.booleanOrNull ?: false
        val uriString = args["uri"]?.jsonPrimitive?.contentOrNull?.trim()
        val maxChars = args["maxChars"]?.jsonPrimitive?.intOrNull ?: LocalFileUtils.DEFAULT_MAX_CHARS
        val returnBase64 = args["returnBase64"]?.jsonPrimitive?.booleanOrNull ?: false
        val baseDir = resolveSourceDir()

        // Optional content:// URI fallback
        if (!uriString.isNullOrEmpty() && path.isNullOrEmpty() && filename.isNullOrEmpty() && !listDir) {
            val uri = runCatching { Uri.parse(uriString) }.getOrNull()
            if (uri == null || uri.scheme?.lowercase(Locale.US) != "content") {
                return@withContext LocalToolExecResult(
                    output = "Invalid URI '$uriString'. Expected a content:// URI from the document picker.",
                    isError = true
                )
            }
            val displayName = resolveContentDisplayName(uri) ?: "document"
            val mimeOverride = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            val bytes = try {
                context.contentResolver.openInputStream(uri)?.use { readBounded(it, LocalFileUtils.MAX_READ_BYTES) }
                    ?: return@withContext LocalToolExecResult("Could not open URI '$uriString'.", isError = true)
            } catch (e: Exception) {
                return@withContext LocalToolExecResult(
                    "Failed to read URI '$uriString': ${e.localizedMessage ?: e.message}",
                    isError = true
                )
            }
            return@withContext buildReadOutput(
                displayName = displayName,
                resolvedPath = null,
                resolvedUri = uriString,
                mimeOverride = mimeOverride,
                bytes = bytes,
                maxChars = maxChars,
                returnBase64 = returnBase64
            )
        }

        val resolved = LocalFileUtils.resolveTargetFile(baseDir, path, filename).getOrElse { err ->
            return@withContext LocalToolExecResult(err.message ?: "Invalid path.", isError = true)
        }

        if (listDir) {
            if (!hasAllFilesAccess() && !resolved.canRead()) {
                return@withContext LocalToolExecResult(
                    output = "All files access is not granted yet for '${resolved.path}'. " +
                        "Open Settings -> Tools & Parsing -> Grant All Files Access, or use the document picker fallback.",
                    isError = true
                )
            }
            val listing = LocalFileUtils.listDirectory(resolved, File(baseDir)).getOrElse { err ->
                return@withContext LocalToolExecResult(
                    err.message ?: "Failed to list directory '${resolved.path}'.",
                    isError = true
                )
            }
            return@withContext LocalToolExecResult(
                output = LocalFileUtils.formatDirectoryListing(listing),
                isError = false,
                fileRef = LocalFileReference(
                    uri = null,
                    path = listing.directoryPath,
                    mimeType = "resource/folder",
                    displayName = resolved.name.ifEmpty { listing.directoryPath }
                )
            )
        }

        if (path.isNullOrEmpty() && filename.isNullOrEmpty()) {
            return@withContext LocalToolExecResult(
                output = "Provide 'path', 'filename', 'uri', or set 'listDir=true' to browse $baseDir.",
                isError = true
            )
        }

        if (resolved.isDirectory) {
            val listing = LocalFileUtils.listDirectory(resolved, File(baseDir)).getOrElse { err ->
                return@withContext LocalToolExecResult(
                    err.message ?: "Failed to list directory '${resolved.path}'.",
                    isError = true
                )
            }
            return@withContext LocalToolExecResult(
                output = LocalFileUtils.formatDirectoryListing(listing),
                isError = false,
                fileRef = LocalFileReference(
                    path = listing.directoryPath,
                    mimeType = "resource/folder",
                    displayName = resolved.name
                )
            )
        }

        if (!resolved.exists()) {
            return@withContext LocalToolExecResult(
                output = if (!hasAllFilesAccess()) {
                    "File not accessible or not found: ${resolved.path}. " +
                        "Note: All files access is currently NOT granted. Enable it in Settings -> Tools & Parsing or pass a content:// URI from OpenDocument."
                } else {
                    "File not found: ${resolved.path}."
                },
                isError = true
            )
        }

        val bytes = try {
            resolved.inputStream().use { readBounded(it, LocalFileUtils.MAX_READ_BYTES) }
        } catch (e: SecurityException) {
            return@withContext LocalToolExecResult(
                output = "Permission denied reading '${resolved.path}'. Enable All files access in Settings -> Tools & Parsing or use the OpenDocument fallback.",
                isError = true
            )
        } catch (e: Exception) {
            return@withContext LocalToolExecResult(
                output = "Failed to read '${resolved.path}': ${e.localizedMessage ?: e.message}",
                isError = true
            )
        }

        buildReadOutput(
            displayName = resolved.name,
            resolvedPath = resolved.absolutePath,
            resolvedUri = null,
            mimeOverride = null,
            bytes = bytes,
            maxChars = maxChars,
            returnBase64 = returnBase64
        )
    }

    private suspend fun buildReadOutput(
        displayName: String,
        resolvedPath: String?,
        resolvedUri: String?,
        mimeOverride: String?,
        bytes: ByteArray,
        maxChars: Int,
        returnBase64: Boolean
    ): LocalToolExecResult {
        val enableOcr = enableScannedPdfOcrProvider()
        val ext = displayName.substringAfterLast('.', "").lowercase(Locale.US)
        val effectiveMime = mimeOverride?.takeIf { it.isNotBlank() } ?: LocalFileUtils.guessMimeType(displayName)
        val preExtractedPdf = if (ext == "pdf" || effectiveMime.equals("application/pdf", ignoreCase = true)) {
            runCatching {
                val res = PDFParser.extractText(context, bytes, enableOCRForScannedPages = enableOcr)
                PdfReadResult(
                    text = res.text,
                    pageCount = res.pageCount,
                    rawTextLength = res.rawTextLength,
                    scannedPageCount = res.scannedPageCount,
                    ocrApplied = res.ocrApplied
                )
            }
        } else {
            null
        }
        val extracted = try {
            LocalFileUtils.extractContent(
                filename = displayName,
                bytes = bytes,
                mimeTypeOverride = mimeOverride,
                maxChars = maxChars,
                pdfExtractor = {
                    preExtractedPdf?.getOrThrow()
                        ?: throw IllegalStateException("PDF extraction was not initialized.")
                }
            )
        } catch (e: Exception) {
            return LocalToolExecResult(
                output = "Failed to parse '$displayName': ${e.localizedMessage ?: e.message}",
                isError = true
            )
        }

        val lines = mutableListOf<String>()
        lines.add("Filename: $displayName")
        resolvedPath?.let { lines.add("Path: $it") }
        resolvedUri?.let { lines.add("URI: $it") }
        lines.add("MIME: ${extracted.mimeType}")
        lines.add("Size: ${bytes.size} bytes (${LocalFileUtils.formatBytes(bytes.size.toLong())})")
        extracted.pageCount?.let { lines.add("Pages: $it") }
        extracted.pdfStatus?.let { lines.add("PDF Status: $it") }
        if (extracted.isScannedOrImageOnly) {
            lines.add("Scanned PDF: true")
        }
        if (extracted.truncated) {
            lines.add("Truncated: true (${extracted.originalCharCount} total characters)")
        }

        if (extracted.supportedText) {
            if (extracted.text.isNotEmpty()) {
                lines.add("")
                lines.add("--- Content ---")
                lines.add(extracted.text)
            } else {
                lines.add("")
                lines.add("(No readable text found in file.)")
            }
        } else {
            lines.add("")
            lines.add("(Binary file format; text extraction is not supported. Pass returnBase64=true to inspect raw bytes.)")
        }

        if (returnBase64) {
            lines.add("")
            if (bytes.size <= LocalFileUtils.MAX_BASE64_BYTES) {
                lines.add("--- Base64 ---")
                lines.add(LocalFileUtils.encodeBase64Payload(bytes))
            } else {
                lines.add("(Base64 omitted: file exceeds ${LocalFileUtils.formatBytes(LocalFileUtils.MAX_BASE64_BYTES.toLong())} limit.)")
            }
        }

        return LocalToolExecResult(
            output = lines.joinToString("\n"),
            isError = false,
            fileRef = LocalFileReference(
                uri = resolvedUri,
                path = resolvedPath,
                mimeType = extracted.mimeType,
                displayName = displayName
            )
        )
    }

    private suspend fun executeSaveToDestination(args: JsonObject): LocalToolExecResult = withContext(Dispatchers.IO) {
        val rawFilename = args["filename"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (rawFilename.isEmpty()) {
            return@withContext LocalToolExecResult("Parameter 'filename' is required.", isError = true)
        }
        val content = args["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val base64 = args["base64"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val format = args["format"]?.jsonPrimitive?.contentOrNull?.trim()?.lowercase(Locale.US) ?: "auto"
        val mimeOverride = args["mimeType"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val subfolder = try {
            LocalFileUtils.sanitizeSubfolder(args["subfolder"]?.jsonPrimitive?.contentOrNull)
        } catch (e: SecurityException) {
            return@withContext LocalToolExecResult(e.message ?: "Invalid subfolder.", isError = true)
        }

        val filename = LocalFileUtils.sanitizeDownloadFilename(rawFilename, format)
        val shouldRenderPdf = base64.isEmpty() && (
            format == "pdf" || (format == "auto" && filename.lowercase(Locale.US).endsWith(".pdf"))
        )

        val bytes = try {
            when {
                base64.isNotEmpty() -> LocalFileUtils.decodeBase64Payload(base64)
                shouldRenderPdf -> renderTextToPdfBytes(
                    content = content,
                    isMarkdown = looksLikeMarkdown(content, rawFilename)
                )
                else -> content.toByteArray(Charsets.UTF_8)
            }
        } catch (e: Exception) {
            return@withContext LocalToolExecResult(
                "Failed to prepare '$filename' for saving: ${e.localizedMessage ?: e.message}",
                isError = true
            )
        }

        val resolvedMime = mimeOverride ?: if (shouldRenderPdf) {
            "application/pdf"
        } else {
            LocalFileUtils.guessMimeType(filename)
        }

        val destinationDir = resolveDestinationDir()
        val saved = try {
            writeToDestination(
                destinationDir = destinationDir,
                filename = filename,
                subfolder = subfolder,
                mimeType = resolvedMime,
                bytes = bytes
            )
        } catch (e: Exception) {
            return@withContext LocalToolExecResult(
                "Failed to save '$filename' to '$destinationDir': ${e.localizedMessage ?: e.message}",
                isError = true
            )
        }

        val output = buildString {
            appendLine("Saved successfully to destination directory.")
            appendLine("Filename: ${saved.displayName}")
            appendLine("Path: ${saved.resolvedPath}")
            appendLine("URI: ${saved.uri}")
            appendLine("MIME: $resolvedMime")
            append("Size: ${bytes.size} bytes (${LocalFileUtils.formatBytes(bytes.size.toLong())})")
            if (shouldRenderPdf) {
                append("\nRendered: text/Markdown to PDF")
            }
        }

        LocalToolExecResult(
            output = output,
            isError = false,
            fileRef = LocalFileReference(
                uri = saved.uri,
                path = saved.resolvedPath,
                mimeType = resolvedMime,
                displayName = saved.displayName
            )
        )
    }

    private data class SavedDestinationFile(
        val displayName: String,
        val resolvedPath: String,
        val uri: String
    )

    private fun writeToDestination(
        destinationDir: String,
        filename: String,
        subfolder: String?,
        mimeType: String,
        bytes: ByteArray
    ): SavedDestinationFile {
        val downloadsBase = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val documentsBase = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
        val targetDir = runCatching {
            val base = File(destinationDir)
            (if (subfolder != null) File(base, subfolder) else base).canonicalFile
        }.getOrElse {
            if (subfolder != null) File(File(destinationDir), subfolder) else File(destinationDir)
        }

        val downloadsCanonical = runCatching { downloadsBase.canonicalPath }.getOrDefault(downloadsBase.absolutePath)
        val documentsCanonical = runCatching { documentsBase.canonicalPath }.getOrDefault(documentsBase.absolutePath)
        val relUnderDownloads = LocalFileUtils.relativePathUnder(downloadsCanonical, targetDir.path)
        val relUnderDocuments = LocalFileUtils.relativePathUnder(documentsCanonical, targetDir.path)
        val root = Environment.getExternalStorageDirectory()?.absolutePath ?: "/storage/emulated/0"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && relUnderDownloads != null) {
            val relativePath = if (relUnderDownloads.isNotEmpty()) {
                "${Environment.DIRECTORY_DOWNLOADS}/$relUnderDownloads"
            } else {
                Environment.DIRECTORY_DOWNLOADS
            }
            return writeViaMediaStore(
                collectionUri = MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                relativePath = relativePath,
                storageRoot = root,
                filename = filename,
                mimeType = mimeType,
                bytes = bytes
            )
        }

        if (hasAllFilesAccess() || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            if (!targetDir.exists() && !targetDir.mkdirs()) {
                throw IllegalStateException("Could not create destination directory: ${targetDir.path}")
            }
            val outFile = File(targetDir, filename)
            outFile.writeBytes(bytes)
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                outFile
            )
            return SavedDestinationFile(
                displayName = outFile.name,
                resolvedPath = outFile.absolutePath,
                uri = contentUri.toString()
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && relUnderDocuments != null) {
            val relativePath = if (relUnderDocuments.isNotEmpty()) {
                "${Environment.DIRECTORY_DOCUMENTS}/$relUnderDocuments"
            } else {
                Environment.DIRECTORY_DOCUMENTS
            }
            return writeViaMediaStore(
                collectionUri = MediaStore.Files.getContentUri("external"),
                relativePath = relativePath,
                storageRoot = root,
                filename = filename,
                mimeType = mimeType,
                bytes = bytes
            )
        }

        throw SecurityException(
            "All files access is required to write to '${targetDir.path}'. " +
                "Grant it in Settings -> Tools & Parsing or select a folder inside Downloads/ or Documents/."
        )
    }

    private fun writeViaMediaStore(
        collectionUri: Uri,
        relativePath: String,
        storageRoot: String,
        filename: String,
        mimeType: String,
        bytes: ByteArray
    ): SavedDestinationFile {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val itemUri = resolver.insert(collectionUri, values)
            ?: throw IllegalStateException("MediaStore failed to allocate destination entry.")
        try {
            resolver.openOutputStream(itemUri)?.use { out ->
                out.write(bytes)
                out.flush()
            } ?: throw IllegalStateException("Could not open output stream for $itemUri")
            val doneValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(itemUri, doneValues, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(itemUri, null, null) }
            throw e
        }

        var actualName = filename
        var actualPath = "$storageRoot/${relativePath.trim('/')}/$filename"
        resolver.query(
            itemUri,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                val relIdx = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                if (nameIdx >= 0) cursor.getString(nameIdx)?.takeIf { it.isNotBlank() }?.let { actualName = it }
                val relDir = if (relIdx >= 0) cursor.getString(relIdx) else relativePath
                val cleanRel = relDir.orEmpty().trim('/')
                actualPath = if (cleanRel.isNotEmpty()) "$storageRoot/$cleanRel/$actualName" else "$storageRoot/$actualName"
            }
        }
        return SavedDestinationFile(
            displayName = actualName,
            resolvedPath = actualPath,
            uri = itemUri.toString()
        )
    }

    private fun renderTextToPdfBytes(content: String, isMarkdown: Boolean): ByteArray {
        val pageWidth = 612
        val pageHeight = 792
        val margin = 48f
        val bodyBottom = pageHeight - margin - 18f
        val styledLines = LocalFileUtils.buildPdfStyledLines(content, isMarkdown = isMarkdown)

        val h1Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 18f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val h2Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 14.5f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val h3Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(30, 30, 30)
            textSize = 12f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(25, 25, 25)
            textSize = 10.5f
            typeface = Typeface.DEFAULT
        }
        val codePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(40, 40, 40)
            textSize = 9.2f
            typeface = Typeface.MONOSPACE
        }
        val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.LTGRAY
            strokeWidth = 1f
        }
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.GRAY
            textSize = 8.5f
            typeface = Typeface.DEFAULT
        }

        val doc = PdfDocument()
        try {
            var pageNumber = 1
            var page = doc.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
            var canvas = page.canvas
            var y = margin + 12f

            fun nextPage() {
                canvas.drawText("Page $pageNumber", pageWidth - margin - 40f, pageHeight - 24f, footerPaint)
                doc.finishPage(page)
                pageNumber += 1
                page = doc.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
                canvas = page.canvas
                y = margin + 12f
            }

            if (styledLines.isEmpty()) {
                canvas.drawText("(Empty document)", margin, y, bodyPaint)
            } else {
                for (line in styledLines) {
                    val lineHeight = when (line.style) {
                        PdfLineStyle.H1 -> 26f
                        PdfLineStyle.H2 -> 21f
                        PdfLineStyle.H3 -> 17f
                        PdfLineStyle.BODY, PdfLineStyle.BULLET -> 14.5f
                        PdfLineStyle.CODE -> 12.5f
                        PdfLineStyle.RULE -> 12f
                        PdfLineStyle.BLANK -> 8f
                    }
                    if (y + lineHeight > bodyBottom) {
                        nextPage()
                    }
                    when (line.style) {
                        PdfLineStyle.H1 -> {
                            y += 4f
                            canvas.drawText(line.text, margin, y, h1Paint)
                        }
                        PdfLineStyle.H2 -> {
                            y += 3f
                            canvas.drawText(line.text, margin, y, h2Paint)
                        }
                        PdfLineStyle.H3 -> {
                            y += 2f
                            canvas.drawText(line.text, margin, y, h3Paint)
                        }
                        PdfLineStyle.BODY -> canvas.drawText(line.text, margin, y, bodyPaint)
                        PdfLineStyle.BULLET -> canvas.drawText(line.text, margin + 8f, y, bodyPaint)
                        PdfLineStyle.CODE -> canvas.drawText(line.text, margin + 8f, y, codePaint)
                        PdfLineStyle.RULE -> canvas.drawLine(margin, y - 4f, pageWidth - margin, y - 4f, rulePaint)
                        PdfLineStyle.BLANK -> Unit
                    }
                    y += lineHeight
                }
            }
            canvas.drawText("Page $pageNumber", pageWidth - margin - 40f, pageHeight - 24f, footerPaint)
            doc.finishPage(page)

            val out = ByteArrayOutputStream()
            doc.writeTo(out)
            return out.toByteArray()
        } finally {
            doc.close()
        }
    }

    private fun looksLikeMarkdown(content: String, filename: String): Boolean {
        val low = filename.lowercase(Locale.US)
        if (low.endsWith(".md") || low.endsWith(".markdown")) return true
        return content.contains("\n# ") || content.startsWith("# ") ||
            content.contains("\n## ") || content.contains("**") || content.contains("```")
    }

    private fun resolveContentDisplayName(uri: Uri): String? {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) {
                        val name = c.getString(idx)
                        if (!name.isNullOrBlank()) return name
                    }
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun readBounded(stream: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxBytes) {
                throw IllegalArgumentException(
                    "File exceeds maximum read limit of ${LocalFileUtils.formatBytes(maxBytes.toLong())}."
                )
            }
            out.write(buf, 0, read)
        }
        return out.toByteArray()
    }

    companion object {
        fun hasAllFilesAccess(context: Context): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }

        fun openAllFilesAccessSettings(context: Context): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
            val appIntent = Intent(
                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:${context.packageName}")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val started = runCatching {
                context.startActivity(appIntent)
                true
            }.getOrDefault(false)
            if (started) return true
            val fallbackIntent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return runCatching {
                context.startActivity(fallbackIntent)
                true
            }.getOrDefault(false)
        }

        fun resolveTreeUriToPath(context: Context, uri: Uri): String? {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            }.onFailure {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
            }
            val root = runCatching {
                Environment.getExternalStorageDirectory()?.absolutePath
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: "/storage/emulated/0"
            return LocalFileUtils.resolveTreeUriToPath(uri.toString(), root)
        }

        fun openLocalFile(
            context: Context,
            uriString: String?,
            pathString: String?,
            mimeType: String?
        ): Boolean {
            val resolvedUri: Uri = when {
                !uriString.isNullOrBlank() -> runCatching { Uri.parse(uriString) }.getOrNull() ?: return false
                !pathString.isNullOrBlank() -> {
                    val file = File(pathString)
                    if (!file.exists()) return false
                    if (file.isDirectory) return false
                    runCatching {
                        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                    }.getOrNull() ?: return false
                }
                else -> return false
            }
            val mime = mimeType?.takeIf { it.isNotBlank() && it != "resource/folder" }
                ?: pathString?.let { LocalFileUtils.guessMimeType(it) }
                ?: runCatching { context.contentResolver.getType(resolvedUri) }.getOrNull()
                ?: "*/*"
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(resolvedUri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
        }
    }
}
