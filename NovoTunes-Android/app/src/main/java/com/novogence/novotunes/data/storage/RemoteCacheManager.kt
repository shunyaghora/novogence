package com.novogence.novotunes.data.storage

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale

class RemoteCacheManager(
    val cacheRootDir: File,
    maxMB: Int = 512
) {
    constructor(context: Context, maxMB: Int = 512) : this(
        File(context.cacheDir, "NovoTunes/RemoteCache"),
        maxMB
    )

    private val mutex = Mutex()

    @Volatile
    var maxBytes: Long = maxMB.coerceAtLeast(64).toLong() * 1024L * 1024L
        private set

    fun updateLimit(maxMB: Int) {
        maxBytes = maxMB.coerceAtLeast(64).toLong() * 1024L * 1024L
    }

    fun cachedFile(sourceId: String, remoteKey: String, fileExtension: String): File {
        val hex = sha256Hex(remoteKey)
        val ext = fileExtension.trimStart('.').lowercase(Locale.ROOT).ifEmpty { "audio" }
        val sourceDir = File(cacheRootDir, sourceId)
        sourceDir.mkdirs()
        return File(sourceDir, "$hex.$ext")
    }

    suspend fun existingCachedFile(sourceId: String, remoteKey: String, fileExtension: String): File? =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val file = cachedFile(sourceId, remoteKey, fileExtension)
                if (file.exists() && file.isFile && file.length() > 0L) {
                    file.setLastModified(System.currentTimeMillis())
                    file
                } else {
                    null
                }
            }
        }

    suspend fun pruneIfNeeded() = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (!cacheRootDir.exists()) return@withContext
            val files = cacheRootDir.walkTopDown()
                .filter { it.isFile && !it.name.endsWith(".part") }
                .toList()

            var totalSize = files.sumOf { it.length() }
            if (totalSize <= maxBytes) return@withContext

            val targetSize = (maxBytes * 8L) / 10L
            for (file in files.sortedBy { it.lastModified() }) {
                val len = file.length()
                if (file.delete()) {
                    totalSize -= len
                }
                if (totalSize <= targetSize) break
            }
        }
    }

    suspend fun currentCacheSizeBytes(): Long = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (!cacheRootDir.exists()) return@withContext 0L
            cacheRootDir.walkTopDown()
                .filter { it.isFile }
                .sumOf { it.length() }
        }
    }

    suspend fun clearAll() = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (cacheRootDir.exists()) {
                cacheRootDir.deleteRecursively()
            }
        }
    }

    companion object {
        fun sha256Hex(value: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(Locale.US, it) }
        }

        fun formatByteSize(bytes: Long): String {
            if (bytes <= 0L) return "0 MB"
            val kb = bytes / 1024.0
            val mb = kb / 1024.0
            val gb = mb / 1024.0
            return when {
                gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
                mb >= 1.0 -> String.format(Locale.US, "%.1f MB", mb)
                kb >= 1.0 -> String.format(Locale.US, "%.0f KB", kb)
                else -> "$bytes B"
            }
        }
    }
}
