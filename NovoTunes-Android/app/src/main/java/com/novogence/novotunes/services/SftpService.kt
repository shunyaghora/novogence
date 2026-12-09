package com.novogence.novotunes.services

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.JSch
import com.jcraft.jsch.Session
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
import java.util.Properties

data class SftpEndpoint(
    val host: String,
    val port: Int = 22,
    val username: String? = null,
    val remotePath: String
) {
    val sshDestination: String
        get() = if (!username.isNullOrEmpty()) "$username@$host" else host

    companion object {
        /**
         * Parses `sftp://[user@]host[:port]/path`, `ssh://[user@]host[:port]/path`, or `[user@]host:/path`.
         */
        fun parse(
            location: String,
            overrideUsername: String? = null,
            overridePort: Int? = null
        ): SftpEndpoint? {
            val trimmed = location.trim()
            if (trimmed.isEmpty()) return null

            if ("://" in trimmed) {
                val uri = try {
                    URI(trimmed.replace(" ", "%20"))
                } catch (_: Exception) {
                    return null
                }
                val host = uri.host?.takeIf { it.isNotEmpty() } ?: return null
                val uriUser = uri.userInfo?.substringBefore(':')?.takeIf { it.isNotEmpty() }
                val user = overrideUsername?.takeIf { it.isNotBlank() } ?: uriUser
                val port = overridePort ?: uri.port.takeIf { it > 0 } ?: 22
                val decodedPath = try {
                    URLDecoder.decode(uri.rawPath ?: "", "UTF-8")
                } catch (_: Exception) {
                    uri.path ?: ""
                }.ifEmpty { "/" }
                return SftpEndpoint(host = host, port = port, username = user, remotePath = decodedPath)
            }

            // SCP style: [user@]host:/path/to/music
            val colonIdx = trimmed.indexOf(':')
            if (colonIdx <= 0 || colonIdx == trimmed.lastIndex) return null
            val hostPart = trimmed.substring(0, colonIdx)
            val pathPart = trimmed.substring(colonIdx + 1)
            if (hostPart.isEmpty() || pathPart.isEmpty()) return null

            val atIdx = hostPart.indexOf('@')
            val parsedUser = if (atIdx > 0) hostPart.substring(0, atIdx) else null
            val parsedHost = if (atIdx >= 0) hostPart.substring(atIdx + 1) else hostPart
            if (parsedHost.isEmpty()) return null

            val finalUser = overrideUsername?.takeIf { it.isNotBlank() } ?: parsedUser
            return SftpEndpoint(
                host = parsedHost,
                port = overridePort ?: 22,
                username = finalUser,
                remotePath = pathPart
            )
        }
    }
}

class SftpService(private val cacheManager: RemoteCacheManager) {

    private fun openSession(
        endpoint: SftpEndpoint,
        password: String?,
        privateKeyPem: String?
    ): Session {
        val jsch = JSch()
        if (!privateKeyPem.isNullOrBlank()) {
            val keyBytes = privateKeyPem.toByteArray(Charsets.UTF_8)
            val passphraseBytes = password?.takeIf { it.isNotEmpty() }?.toByteArray(Charsets.UTF_8)
            jsch.addIdentity("novotunes-key", keyBytes, null, passphraseBytes)
        }

        val user = endpoint.username?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("SSH/SFTP requires a username (either in URL or Username field).")

        val session = jsch.getSession(user, endpoint.host, endpoint.port)
        if (privateKeyPem.isNullOrBlank() && !password.isNullOrEmpty()) {
            session.setPassword(password)
        }
        val config = Properties().apply {
            put("StrictHostKeyChecking", "no")
            put("PreferredAuthentications", "publickey,password,keyboard-interactive")
        }
        session.setConfig(config)
        session.connect(15_000)
        return session
    }

    suspend fun scan(
        source: MusicSource,
        password: String? = null,
        privateKeyPem: String? = null
    ): FolderNode = withContext(Dispatchers.IO) {
        val endpoint = SftpEndpoint.parse(
            location = source.location,
            overrideUsername = source.username,
            overridePort = source.sshPort
        ) ?: throw IllegalArgumentException(
            "Invalid SFTP address: ${source.location}. Use format sftp://user@host/path/to/music"
        )

        val tracks = mutableListOf<Track>()
        val rootPath = if (endpoint.remotePath == "/") "/" else endpoint.remotePath.trimEnd('/')
        val visited = hashSetOf<String>()

        val session = openSession(endpoint, password, privateKeyPem)
        try {
            val channel = session.openChannel("sftp") as ChannelSftp
            channel.connect(15_000)
            try {
                walkRemoteDir(
                    sftp = channel,
                    remoteDir = rootPath,
                    relativeFolderPath = "",
                    source = source,
                    recursive = source.recursive,
                    visited = visited,
                    tracks = tracks
                )
            } finally {
                channel.disconnect()
            }
        } finally {
            session.disconnect()
        }

        FolderTreeBuilder.buildTree(source, tracks)
    }

    private fun walkRemoteDir(
        sftp: ChannelSftp,
        remoteDir: String,
        relativeFolderPath: String,
        source: MusicSource,
        recursive: Boolean,
        visited: MutableSet<String>,
        tracks: MutableList<Track>
    ) {
        if (!visited.add(remoteDir)) return

        val entries = try {
            @Suppress("UNCHECKED_CAST")
            sftp.ls(remoteDir) as java.util.Vector<ChannelSftp.LsEntry>
        } catch (e: Exception) {
            if (relativeFolderPath.isEmpty()) throw e
            return
        }

        data class AudioEntry(val remotePath: String, val name: String, val size: Long)
        val audioFiles = mutableListOf<AudioEntry>()
        val childDirs = mutableListOf<Pair<String, String>>()

        for (entry in entries) {
            val name = entry.filename
            if (name == "." || name == ".." || name.isNullOrEmpty()) continue
            val attrs = entry.attrs ?: continue
            val fullPath = if (remoteDir == "/") "/$name" else "$remoteDir/$name"

            if (attrs.isDir) {
                if (!AudioFileSupport.shouldSkipDirectory(name)) {
                    childDirs.add(fullPath to name)
                }
            } else {
                if (AudioFileSupport.shouldSkipFile(name)) continue
                if (AudioFileSupport.isSupportedAudioFile(name)) {
                    audioFiles.add(AudioEntry(fullPath, name, attrs.size))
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
                    location = TrackLocation.Sftp(source.id, item.remotePath),
                    fileSize = item.size
                )
            )
        }

        if (!recursive) return

        childDirs.sortWith { a, b -> AudioFileSupport.naturalCompare(a.second, b.second) }
        for ((childRemote, childName) in childDirs) {
            val nextRel = if (relativeFolderPath.isEmpty()) childName else "$relativeFolderPath/$childName"
            walkRemoteDir(
                sftp = sftp,
                remoteDir = childRemote,
                relativeFolderPath = nextRel,
                source = source,
                recursive = true,
                visited = visited,
                tracks = tracks
            )
        }
    }

    suspend fun ensureLocalCachedFile(
        source: MusicSource,
        remotePath: String,
        password: String? = null,
        privateKeyPem: String? = null
    ): File = withContext(Dispatchers.IO) {
        val fileName = remotePath.substringAfterLast('/')
        val ext = AudioFileSupport.extensionOf(fileName)
        cacheManager.existingCachedFile(source.id, remotePath, ext)?.let { return@withContext it }

        val endpoint = SftpEndpoint.parse(
            location = source.location,
            overrideUsername = source.username,
            overridePort = source.sshPort
        ) ?: throw IllegalArgumentException("Invalid SFTP address: ${source.location}")

        val dest = cacheManager.cachedFile(source.id, remotePath, ext)
        val part = File(dest.parentFile, "${dest.name}.part")
        if (part.exists()) part.delete()

        val session = openSession(endpoint, password, privateKeyPem)
        try {
            val channel = session.openChannel("sftp") as ChannelSftp
            channel.connect(15_000)
            try {
                part.outputStream().use { output ->
                    channel.get(remotePath, output)
                }
            } finally {
                channel.disconnect()
            }
        } catch (e: Exception) {
            part.delete()
            throw e
        } finally {
            session.disconnect()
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
