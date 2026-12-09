package com.novogence.novotunes.data.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.Locale
import java.util.UUID
import kotlin.math.floor

object AudioFileSupport {
    val supportedExtensions: Set<String> = setOf(
        "mp3", "m4a", "aac", "flac", "wav", "ogg", "opus",
        "aiff", "aif", "alac", "caf", "m4b"
    )

    val coverImageNames: Set<String> = setOf(
        "cover.jpg", "cover.jpeg", "cover.png",
        "folder.jpg", "folder.jpeg", "folder.png",
        "front.jpg", "front.jpeg", "front.png",
        "album.jpg", "album.jpeg", "album.png",
        "artwork.jpg", "artwork.jpeg", "artwork.png"
    )

    val ignoredDirectoryNames: Set<String> = setOf(
        "@eaDir", "#recycle", "\$RECYCLE.BIN", "System Volume Information", "__MACOSX"
    )

    fun extensionOf(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0 || dot == fileName.length - 1) return ""
        return fileName.substring(dot + 1).lowercase(Locale.ROOT)
    }

    fun baseNameOf(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0) fileName.substring(0, dot) else fileName
    }

    fun isSupportedAudioFile(fileName: String): Boolean {
        val ext = extensionOf(fileName)
        return ext.isNotEmpty() && ext in supportedExtensions
    }

    fun isCoverImage(fileName: String): Boolean =
        fileName.lowercase(Locale.ROOT) in coverImageNames

    fun shouldSkipDirectory(name: String): Boolean =
        name.startsWith(".") || name in ignoredDirectoryNames

    fun shouldSkipFile(name: String): Boolean =
        name.startsWith(".") || name.startsWith("._")

    /**
     * Natural alphanumeric comparator (similar to macOS localizedStandardCompare),
     * so "2 - Song.mp3" sorts before "10 - Song.mp3".
     */
    fun naturalCompare(a: String, b: String): Int {
        var ia = 0
        var ib = 0
        val na = a.length
        val nb = b.length

        while (ia < na && ib < nb) {
            val ca = a[ia]
            val cb = b[ib]

            if (ca.isDigit() && cb.isDigit()) {
                val startA = ia
                while (ia < na && a[ia].isDigit()) ia++
                val startB = ib
                while (ib < nb && b[ib].isDigit()) ib++

                val numA = a.substring(startA, ia).trimStart('0')
                val numB = b.substring(startB, ib).trimStart('0')

                if (numA.length != numB.length) {
                    return numA.length.compareTo(numB.length)
                }
                val cmp = numA.compareTo(numB)
                if (cmp != 0) return cmp
                // Tie-break by original digit length (fewer leading zeros first)
                val rawLenCmp = (ia - startA).compareTo(ib - startB)
                if (rawLenCmp != 0) return rawLenCmp
            } else {
                val lowerA = ca.lowercaseChar()
                val lowerB = cb.lowercaseChar()
                if (lowerA != lowerB) return lowerA.compareTo(lowerB)
                ia++
                ib++
            }
        }
        return (na - ia).compareTo(nb - ib)
    }
}

@Serializable
enum class SourceType {
    @SerialName("local")
    LOCAL,

    @SerialName("smb")
    SMB,

    @SerialName("sftp")
    SFTP,

    @SerialName("webdav")
    WEBDAV;

    val displayName: String
        get() = when (this) {
            LOCAL -> "Local Folder"
            SMB -> "Network Share (SMB)"
            SFTP -> "Remote SSH / SFTP"
            WEBDAV -> "Remote WebDAV (HTTP / HTTPS)"
        }

    val shortLabel: String
        get() = when (this) {
            LOCAL -> "Local"
            SMB -> "SMB"
            SFTP -> "SFTP"
            WEBDAV -> "WebDAV"
        }

    val placeholderLocation: String
        get() = when (this) {
            LOCAL -> "/storage/emulated/0/Music"
            SMB -> "smb://nas.local/Music"
            SFTP -> "sftp://user@music-server.local/mnt/music"
            WEBDAV -> "https://cloud.example.com/remote.php/dav/files/user/Music"
        }
}

@Serializable
data class MusicSource(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val type: SourceType,
    val location: String,
    val recursive: Boolean = true,
    val isEnabled: Boolean = true,
    val username: String? = null,
    val smbDomain: String? = null,
    val sshPort: Int? = null
)

@Serializable
enum class RepeatMode {
    @SerialName("off")
    OFF,

    @SerialName("all")
    ALL,

    @SerialName("one")
    ONE;

    val next: RepeatMode
        get() = when (this) {
            OFF -> ALL
            ALL -> ONE
            ONE -> OFF
        }

    val label: String
        get() = when (this) {
            OFF -> "Repeat Off"
            ALL -> "Repeat All"
            ONE -> "Repeat One"
        }
}

@Serializable
data class AppConfig(
    val sources: List<MusicSource> = emptyList(),
    val includeSubfoldersByDefault: Boolean = true,
    val autoTrackAdvance: Boolean = true,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val volume: Double = 1.0,
    val remoteCacheMaxMB: Int = 512
)

object SleepTimerCalculator {
    const val MIN_MINUTES = 1
    const val MAX_MINUTES = 720
    val PRESET_MINUTES = listOf(5, 10, 15, 30, 45, 60, 90, 120)

    fun endTimeMillis(nowElapsedMs: Long, durationMinutes: Int): Long {
        val clamped = durationMinutes.coerceIn(MIN_MINUTES, MAX_MINUTES)
        return nowElapsedMs + clamped * 60_000L
    }

    fun remainingSeconds(endTimeMs: Long, nowElapsedMs: Long): Long {
        val diffMs = endTimeMs - nowElapsedMs
        if (diffMs <= 0L) return 0L
        return (diffMs + 999L) / 1000L
    }

    fun isExpired(endTimeMs: Long, nowElapsedMs: Long): Boolean = nowElapsedMs >= endTimeMs

    fun formatCountdown(remainingSeconds: Long): String =
        Track.formatTime(remainingSeconds.coerceAtLeast(0L).toDouble())
}

sealed class TrackLocation {
    abstract val isRemote: Boolean

    data class LocalUri(val uriString: String) : TrackLocation() {
        override val isRemote: Boolean = false
    }

    data class LocalFile(val path: String) : TrackLocation() {
        override val isRemote: Boolean = false
    }

    data class Smb(val sourceId: String, val remotePath: String) : TrackLocation() {
        override val isRemote: Boolean = true
    }

    data class Sftp(val sourceId: String, val remotePath: String) : TrackLocation() {
        override val isRemote: Boolean = true
    }

    data class WebDav(val sourceId: String, val remoteUrl: String) : TrackLocation() {
        override val isRemote: Boolean = true
    }
}

data class Track(
    val id: String,
    val sourceId: String,
    val sourceName: String,
    val relativeFolderPath: String,
    val fileName: String,
    val location: TrackLocation,
    val title: String,
    val artist: String,
    val album: String,
    val trackNumber: Int? = null,
    val durationSeconds: Double? = null,
    val fileSize: Long? = null,
    val folderArtworkUri: String? = null
) {
    val fileExtension: String
        get() = AudioFileSupport.extensionOf(fileName).uppercase(Locale.ROOT)

    val displaySubtitle: String
        get() = when {
            artist.isNotEmpty() && album.isNotEmpty() -> "$artist — $album"
            artist.isNotEmpty() -> artist
            album.isNotEmpty() -> album
            else -> relativeFolderPath.ifEmpty { sourceName }
        }

    val formattedDuration: String
        get() {
            val d = durationSeconds ?: return "--:--"
            if (!d.isFinite() || d < 0.0) return "--:--"
            return formatTime(d)
        }

    companion object {
        fun create(
            sourceId: String,
            sourceName: String,
            relativeFolderPath: String,
            fileName: String,
            location: TrackLocation,
            title: String? = null,
            artist: String? = null,
            album: String? = null,
            trackNumber: Int? = null,
            durationSeconds: Double? = null,
            fileSize: Long? = null,
            folderArtworkUri: String? = null,
            explicitId: String? = null
        ): Track {
            val normalizedFolder = relativeFolderPath.trim('/')
            val relativeFull = if (normalizedFolder.isEmpty()) fileName else "$normalizedFolder/$fileName"
            val id = explicitId ?: "$sourceId::$relativeFull"

            val baseTitle = AudioFileSupport.baseNameOf(fileName)
            val resolvedTitle = if (!title.isNullOrBlank()) title else baseTitle

            val folderComponents = normalizedFolder.split('/').filter { it.isNotEmpty() }
            val defaultAlbum = folderComponents.lastOrNull() ?: sourceName
            val defaultArtist = if (folderComponents.size >= 2) folderComponents[folderComponents.size - 2] else ""

            return Track(
                id = id,
                sourceId = sourceId,
                sourceName = sourceName,
                relativeFolderPath = normalizedFolder,
                fileName = fileName,
                location = location,
                title = resolvedTitle,
                artist = artist ?: defaultArtist,
                album = album ?: defaultAlbum,
                trackNumber = trackNumber,
                durationSeconds = durationSeconds,
                fileSize = fileSize,
                folderArtworkUri = folderArtworkUri
            )
        }

        fun formatTime(seconds: Double): String {
            if (!seconds.isFinite() || seconds < 0.0) return "0:00"
            val total = floor(seconds).toInt()
            val hours = total / 3600
            val minutes = (total % 3600) / 60
            val secs = total % 60
            return if (hours > 0) {
                String.format(Locale.US, "%d:%02d:%02d", hours, minutes, secs)
            } else {
                String.format(Locale.US, "%d:%02d", minutes, secs)
            }
        }
    }
}

data class FolderNode(
    val id: String,
    val sourceId: String,
    val name: String,
    val relativePath: String,
    val directTracks: List<Track> = emptyList(),
    val subfolders: List<FolderNode> = emptyList()
) {
    val directTrackCount: Int get() = directTracks.size

    val totalTrackCount: Int
        get() = directTracks.size + subfolders.sumOf { it.totalTrackCount }

    val allTracksRecursive: List<Track>
        get() {
            val result = ArrayList<Track>(totalTrackCount)
            collectRecursive(result)
            return result
        }

    private fun collectRecursive(out: MutableList<Track>) {
        out.addAll(directTracks)
        for (child in subfolders) {
            child.collectRecursive(out)
        }
    }

    fun findNode(targetId: String): FolderNode? {
        if (id == targetId) return this
        for (child in subfolders) {
            val found = child.findNode(targetId)
            if (found != null) return found
        }
        return null
    }

    fun replaceTrack(updated: Track): FolderNode = replaceTracks(mapOf(updated.id to updated))

    fun replaceTracks(updates: Map<String, Track>): FolderNode {
        if (updates.isEmpty()) return this
        var changed = false
        val newDirect = directTracks.map { track ->
            val replacement = updates[track.id]
            if (replacement != null && replacement != track) {
                changed = true
                replacement
            } else {
                track
            }
        }
        val newChildren = subfolders.map { child ->
            val replaced = child.replaceTracks(updates)
            if (replaced !== child) changed = true
            replaced
        }
        return if (changed) copy(directTracks = newDirect, subfolders = newChildren) else this
    }

    companion object {
        fun nodeId(sourceId: String, relativePath: String): String =
            "$sourceId::${relativePath.trim('/')}"
    }
}

object FolderTreeBuilder {
    private class MutableNode(val name: String, val relativePath: String) {
        val tracks = mutableListOf<Track>()
        val children = mutableMapOf<String, MutableNode>()
    }

    fun buildTree(source: MusicSource, tracks: List<Track>): FolderNode {
        val root = MutableNode(name = source.name, relativePath = "")

        for (track in tracks) {
            val folderPath = track.relativeFolderPath.trim('/')
            if (folderPath.isEmpty()) {
                root.tracks.add(track)
                continue
            }

            val segments = folderPath.split('/').filter { it.isNotEmpty() }
            var current = root
            var currentPath = ""

            for (segment in segments) {
                currentPath = if (currentPath.isEmpty()) segment else "$currentPath/$segment"
                current = current.children.getOrPut(segment) {
                    MutableNode(name = segment, relativePath = currentPath)
                }
            }
            current.tracks.add(track)
        }

        fun freeze(node: MutableNode): FolderNode {
            val sortedTracks = node.tracks.sortedWith { lhs, rhs ->
                val numCmp = (lhs.trackNumber ?: Int.MAX_VALUE).compareTo(rhs.trackNumber ?: Int.MAX_VALUE)
                if (numCmp != 0) {
                    numCmp
                } else {
                    val nameCmp = AudioFileSupport.naturalCompare(lhs.fileName, rhs.fileName)
                    if (nameCmp != 0) nameCmp else lhs.id.compareTo(rhs.id)
                }
            }
            val sortedChildren = node.children.values
                .sortedWith { a, b ->
                    val nameCmp = AudioFileSupport.naturalCompare(a.name, b.name)
                    if (nameCmp != 0) nameCmp else a.relativePath.compareTo(b.relativePath)
                }
                .map(::freeze)

            return FolderNode(
                id = FolderNode.nodeId(source.id, node.relativePath),
                sourceId = source.id,
                name = node.name,
                relativePath = node.relativePath,
                directTracks = sortedTracks,
                subfolders = sortedChildren
            )
        }

        return freeze(root)
    }
}
