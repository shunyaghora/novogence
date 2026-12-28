package com.novogence.novobot.data.models

import kotlinx.serialization.Serializable
import java.util.Locale
import java.util.UUID

@Serializable
data class SavedAutomationStep(
    val toolName: String,
    val displayName: String,
    val argumentsJSON: String
)

@Serializable
data class SavedAutomation(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val prompt: String = "",
    val steps: List<SavedAutomationStep> = emptyList(),
    val scheduleEnabled: Boolean = false,
    val scheduleHour: Int = 9,
    val scheduleMinute: Int = 0,
    val scheduleRepeatDaily: Boolean = true,
    val nextRunEpochMs: Long? = null,
    val skillIDs: List<String> = emptyList(),
    val webSearchEnabled: Boolean = false,
    val activeMCPServerIDs: List<String> = emptyList(),
    val hasSavedRunContext: Boolean = false,
    val lastRunEpochMs: Long? = null,
    val lastRunStatus: String? = null,
    val lastRunConversationId: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis()
) {
    val formattedScheduleTime: String
        get() = String.format(Locale.US, "%02d:%02d", scheduleHour.coerceIn(0, 23), scheduleMinute.coerceIn(0, 59))

    val scheduleLabel: String?
        get() = if (scheduleEnabled) {
            val cadence = if (scheduleRepeatDaily) "Daily" else "Once"
            "$cadence at $formattedScheduleTime"
        } else {
            null
        }
}
