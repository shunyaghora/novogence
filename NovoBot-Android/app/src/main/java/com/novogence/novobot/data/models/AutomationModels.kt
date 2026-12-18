package com.novogence.novobot.data.models

import kotlinx.serialization.Serializable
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
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis()
)
