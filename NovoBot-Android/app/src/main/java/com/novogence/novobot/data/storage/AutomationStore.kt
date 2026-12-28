package com.novogence.novobot.data.storage

import android.content.Context
import com.novogence.novobot.data.models.SavedAutomation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Strictly local, app-private persistence for saved phone-use automations.
 * Synchronized across components (ViewModel, AlarmReceiver, ExecutionService) via a shared Mutex.
 */
class AutomationStore(private val baseDir: File) {
    constructor(context: Context) : this(context.filesDir)

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val file: File
        get() = File(baseDir, "saved_automations.json")

    suspend fun loadAll(): List<SavedAutomation> = storeMutex.withLock {
        readAllUnlocked()
    }

    suspend fun saveAll(items: List<SavedAutomation>) = storeMutex.withLock {
        writeAllUnlocked(items)
    }

    /**
     * Atomically loads, transforms, and persists the full list of saved automations
     * so concurrent AlarmReceiver / ExecutionService / ViewModel updates cannot overwrite each other.
     */
    suspend fun updateAll(
        transform: suspend (List<SavedAutomation>) -> List<SavedAutomation>
    ): List<SavedAutomation> = storeMutex.withLock {
        val current = readAllUnlocked()
        val updated = transform(current)
        writeAllUnlocked(updated)
        updated
    }

    private suspend fun readAllUnlocked(): List<SavedAutomation> = withContext(Dispatchers.IO) {
        val target = file
        if (!target.exists()) return@withContext emptyList()
        runCatching {
            json.decodeFromString<List<SavedAutomation>>(target.readText(Charsets.UTF_8))
                .sortedByDescending { it.updatedAtEpochMs }
        }.getOrDefault(emptyList())
    }

    private suspend fun writeAllUnlocked(items: List<SavedAutomation>) = withContext(Dispatchers.IO) {
        baseDir.mkdirs()
        val target = file
        val encoded = json.encodeToString(items)
        val tmp = File(baseDir, "${target.name}.tmp")
        tmp.writeText(encoded, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(encoded, Charsets.UTF_8)
            tmp.delete()
        }
    }

    companion object {
        private val storeMutex = Mutex()
    }
}
