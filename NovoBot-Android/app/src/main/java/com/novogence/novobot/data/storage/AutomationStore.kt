package com.novogence.novobot.data.storage

import android.content.Context
import com.novogence.novobot.data.models.SavedAutomation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Strictly local, app-private persistence for saved phone-use automations.
 */
class AutomationStore(private val context: Context) {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val file: File
        get() = File(context.filesDir, "saved_automations.json")

    suspend fun loadAll(): List<SavedAutomation> = withContext(Dispatchers.IO) {
        val target = file
        if (!target.exists()) return@withContext emptyList()
        runCatching {
            json.decodeFromString<List<SavedAutomation>>(target.readText(Charsets.UTF_8))
                .sortedByDescending { it.updatedAtEpochMs }
        }.getOrDefault(emptyList())
    }

    suspend fun saveAll(items: List<SavedAutomation>) = withContext(Dispatchers.IO) {
        val target = file
        val encoded = json.encodeToString(items)
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(encoded, Charsets.UTF_8)
        tmp.renameTo(target)
    }
}
