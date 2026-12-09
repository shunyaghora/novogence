package com.novogence.novotunes.data.storage

import android.content.Context
import com.novogence.novotunes.data.models.LastPlaybackState
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

class PlaybackStateStore(private val stateFile: File) {
    constructor(context: Context) : this(File(context.filesDir, "playback_state.json"))

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Synchronized
    fun load(): LastPlaybackState? {
        if (!stateFile.exists()) return null
        return try {
            val loaded = json.decodeFromString<LastPlaybackState>(stateFile.readText(Charsets.UTF_8))
            val safePos = loaded.positionSeconds.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            loaded.copy(positionSeconds = safePos)
        } catch (_: Throwable) {
            null
        }
    }

    @Synchronized
    fun save(state: LastPlaybackState) {
        try {
            stateFile.parentFile?.mkdirs()
            val safePos = state.positionSeconds.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
            val encoded = json.encodeToString(state.copy(positionSeconds = safePos))
            val tmp = File(stateFile.parentFile, "${stateFile.name}.tmp")
            tmp.writeText(encoded, Charsets.UTF_8)
            if (!tmp.renameTo(stateFile)) {
                stateFile.writeText(encoded, Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Throwable) {
        }
    }

    @Synchronized
    fun clear() {
        try {
            if (stateFile.exists()) stateFile.delete()
            val tmp = File(stateFile.parentFile, "${stateFile.name}.tmp")
            if (tmp.exists()) tmp.delete()
        } catch (_: Throwable) {
        }
    }
}
