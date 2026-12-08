package com.novogence.novochat.services.parsers

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.novogence.novochat.data.models.AttachmentKind
import com.novogence.novochat.data.models.ChatAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream

data class AttachmentProcessingOptions(
    val maxDocumentCharacters: Int = 60_000,
    val enableImageOCR: Boolean = false,
    val enableScannedPDFOCR: Boolean = true,
    val maxImageDimension: Int = 2048
)

object AttachmentProcessor {
    private val imageExtensions = setOf(
        "png", "jpg", "jpeg", "webp", "gif", "heic", "heif", "bmp"
    )

    suspend fun processUri(
        context: Context,
        uri: Uri,
        options: AttachmentProcessingOptions = AttachmentProcessingOptions()
    ): ChatAttachment = withContext(Dispatchers.IO) {
        val filename = resolveFilename(context, uri) ?: "attachment"
        val mimeType = context.contentResolver.getType(uri) ?: guessMimeType(filename)
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalArgumentException("Could not read '$filename'. Ensure the file is accessible.")

        val ext = filename.substringAfterLast('.', "").lowercase()
        val isImage = ext in imageExtensions || mimeType.startsWith("image/", ignoreCase = true)

        if (isImage) {
            return@withContext ImageProcessor.processImageBytes(
                rawBytes = rawBytes,
                filename = filename,
                maxDimension = options.maxImageDimension,
                enableOCR = options.enableImageOCR
            )
        }

        var pageCount: Int? = null
        val extractedText = when {
            ext == "pdf" || mimeType.equals("application/pdf", ignoreCase = true) -> {
                val res = PDFParser.extractText(
                    context = context,
                    pdfBytes = rawBytes,
                    enableOCRForScannedPages = options.enableScannedPDFOCR
                )
                pageCount = res.pageCount
                res.text
            }

            ext == "docx" -> OfficeDocumentParser.parseDOCX(ByteArrayInputStream(rawBytes))
            ext == "xlsx" -> OfficeDocumentParser.parseXLSX(ByteArrayInputStream(rawBytes))
            ext == "pptx" -> OfficeDocumentParser.parsePPTX(ByteArrayInputStream(rawBytes))
            ext == "odt" -> OfficeDocumentParser.parseODT(ByteArrayInputStream(rawBytes))
            ext == "rtf" -> OfficeDocumentParser.parseRTF(decodeText(rawBytes))
            ext == "html" || ext == "htm" -> OfficeDocumentParser.stripHTMLToText(decodeText(rawBytes))
            ext == "csv" -> OfficeDocumentParser.parseDelimitedText(decodeText(rawBytes), ',')
            ext == "tsv" -> OfficeDocumentParser.parseDelimitedText(decodeText(rawBytes), '\t')
            else -> decodeText(rawBytes)
        }

        val trimmed = extractedText.trim()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("No readable text could be extracted from '$filename'.")
        }

        val originalCount = trimmed.length
        var finalText = trimmed
        var truncated = false
        if (options.maxDocumentCharacters > 0 && originalCount > options.maxDocumentCharacters) {
            finalText = trimmed.take(options.maxDocumentCharacters) +
                "\n\n[... Document truncated at ${options.maxDocumentCharacters} of $originalCount characters ...]"
            truncated = true
        }

        ChatAttachment(
            filename = filename,
            kind = AttachmentKind.document,
            mimeType = mimeType,
            fileSizeBytes = rawBytes.size,
            extractedText = finalText,
            ocrText = null,
            pageCount = pageCount,
            imageBase64 = null,
            thumbnailBase64 = null,
            truncated = truncated,
            originalCharacterCount = originalCount
        )
    }

    private fun decodeText(bytes: ByteArray): String {
        return try {
            String(bytes, Charsets.UTF_8)
        } catch (_: Exception) {
            String(bytes, Charsets.ISO_8859_1)
        }
    }

    private fun resolveFilename(context: Context, uri: Uri): String? {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) {
                    val name = c.getString(idx)
                    if (!name.isNullOrBlank()) return name
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun guessMimeType(filename: String): String {
        return when (filename.substringAfterLast('.', "").lowercase()) {
            "pdf" -> "application/pdf"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "csv" -> "text/csv"
            "tsv" -> "text/tab-separated-values"
            "html", "htm" -> "text/html"
            "json" -> "application/json"
            "md" -> "text/markdown"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            else -> "text/plain"
        }
    }
}
