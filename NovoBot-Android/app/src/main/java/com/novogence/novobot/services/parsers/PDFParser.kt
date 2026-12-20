package com.novogence.novobot.services.parsers

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File

data class PDFExtractionResult(
    val text: String,
    val pageCount: Int,
    val rawTextLength: Int = text.length,
    val scannedPageCount: Int = 0,
    val ocrApplied: Boolean = false
)

object PDFParser {
    private const val MAX_OCR_PAGES = 20

    suspend fun extractText(
        context: Context,
        pdfBytes: ByteArray,
        enableOCRForScannedPages: Boolean = true
    ): PDFExtractionResult {
        val tempFile = File.createTempFile("novobot_pdf_", ".pdf", context.cacheDir)
        try {
            tempFile.writeBytes(pdfBytes)
            val pagesText = mutableListOf<String>()
            var pageCount = 0
            var rawTextLength = 0
            var scannedPageCount = 0
            var ocrApplied = false

            PDDocument.load(tempFile).use { document ->
                pageCount = document.numberOfPages
                val stripper = PDFTextStripper()
                for (pageNum in 1..pageCount) {
                    stripper.startPage = pageNum
                    stripper.endPage = pageNum
                    val text = runCatching { stripper.getText(document).trim() }.getOrDefault("")
                    rawTextLength += text.length
                    if (text.length < 25) {
                        scannedPageCount += 1
                    }
                    pagesText.add(text)
                }
            }

            // On-device ML Kit OCR fallback for scanned / image-only pages
            if (enableOCRForScannedPages && pageCount > 0) {
                val pagesNeedingOCR = pagesText.indices.filter { pagesText[it].length < 25 }.take(MAX_OCR_PAGES)
                if (pagesNeedingOCR.isNotEmpty()) {
                    runCatching {
                        ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                            PdfRenderer(pfd).use { renderer ->
                                for (pageIdx in pagesNeedingOCR) {
                                    if (pageIdx >= renderer.pageCount) continue
                                    renderer.openPage(pageIdx).use { page ->
                                        val scale = (1500f / maxOf(page.width, page.height, 1)).coerceIn(1f, 2.5f)
                                        val bmpW = (page.width * scale).toInt().coerceAtLeast(1)
                                        val bmpH = (page.height * scale).toInt().coerceAtLeast(1)
                                        val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                                        try {
                                            val canvas = Canvas(bitmap)
                                            canvas.drawColor(Color.WHITE)
                                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                            val ocr = ImageProcessor.runOnDeviceOCR(bitmap)
                                            if (!ocr.isNullOrBlank()) {
                                                ocrApplied = true
                                                pagesText[pageIdx] = if (pagesText[pageIdx].isEmpty()) {
                                                    ocr
                                                } else {
                                                    "${pagesText[pageIdx]}\n$ocr"
                                                }
                                            }
                                        } finally {
                                            bitmap.recycle()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val formatted = pagesText.mapIndexedNotNull { idx, content ->
                if (content.isBlank()) null
                else if (pageCount > 1) "--- Page ${idx + 1} ---\n$content"
                else content
            }.joinToString("\n\n")

            return PDFExtractionResult(
                text = formatted,
                pageCount = pageCount,
                rawTextLength = rawTextLength,
                scannedPageCount = scannedPageCount,
                ocrApplied = ocrApplied
            )
        } finally {
            tempFile.delete()
        }
    }
}
