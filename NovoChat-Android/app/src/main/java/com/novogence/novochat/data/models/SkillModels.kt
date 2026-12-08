package com.novogence.novochat.data.models

import kotlinx.serialization.Serializable

@Serializable
data class SkillDefinition(
    val id: String,
    val slug: String,
    val name: String,
    val description: String,
    val instructions: String,
    val filePath: String,
    val isManaged: Boolean
) {
    val estimatedTokens: Int
        get() = maxOf(1, instructions.length / 4)

    companion object {
        fun makeSlug(raw: String): String {
            val mapped = raw.lowercase().map { ch ->
                if (ch.isLetterOrDigit()) ch else '-'
            }.joinToString("")
            val collapsed = mapped.split('-').filter { it.isNotEmpty() }.joinToString("-")
            return collapsed.ifEmpty { "skill" }
        }
    }
}
