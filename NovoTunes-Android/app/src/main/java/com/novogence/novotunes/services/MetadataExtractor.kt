package com.novogence.novotunes.services

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.novogence.novotunes.data.models.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
                artworkBytes = retriever.embeddedPicture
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
            cache[track.id] = meta
            meta
        } catch (_: Exception) {
            val fallbackArt = if (includeArtwork) loadLocalFolderArtwork(track.folderArtworkUri) else null
            ExtractedMetadata(artworkBytes = fallbackArt)
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    fun loadLocalFolderArtwork(artworkUriString: String?): ByteArray? {
        if (artworkUriString.isNullOrBlank()) return null
        return try {
            when {
                artworkUriString.startsWith("content://") -> {
                    context.contentResolver.openInputStream(Uri.parse(artworkUriString))?.use { it.readBytes() }
                }
                artworkUriString.startsWith("file://") -> {
                    val path = Uri.parse(artworkUriString).path ?: return null
                    File(path).takeIf { it.exists() }?.readBytes()
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun clearCache() {
        cache.clear()
    }
}
