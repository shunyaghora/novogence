package com.novogence.novochat.data.storage

import android.content.Context
import com.novogence.novochat.data.models.AppConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class ConfigStore(private val baseDir: File) {
    constructor(context: Context) : this(context.filesDir)

    private val mutex = Mutex()
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val configFile: File
        get() = File(baseDir, "config.json")

    suspend fun load(): AppConfig = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (!configFile.exists()) {
                return@withContext AppConfig().normalized()
            }
            try {
                val raw = configFile.readText(Charsets.UTF_8)
                json.decodeFromString<AppConfig>(raw).normalized()
            } catch (_: Exception) {
                AppConfig().normalized()
            }
        }
    }

    suspend fun save(config: AppConfig) = mutex.withLock {
        withContext(Dispatchers.IO) {
            baseDir.mkdirs()
            val encoded = json.encodeToString(config.normalized())
            val tmp = File(baseDir, "config.json.tmp")
            tmp.writeText(encoded, Charsets.UTF_8)
            if (!tmp.renameTo(configFile)) {
                configFile.writeText(encoded, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}
