package com.novogence.novotunes.data.storage

import android.content.Context
import com.novogence.novotunes.data.models.AppConfig
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class ConfigStore(private val configFile: File) {
    constructor(context: Context) : this(File(context.filesDir, "config.json"))

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val configPath: String get() = configFile.absolutePath

    @Synchronized
    fun load(): AppConfig {
        if (!configFile.exists()) return AppConfig()
        return try {
            json.decodeFromString<AppConfig>(configFile.readText(Charsets.UTF_8))
        } catch (_: Exception) {
            AppConfig()
        }
    }

    @Synchronized
    fun save(config: AppConfig) {
        configFile.parentFile?.mkdirs()
        val encoded = json.encodeToString(config)
        val tmp = File(configFile.parentFile, "${configFile.name}.tmp")
        tmp.writeText(encoded, Charsets.UTF_8)
        if (!tmp.renameTo(configFile)) {
            configFile.writeText(encoded, Charsets.UTF_8)
            tmp.delete()
        }
    }

    @Synchronized
    fun exportJson(config: AppConfig): String = json.encodeToString(config)
}
