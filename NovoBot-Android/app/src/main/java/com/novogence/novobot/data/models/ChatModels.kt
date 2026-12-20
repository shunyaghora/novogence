package com.novogence.novobot.data.models

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class MessageRole {
    system,
    user,
    assistant,
    tool
}

@Serializable
enum class AttachmentKind {
    image,
    document
}

@Serializable
data class ChatAttachment(
    val id: String = UUID.randomUUID().toString(),
    val filename: String,
    val kind: AttachmentKind,
    val mimeType: String,
    val fileSizeBytes: Int,
    val extractedText: String? = null,
    val ocrText: String? = null,
    val pageCount: Int? = null,
    val imageBase64: String? = null,
    val thumbnailBase64: String? = null,
    val truncated: Boolean = false,
    val originalCharacterCount: Int? = null
) {
    val estimatedTokens: Int
        get() {
            val chars = (extractedText?.length ?: 0) + (ocrText?.length ?: 0)
            return if (kind == AttachmentKind.image) {
                850 + (chars / 4)
            } else {
                maxOf(1, chars / 4)
            }
        }

    val formattedSize: String
        get() {
            val bytes = fileSizeBytes.toLong()
            return when {
                bytes < 1024 -> "$bytes B"
                bytes < 1024 * 1024 -> String.format("%.1f KB", bytes / 1024.0)
                else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
            }
        }
}

@Serializable
enum class ToolCallStatus {
    pendingApproval,
    running,
    completed,
    failed,
    rejected
}

@Serializable
data class ToolCallRecord(
    val id: String,
    val toolName: String,
    val displayName: String,
    val source: String,
    val argumentsJSON: String,
    val output: String? = null,
    val isError: Boolean = false,
    val status: ToolCallStatus = ToolCallStatus.running,
    val durationMs: Int? = null,
    val replayArgumentsJSON: String? = null,
    val fileUri: String? = null,
    val filePath: String? = null,
    val fileMimeType: String? = null,
    val fileDisplayName: String? = null
)

@Serializable
data class MessageStats(
    val promptTokens: Int? = null,
    val reasoningTokens: Int? = null,
    val outputTokens: Int? = null,
    val completionTokens: Int? = null,
    val prefillTokensPerSec: Double? = null,
    val decodeTokensPerSec: Double? = null,
    val timeToFirstTokenMs: Long? = null,
    val tokensEstimated: Boolean = false
)

@Serializable
data class ChatMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: MessageRole,
    val content: String,
    val reasoning: String = "",
    val attachments: List<ChatAttachment> = emptyList(),
    val toolCalls: List<ToolCallRecord> = emptyList(),
    val toolCallID: String? = null,
    val toolName: String? = null,
    val modelID: String? = null,
    val stats: MessageStats? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val isStreaming: Boolean = false
)

data class ConversationSummary(
    val id: String,
    val title: String,
    val isPinned: Boolean,
    val providerID: String?,
    val modelID: String?,
    val updatedAtEpochMs: Long,
    val createdAtEpochMs: Long,
    val messageCount: Int
)

@Serializable
data class Conversation(
    val id: String = UUID.randomUUID().toString(),
    val title: String = "Temporary Chat",
    val isTemporary: Boolean = true,
    val isPinned: Boolean = false,
    val providerID: String? = null,
    val modelID: String? = null,
    val messages: List<ChatMessage> = emptyList(),
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis()
) {
    val suggestedTitle: String
        get() {
            val firstUser = messages.firstOrNull { it.role == MessageRole.user }
                ?: return "New Chat"
            val cleaned = firstUser.content.trim().replace("\n", " ")
            if (cleaned.isEmpty()) {
                val firstFile = firstUser.attachments.firstOrNull()?.filename
                if (firstFile != null) return "Chat about $firstFile"
                return "New Chat"
            }
            return if (cleaned.length <= 48) {
                cleaned
            } else {
                cleaned.take(48).trim() + "..."
            }
        }
}
