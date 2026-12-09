package com.novogence.novotunes.services

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.novogence.novotunes.data.models.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentHashMap

data class ExtractedMetadata(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val trackNumber: Int? = null,
    val durationSeconds: Double? = null,
    val artworkBytes: ByteArray? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ExtractedMetadata) return false
        return title == other.title &&
            artist == other.artist &&
            album == other.album &&
            trackNumber == other.trackNumber &&
            durationSeconds == other.durationSeconds &&
            artworkBytes.contentEquals(other.artworkBytes)
    }

    override fun hashCode(): Int {
        var result = title?.hashCode() ?: 0
        result = 31 * result + (artist?.hashCode() ?: 0)
        result = 31 * result + (album?.hashCode() ?: 0)
        result = 31 * result + (trackNumber ?: 0)
        result = 31 * result + (durationSeconds?.hashCode() ?: 0)
        result = 31 * result + (artworkBytes?.contentHashCode() ?: 0)
        return result
    }
}

class MetadataExtractor(private val context: Context) {
    private val cache = ConcurrentHashMap<String, ExtractedMetadata>()

    companion object {
        private const val MAX_ARTWORK_FILE_BYTES = 8 * 1024 * 1024 // 8 MB safety cap

        /**
         * Safely decodes an image byte array downsampled so neither width nor height
         * exceeds [maxDimension] pixels, preventing OutOfMemoryError and Canvas bitmap crashes.
         */
        fun decodeScaledBitmap(bytes: ByteArray, maxDimension: Int = 512): Bitmap? {
            if (bytes.isEmpty()) return null
            return try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

                var sampleSize = 1
                while (bounds.outWidth / sampleSize > maxDimension * 2 ||
                    bounds.outHeight / sampleSize > maxDimension * 2
                ) {
                    sampleSize *= 2
                }

                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
                if (decoded.width <= maxDimension && decoded.height <= maxDimension) {
                    decoded
                } else {
                    val scale = maxDimension.toFloat() / maxOf(decoded.width, decoded.height).toFloat()
                    val targetW = (decoded.width * scale).toInt().coerceAtLeast(1)
                    val targetH = (decoded.height * scale).toInt().coerceAtLeast(1)
                    val scaled = Bitmap.createScaledBitmap(decoded, targetW, targetH, true)
                    if (scaled !== decoded) decoded.recycle()
                    scaled
                }
            } catch (_: Throwable) {
                null
            }
        }

        /**
         * Encodes a compact JPEG byte array (max 384px, ~30–100 KB) safe for Android MediaSession
         * Binder IPC, avoiding TransactionTooLargeException on high-res cover art.
         */
        fun encodeNotificationArtwork(bytes: ByteArray?, maxDimension: Int = 384): ByteArray? {
            if (bytes == null || bytes.isEmpty()) return null
            val bmp = decodeScaledBitmap(bytes, maxDimension = maxDimension) ?: return null
            return try {
                val out = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
                out.toByteArray().takeIf { it.isNotEmpty() && it.size <= 200 * 1024 }
            } catch (_: Throwable) {
                null
            } finally {
                bmp.recycle()
            }
        }
    }

    suspend fun extract(
        track: Track,
        localFile: File? = null,
        contentUri: Uri? = null,
        remoteUrl: String? = null,
        httpHeaders: Map<String, String> = emptyMap(),
        includeArtwork: Boolean = false
    ): ExtractedMetadata = withContext(Dispatchers.IO) {
        val existing = cache[track.id]
        if (existing != null && (!includeArtwork || existing.artworkBytes != null)) {
            return@withContext existing
        }

        val retriever = MediaMetadataRetriever()
        try {
            when {
                localFile != null -> retriever.setDataSource(localFile.absolutePath)
                contentUri != null -> retriever.setDataSource(context, contentUri)
                remoteUrl != null -> retriever.setDataSource(remoteUrl, httpHeaders)
                else -> return@withContext ExtractedMetadata()
            }

            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.trim()?.takeIf { it.isNotEmpty() }
            val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.trim()?.takeIf { it.isNotEmpty() }
                ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
                    ?.trim()?.takeIf { it.isNotEmpty() }
            val album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                ?.trim()?.takeIf { it.isNotEmpty() }
            val trackRaw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER)
            val trackNumber = trackRaw?.substringBefore('/')?.trim()?.toIntOrNull()
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
            val durationSec = durationMs?.takeIf { it > 0 }?.let { it / 1000.0 }

            var artworkBytes: ByteArray? = null
            if (includeArtwork) {
                artworkBytes = try {
                    retriever.embeddedPicture?.takeIf { it.size <= MAX_ARTWORK_FILE_BYTES }
                } catch (_: Throwable) {
                    null
                }
                if (artworkBytes == null) {
                    artworkBytes = loadLocalFolderArtwork(track.folderArtworkUri)
                }
            }

            val meta = ExtractedMetadata(
                title = title,
                artist = artist,
                album = album,
                trackNumber = trackNumber,
                durationSeconds = durationSec,
                artworkBytes = artworkBytes
            )
            // Store lightweight metadata in cache (avoid retaining huge artwork bytes for hundreds of tracks)
            cache[track.id] = meta.copy(artworkBytes = null)
            meta
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            val fallbackArt = if (includeArtwork) loadLocalFolderArtwork(track.folderArtworkUri) else null
            ExtractedMetadata(artworkBytes = fallbackArt)
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }
    }

    fun loadLocalFolderArtwork(artworkUriString: String?): ByteArray? {
        if (artworkUriString.isNullOrBlank()) return null
        return try {
            val input = when {
                artworkUriString.startsWith("content://") -> {
                    context.contentResolver.openInputStream(Uri.parse(artworkUriString))
                }
                artworkUriString.startsWith("file://") -> {
                    val path = Uri.parse(artworkUriString).path ?: return null
                    val f = File(path)
                    if (f.exists() && f.length() <= MAX_ARTWORK_FILE_BYTES) f.inputStream() else null
                }
                else -> null
            } ?: return null

            input.use { stream ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = stream.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_ARTWORK_FILE_BYTES) return null
                    out.write(buf, 0, read)
                }
                out.toByteArray()
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun clearCache() {
        cache.clear()
    }
}
