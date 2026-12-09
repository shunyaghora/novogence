package com.novogence.novotunes.services

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import com.novogence.novotunes.data.models.AudioFileSupport
import com.novogence.novotunes.data.models.FolderNode
import com.novogence.novotunes.data.models.FolderTreeBuilder
import com.novogence.novotunes.data.models.MusicSource
import com.novogence.novotunes.data.models.Track
import com.novogence.novotunes.data.models.TrackLocation
import com.novogence.novotunes.data.storage.RemoteCacheManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.util.EnumSet
import java.util.Locale
import java.util.concurrent.TimeUnit

data class SmbEndpoint(
    val host: String,
    val port: Int = 445,
    val shareName: String,
    val subPath: String = "",
    val username: String? = null,
    val domain: String? = null
) {
    companion object {
        /**
         * Parses `smb://[user@]host[:port]/share[/subpath]` or `cifs://...`
         */
        fun parse(
            location: String,
            overrideUsername: String? = null,
            overrideDomain: String? = null
        ): SmbEndpoint? {
            val trimmed = location.trim()
            if (trimmed.isEmpty()) return null
            val uri = try {
                URI(trimmed.replace(" ", "%20"))
            } catch (_: Exception) {
                return null
            }
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
            if (scheme != "smb" && scheme != "cifs") return null
            val host = uri.host?.takeIf { it.isNotEmpty() } ?: return null
            val port = if (uri.port > 0) uri.port else 445

            val rawPath = try {
                URLDecoder.decode(uri.rawPath ?: "", "UTF-8")
            } catch (_: Exception) {
                uri.path ?: ""
            }
            val segments = rawPath.split('/').filter { it.isNotEmpty() }
            if (segments.isEmpty()) return null

            val shareName = segments.first()
            val subPath = segments.drop(1).joinToString("\\")

            val userInfo = uri.userInfo
            var parsedUser: String? = null
            var parsedDomain: String? = null
            if (!userInfo.isNullOrEmpty()) {
                val userOnly = userInfo.substringBefore(':')
                if (';' in userOnly) {
                    parsedDomain = userOnly.substringBefore(';')
                    parsedUser = userOnly.substringAfter(';')
                } else {
                    parsedUser = userOnly
                }
            }

            val finalUser = overrideUsername?.takeIf { it.isNotBlank() } ?: parsedUser
            val finalDomain = overrideDomain?.takeIf { it.isNotBlank() } ?: parsedDomain

            return SmbEndpoint(
                host = host,
                port = port,
                shareName = shareName,
                subPath = subPath,
                username = finalUser,
                domain = finalDomain
            )
        }
    }
}

class SmbService(private val cacheManager: RemoteCacheManager) {

    private fun createClient(): SMBClient {
        val config = SmbConfig.builder()
            .withTimeout(15, TimeUnit.SECONDS)
            .withSoTimeout(30, TimeUnit.SECONDS)
            .build()
        return SMBClient(config)
    }

    private fun authContext(username: String?, password: String?, domain: String?): AuthenticationContext {
        return if (username.isNullOrBlank()) {
            AuthenticationContext.guest()
        } else {
            AuthenticationContext(username, (password ?: "").toCharArray(), domain ?: "")
        }
    }

    suspend fun scan(source: MusicSource, password: String? = null): FolderNode =
        withContext(Dispatchers.IO) {
            val endpoint = SmbEndpoint.parse(
                location = source.location,
                overrideUsername = source.username,
                overrideDomain = source.smbDomain
            ) ?: throw IllegalArgumentException(
                "Invalid SMB URL: ${source.location}. Use format smb://host/share[/folder]"
            )

            val tracks = mutableListOf<Track>()

            createClient().use { client ->
                client.connect(endpoint.host, endpoint.port).use { connection ->
                    val session = connection.authenticate(
                        authContext(endpoint.username, password, endpoint.domain)
                    )
                    session.use { s ->
                        val share = s.connectShare(endpoint.shareName) as? DiskShare
                            ?: throw IllegalStateException("Share \"${endpoint.shareName}\" is not a disk share.")
                        share.use { diskShare ->
                            walkShareDir(
                                share = diskShare,
                                smbDirPath = endpoint.subPath,
                                relativeFolderPath = "",
                                source = source,
                                recursive = source.recursive,
                                tracks = tracks
                            )
                        }
                    }
                }
            }

            FolderTreeBuilder.buildTree(source, tracks)
        }

    private fun walkShareDir(
        share: DiskShare,
        smbDirPath: String,
        relativeFolderPath: String,
        source: MusicSource,
        recursive: Boolean,
        tracks: MutableList<Track>
    ) {
        val listing = try {
            share.list(smbDirPath)
        } catch (e: Exception) {
            if (relativeFolderPath.isEmpty()) throw e
            return
        }

        data class AudioEntry(val smbPath: String, val name: String, val size: Long)
        val audioFiles = mutableListOf<AudioEntry>()
        val childDirs = mutableListOf<Pair<String, String>>()
        var coverSmbPath: String? = null

        for (info in listing) {
            val name = info.fileName
            if (name == "." || name == ".." || name.isNullOrEmpty()) continue
            val isDir = (info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            val childSmbPath = if (smbDirPath.isEmpty()) name else "$smbDirPath\\$name"

            if (isDir) {
                if (!AudioFileSupport.shouldSkipDirectory(name)) {
                    childDirs.add(childSmbPath to name)
                }
            } else {
                if (AudioFileSupport.shouldSkipFile(name)) continue
                if (coverSmbPath == null && AudioFileSupport.isCoverImage(name)) {
                    coverSmbPath = "smb-cover://${source.id}/$childSmbPath"
                } else if (AudioFileSupport.isSupportedAudioFile(name)) {
                    audioFiles.add(AudioEntry(childSmbPath, name, info.endOfFile))
                }
            }
        }

        for (item in audioFiles) {
            tracks.add(
                Track.create(
                    sourceId = source.id,
                    sourceName = source.name,
                    relativeFolderPath = relativeFolderPath,
                    fileName = item.name,
                    location = TrackLocation.Smb(source.id, item.smbPath),
                    fileSize = item.size,
                    folderArtworkUri = coverSmbPath
                )
            )
        }

        if (!recursive) return

        childDirs.sortWith { a, b -> AudioFileSupport.naturalCompare(a.second, b.second) }
        for ((childSmb, childName) in childDirs) {
            val nextRel = if (relativeFolderPath.isEmpty()) childName else "$relativeFolderPath/$childName"
            walkShareDir(
                share = share,
                smbDirPath = childSmb,
                relativeFolderPath = nextRel,
                source = source,
                recursive = true,
                tracks = tracks
            )
        }
    }

    suspend fun ensureLocalCachedFile(
        source: MusicSource,
        remoteSmbPath: String,
        password: String? = null
    ): File = withContext(Dispatchers.IO) {
        val fileName = remoteSmbPath.substringAfterLast('\\').substringAfterLast('/')
        val ext = AudioFileSupport.extensionOf(fileName)
        cacheManager.existingCachedFile(source.id, remoteSmbPath, ext)?.let { return@withContext it }

        val endpoint = SmbEndpoint.parse(
            location = source.location,
            overrideUsername = source.username,
            overrideDomain = source.smbDomain
        ) ?: throw IllegalArgumentException("Invalid SMB URL: ${source.location}")

        val dest = cacheManager.cachedFile(source.id, remoteSmbPath, ext)
        val part = File(dest.parentFile, "${dest.name}.part")
        if (part.exists()) part.delete()

        try {
            createClient().use { client ->
                client.connect(endpoint.host, endpoint.port).use { connection ->
                    val session = connection.authenticate(
                        authContext(endpoint.username, password, endpoint.domain)
                    )
                    session.use { s ->
                        val share = s.connectShare(endpoint.shareName) as? DiskShare
                            ?: throw IllegalStateException("Share \"${endpoint.shareName}\" is not a disk share.")
                        share.use { diskShare ->
                            diskShare.openFile(
                                remoteSmbPath,
                                EnumSet.of(AccessMask.GENERIC_READ),
                                null,
                                SMB2ShareAccess.ALL,
                                SMB2CreateDisposition.FILE_OPEN,
                                null
                            ).use { remoteFile ->
                                remoteFile.inputStream.use { input ->
                                    part.outputStream().use { output ->
                                        input.copyTo(output, bufferSize = 64 * 1024)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            part.delete()
            throw e
        }

        if (dest.exists()) dest.delete()
        if (!part.renameTo(dest)) {
            part.copyTo(dest, overwrite = true)
            part.delete()
        }
        cacheManager.pruneIfNeeded()
        dest
    }
}
