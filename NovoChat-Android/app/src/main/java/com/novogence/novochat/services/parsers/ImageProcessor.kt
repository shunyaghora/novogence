package com.novogence.novochat.services.parsers

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.novogence.novochat.data.models.AttachmentKind
import com.novogence.novochat.data.models.ChatAttachment
import kotlinx.coroutines.tasks.await
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

object ImageProcessor {
    suspend fun processImageBytes(
        rawBytes: ByteArray,
        filename: String,
        maxDimension: Int = 2048,
        enableOCR: Boolean = false
    ): ChatAttachment {
        // 1. Decode bounds first to prevent OOM on large camera photos
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, boundsOpts)
        val origW = boundsOpts.outWidth
        val origH = boundsOpts.outHeight
        if (origW <= 0 || origH <= 0) {
            throw IllegalArgumentException("Could not decode image '$filename'.")
        }

        var sampleSize = 1
        while (origW / (sampleSize * 2) >= maxDimension && origH / (sampleSize * 2) >= maxDimension) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts)
            ?: throw IllegalArgumentException("Could not decode image '$filename'.")

        val resized = resizeIfNeeded(decoded, maxDimension)
        if (resized !== decoded) decoded.recycle()

        val fullBaos = ByteArrayOutputStream()
        resized.compress(Bitmap.CompressFormat.JPEG, 86, fullBaos)
        val jpegBytes = fullBaos.toByteArray()
        val imageBase64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)

        // Thumbnail for chat UI
        val thumbBitmap = resizeIfNeeded(resized, 160)
        val thumbBaos = ByteArrayOutputStream()
        thumbBitmap.compress(Bitmap.CompressFormat.JPEG, 75, thumbBaos)
        val thumbnailBase64 = Base64.encodeToString(thumbBaos.toByteArray(), Base64.NO_WRAP)
        if (thumbBitmap !== resized) thumbBitmap.recycle()

        var ocrText: String? = null
        if (enableOCR) {
            ocrText = runOnDeviceOCR(resized)?.takeIf { it.isNotBlank() }
        }
        resized.recycle()

        return ChatAttachment(
            filename = filename,
            kind = AttachmentKind.image,
            mimeType = "image/jpeg",
            fileSizeBytes = rawBytes.size,
            extractedText = null,
            ocrText = ocrText,
            pageCount = null,
            imageBase64 = imageBase64,
            thumbnailBase64 = thumbnailBase64,
            truncated = false,
            originalCharacterCount = ocrText?.length
        )
    }

    suspend fun runOnDeviceOCR(bitmap: Bitmap): String? {
        return runCatching {
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            try {
                val inputImage = InputImage.fromBitmap(bitmap, 0)
                val result = recognizer.process(inputImage).await()
                result.text.trim()
            } finally {
                recognizer.close()
            }
        }.getOrNull()
    }

    private fun resizeIfNeeded(bitmap: Bitmap, maxDim: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val largest = max(w, h)
        if (largest <= maxDim) return bitmap
        val scale = maxDim.toFloat() / largest.toFloat()
        val newW = (w * scale).roundToInt().coerceAtLeast(1)
        val newH = (h * scale).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, newW, newH, true)
    }
}
