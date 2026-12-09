package com.novogence.novotunes.services

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.novogence.novotunes.data.models.AudioFileSupport
import com.novogence.novotunes.data.models.FolderNode
import com.novogence.novotunes.data.models.FolderTreeBuilder
import com.novogence.novotunes.data.models.MusicSource
import com.novogence.novotunes.data.models.Track
import com.novogence.novotunes.data.models.TrackLocation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class LocalFolderScanner(private val context: Context) {

    suspend fun scan(source: MusicSource): FolderNode = withContext(Dispatchers.IO) {
        val location = source.location.trim()
        if (location.startsWith("content://")) {
            scanSafTree(source, Uri.parse(location))
        } else {
            scanFileSystem(source, File(location))
        }
    }

    private fun scanSafTree(source: MusicSource, treeUri: Uri): FolderNode {
        val rootDocId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid folder URI: ${source.location}", e)
        }

        val tracks = mutableListOf<Track>()
        val visitedDocIds = hashSetOf<String>()

        walkSafDocument(
            treeUri = treeUri,
            parentDocId = rootDocId,
            relativeFolderPath = "",
            source = source,
            recursive = source.recursive,
            visited = visitedDocIds,
            tracks = tracks
        )

        return FolderTreeBuilder.buildTree(source, tracks)
    }

    private fun walkSafDocument(
        treeUri: Uri,
        parentDocId: String,
        relativeFolderPath: String,
        source: MusicSource,
        recursive: Boolean,
        visited: MutableSet<String>,
        tracks: MutableList<Track>
    ) {
        if (!visited.add(parentDocId)) return

        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentDocId)
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE
        )

        data class AudioCandidate(val uriString: String, val name: String, val size: Long?)
        data class SubdirCandidate(val docId: String, val name: String)

        val audioFiles = mutableListOf<AudioCandidate>()
        val childDirs = mutableListOf<SubdirCandidate>()
        var folderCoverUri: String? = null

        val cursor = try {
            context.contentResolver.query(childrenUri, projection, null, null, null)
        } catch (se: SecurityException) {
            if (relativeFolderPath.isEmpty()) {
                throw SecurityException(
                    "Folder permission lost. Please re-select \"${source.name}\" in Settings.",
                    se
                )
            }
            null
        } catch (e: Exception) {
            if (relativeFolderPath.isEmpty()) throw e
            null
        }

        cursor?.use { c ->
            val idIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
            val nameIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
            val mimeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
            val sizeIdx = c.getColumnIndex(DocumentsContract.Document.COLUMN_SIZE)

            while (c.moveToNext()) {
                val docId = if (idIdx >= 0) c.getString(idIdx) else continue
                val name = if (nameIdx >= 0) c.getString(nameIdx) else continue
                if (name.isNullOrEmpty()) continue
                val mime = if (mimeIdx >= 0) c.getString(mimeIdx) ?: "" else ""
                val size = if (sizeIdx >= 0 && !c.isNull(sizeIdx)) c.getLong(sizeIdx) else null

                val isDir = mime == DocumentsContract.Document.MIME_TYPE_DIR
                if (isDir) {
                    if (!AudioFileSupport.shouldSkipDirectory(name)) {
                        childDirs.add(SubdirCandidate(docId, name))
                    }
                } else {
                    if (AudioFileSupport.shouldSkipFile(name)) continue
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId).toString()
                    if (folderCoverUri == null && AudioFileSupport.isCoverImage(name)) {
                        folderCoverUri = docUri
                    } else if (AudioFileSupport.isSupportedAudioFile(name)) {
                        audioFiles.add(AudioCandidate(docUri, name, size))
                    }
                }
            }
        }

        val seenNames = hashSetOf<String>()
        for (item in audioFiles) {
            val isDuplicateName = !seenNames.add(item.name.lowercase())
            val explicitId = if (isDuplicateName) {
                val baseRel = if (relativeFolderPath.isEmpty()) item.name else "$relativeFolderPath/${item.name}"
                "${source.id}::$baseRel#${item.uriString.hashCode()}"
            } else {
                null
            }
            tracks.add(
                Track.create(
                    sourceId = source.id,
                    sourceName = source.name,
                    relativeFolderPath = relativeFolderPath,
                    fileName = item.name,
                    location = TrackLocation.LocalUri(item.uriString),
                    fileSize = item.size,
                    folderArtworkUri = folderCoverUri,
                    explicitId = explicitId
                )
            )
        }

        if (!recursive) return

        childDirs.sortWith { a, b -> AudioFileSupport.naturalCompare(a.name, b.name) }
        for (dir in childDirs) {
            val nextRel = if (relativeFolderPath.isEmpty()) dir.name else "$relativeFolderPath/${dir.name}"
            walkSafDocument(
                treeUri = treeUri,
                parentDocId = dir.docId,
                relativeFolderPath = nextRel,
                source = source,
                recursive = true,
                visited = visited,
                tracks = tracks
            )
        }
    }

    fun scanFileSystem(source: MusicSource, rootDir: File): FolderNode {
        if (!rootDir.exists()) {
            throw IllegalArgumentException("Folder does not exist: ${rootDir.path}")
        }
        if (!rootDir.isDirectory) {
            throw IllegalArgumentException("Path is not a folder: ${rootDir.path}")
        }
        if (!rootDir.canRead()) {
            throw SecurityException("Permission denied reading folder: ${rootDir.path}. Use the folder picker or grant audio storage permission.")
        }

        val tracks = mutableListOf<Track>()
        val visited = hashSetOf<String>()

        walkFileDir(
            dir = rootDir,
            relativeFolderPath = "",
            source = source,
            recursive = source.recursive,
            visited = visited,
            tracks = tracks
        )

        return FolderTreeBuilder.buildTree(source, tracks)
    }

    private fun walkFileDir(
        dir: File,
        relativeFolderPath: String,
        source: MusicSource,
        recursive: Boolean,
        visited: MutableSet<String>,
        tracks: MutableList<Track>
    ) {
        val canonical = try {
            dir.canonicalPath
        } catch (_: Exception) {
            dir.absolutePath
        }
        if (!visited.add(canonical)) return

        val entries = dir.listFiles() ?: return

        var folderCoverUri: String? = null
        val audioFiles = mutableListOf<File>()
        val childDirs = mutableListOf<File>()

        for (entry in entries) {
            val name = entry.name
            if (entry.isDirectory) {
                if (!AudioFileSupport.shouldSkipDirectory(name)) {
                    childDirs.add(entry)
                }
            } else if (entry.isFile) {
                if (AudioFileSupport.shouldSkipFile(name)) continue
                if (folderCoverUri == null && AudioFileSupport.isCoverImage(name)) {
                    folderCoverUri = Uri.fromFile(entry).toString()
                } else if (AudioFileSupport.isSupportedAudioFile(name)) {
                    audioFiles.add(entry)
                }
            }
        }

        for (file in audioFiles) {
            tracks.add(
                Track.create(
                    sourceId = source.id,
                    sourceName = source.name,
                    relativeFolderPath = relativeFolderPath,
                    fileName = file.name,
                    location = TrackLocation.LocalFile(file.absolutePath),
                    fileSize = file.length(),
                    folderArtworkUri = folderCoverUri
                )
            )
        }

        if (!recursive) return

        childDirs.sortWith { a, b -> AudioFileSupport.naturalCompare(a.name, b.name) }
        for (child in childDirs) {
            val nextRel = if (relativeFolderPath.isEmpty()) child.name else "$relativeFolderPath/${child.name}"
            walkFileDir(
                dir = child,
                relativeFolderPath = nextRel,
                source = source,
                recursive = true,
                visited = visited,
                tracks = tracks
            )
        }
    }
}
