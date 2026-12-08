package com.novogence.novochat.data.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.novogence.novochat.data.models.ChatAttachment
import com.novogence.novochat.data.models.ChatMessage
import com.novogence.novochat.data.models.Conversation
import com.novogence.novochat.data.models.ConversationSummary
import com.novogence.novochat.data.models.MessageRole
import com.novogence.novochat.data.models.ToolCallRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class DatabaseManager(context: Context) {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val helper = ChatDatabaseHelper(context.applicationContext)

    private class ChatDatabaseHelper(context: Context) :
        SQLiteOpenHelper(context, "chats.sqlite", null, 1) {

        override fun onConfigure(db: SQLiteDatabase) {
            super.onConfigure(db)
            db.setForeignKeyConstraintsEnabled(true)
            db.enableWriteAheadLogging()
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS conversations (
                    id TEXT PRIMARY KEY,
                    title TEXT NOT NULL,
                    is_pinned INTEGER NOT NULL DEFAULT 0,
                    provider_id TEXT,
                    model_id TEXT,
                    created_at INTEGER NOT NULL,
                    updated_at INTEGER NOT NULL
                );
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS messages (
                    id TEXT PRIMARY KEY,
                    conversation_id TEXT NOT NULL,
                    position INTEGER NOT NULL,
                    role TEXT NOT NULL,
                    content TEXT NOT NULL,
                    reasoning TEXT NOT NULL DEFAULT '',
                    attachments_json TEXT NOT NULL DEFAULT '[]',
                    tool_calls_json TEXT NOT NULL DEFAULT '[]',
                    tool_call_id TEXT,
                    tool_name TEXT,
                    model_id TEXT,
                    created_at INTEGER NOT NULL,
                    FOREIGN KEY (conversation_id) REFERENCES conversations(id) ON DELETE CASCADE
                );
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE INDEX IF NOT EXISTS idx_messages_conversation_pos
                    ON messages(conversation_id, position);
                """.trimIndent()
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    suspend fun saveConversation(conversation: Conversation) = mutex.withLock {
        if (conversation.isTemporary) return@withLock
        withContext(Dispatchers.IO) {
            val db = helper.writableDatabase
            db.beginTransaction()
            try {
                val convValues = ContentValues().apply {
                    put("id", conversation.id)
                    put("title", conversation.title)
                    put("is_pinned", if (conversation.isPinned) 1 else 0)
                    put("provider_id", conversation.providerID)
                    put("model_id", conversation.modelID)
                    put("created_at", conversation.createdAtEpochMs)
                    put("updated_at", conversation.updatedAtEpochMs)
                }
                db.insertWithOnConflict("conversations", null, convValues, SQLiteDatabase.CONFLICT_REPLACE)

                db.delete("messages", "conversation_id = ?", arrayOf(conversation.id))

                conversation.messages.forEachIndexed { index, msg ->
                    val attJson = try {
                        json.encodeToString(msg.attachments)
                    } catch (_: Exception) {
                        "[]"
                    }
                    val tcJson = try {
                        json.encodeToString(msg.toolCalls)
                    } catch (_: Exception) {
                        "[]"
                    }
                    val msgValues = ContentValues().apply {
                        put("id", msg.id)
                        put("conversation_id", conversation.id)
                        put("position", index)
                        put("role", msg.role.name)
                        put("content", msg.content)
                        put("reasoning", msg.reasoning)
                        put("attachments_json", attJson)
                        put("tool_calls_json", tcJson)
                        put("tool_call_id", msg.toolCallID)
                        put("tool_name", msg.toolName)
                        put("model_id", msg.modelID)
                        put("created_at", msg.createdAtEpochMs)
                    }
                    db.insertOrThrow("messages", null, msgValues)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
    }

    suspend fun listConversationSummaries(searchQuery: String = ""): List<ConversationSummary> = mutex.withLock {
        withContext(Dispatchers.IO) {
            val db = helper.readableDatabase
            val trimmed = searchQuery.trim()
            val cursor = if (trimmed.isEmpty()) {
                db.rawQuery(
                    """
                    SELECT c.id, c.title, c.is_pinned, c.provider_id, c.model_id, c.created_at, c.updated_at,
                           (SELECT COUNT(*) FROM messages m WHERE m.conversation_id = c.id) AS msg_count
                    FROM conversations c
                    ORDER BY c.is_pinned DESC, c.updated_at DESC;
                    """.trimIndent(),
                    null
                )
            } else {
                val pattern = "%$trimmed%"
                db.rawQuery(
                    """
                    SELECT DISTINCT c.id, c.title, c.is_pinned, c.provider_id, c.model_id, c.created_at, c.updated_at,
                           (SELECT COUNT(*) FROM messages m2 WHERE m2.conversation_id = c.id) AS msg_count
                    FROM conversations c
                    LEFT JOIN messages m ON m.conversation_id = c.id
                    WHERE c.title LIKE ? COLLATE NOCASE
                       OR m.content LIKE ? COLLATE NOCASE
                    ORDER BY c.is_pinned DESC, c.updated_at DESC;
                    """.trimIndent(),
                    arrayOf(pattern, pattern)
                )
            }

            val results = mutableListOf<ConversationSummary>()
            cursor.use { c ->
                while (c.moveToNext()) {
                    results.add(
                        ConversationSummary(
                            id = c.getString(0),
                            title = c.getString(1) ?: "Untitled Chat",
                            isPinned = c.getInt(2) != 0,
                            providerID = if (c.isNull(3)) null else c.getString(3),
                            modelID = if (c.isNull(4)) null else c.getString(4),
                            createdAtEpochMs = c.getLong(5),
                            updatedAtEpochMs = c.getLong(6),
                            messageCount = c.getInt(7)
                        )
                    )
                }
            }
            results
        }
    }

    suspend fun loadConversation(id: String): Conversation? = mutex.withLock {
        withContext(Dispatchers.IO) {
            val db = helper.readableDatabase
            var title = "Untitled Chat"
            var isPinned = false
            var providerID: String? = null
            var modelID: String? = null
            var createdAt = System.currentTimeMillis()
            var updatedAt = System.currentTimeMillis()

            val convCursor = db.rawQuery(
                "SELECT id, title, is_pinned, provider_id, model_id, created_at, updated_at FROM conversations WHERE id = ?;",
                arrayOf(id)
            )
            convCursor.use { c ->
                if (!c.moveToFirst()) return@withContext null
                title = c.getString(1) ?: "Untitled Chat"
                isPinned = c.getInt(2) != 0
                providerID = if (c.isNull(3)) null else c.getString(3)
                modelID = if (c.isNull(4)) null else c.getString(4)
                createdAt = c.getLong(5)
                updatedAt = c.getLong(6)
            }

            val messages = mutableListOf<ChatMessage>()
            val msgCursor = db.rawQuery(
                """
                SELECT id, role, content, reasoning, attachments_json, tool_calls_json,
                       tool_call_id, tool_name, model_id, created_at
                FROM messages
                WHERE conversation_id = ?
                ORDER BY position ASC;
                """.trimIndent(),
                arrayOf(id)
            )
            msgCursor.use { c ->
                while (c.moveToNext()) {
                    val msgId = c.getString(0)
                    val role = try {
                        MessageRole.valueOf(c.getString(1))
                    } catch (_: Exception) {
                        MessageRole.user
                    }
                    val content = c.getString(2) ?: ""
                    val reasoning = c.getString(3) ?: ""
                    val attJson = c.getString(4) ?: "[]"
                    val tcJson = c.getString(5) ?: "[]"
                    val toolCallId = if (c.isNull(6)) null else c.getString(6)
                    val toolName = if (c.isNull(7)) null else c.getString(7)
                    val msgModel = if (c.isNull(8)) null else c.getString(8)
                    val msgCreatedAt = c.getLong(9)

                    val attachments = try {
                        json.decodeFromString<List<ChatAttachment>>(attJson)
                    } catch (_: Exception) {
                        emptyList()
                    }
                    val toolCalls = try {
                        json.decodeFromString<List<ToolCallRecord>>(tcJson)
                    } catch (_: Exception) {
                        emptyList()
                    }

                    messages.add(
                        ChatMessage(
                            id = msgId,
                            role = role,
                            content = content,
                            reasoning = reasoning,
                            attachments = attachments,
                            toolCalls = toolCalls,
                            toolCallID = toolCallId,
                            toolName = toolName,
                            modelID = msgModel,
                            createdAtEpochMs = msgCreatedAt,
                            isStreaming = false
                        )
                    )
                }
            }

            Conversation(
                id = id,
                title = title,
                isTemporary = false,
                isPinned = isPinned,
                providerID = providerID,
                modelID = modelID,
                messages = messages,
                createdAtEpochMs = createdAt,
                updatedAtEpochMs = updatedAt
            )
        }
    }

    suspend fun renameConversation(id: String, newTitle: String) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val values = ContentValues().apply {
                put("title", newTitle)
                put("updated_at", System.currentTimeMillis())
            }
            helper.writableDatabase.update("conversations", values, "id = ?", arrayOf(id))
        }
    }

    suspend fun setPinned(id: String, pinned: Boolean) = mutex.withLock {
        withContext(Dispatchers.IO) {
            val values = ContentValues().apply {
                put("is_pinned", if (pinned) 1 else 0)
            }
            helper.writableDatabase.update("conversations", values, "id = ?", arrayOf(id))
        }
    }

    suspend fun deleteConversation(id: String) = mutex.withLock {
        withContext(Dispatchers.IO) {
            helper.writableDatabase.delete("conversations", "id = ?", arrayOf(id))
        }
    }

    companion object {
        private val prettyJson = Json {
            prettyPrint = true
            encodeDefaults = true
        }

        fun exportMarkdown(conversation: Conversation): String {
            val lines = mutableListOf("# ${conversation.title}", "")
            conversation.modelID?.takeIf { it.isNotBlank() }?.let { model ->
                lines.add("_Model: `$model`_")
                lines.add("")
            }
            for (message in conversation.messages) {
                when (message.role) {
                    MessageRole.user -> {
                        lines.add("## User")
                        if (message.attachments.isNotEmpty()) {
                            val names = message.attachments.joinToString(", ") { it.filename }
                            lines.add("_Attachments: ${names}_")
                        }
                        lines.add(message.content)
                        lines.add("")
                    }

                    MessageRole.assistant -> {
                        val suffix = message.modelID?.let { " (`$it`)" } ?: ""
                        lines.add("## Assistant$suffix")
                        if (message.reasoning.isNotBlank()) {
                            lines.add("<details><summary>Reasoning</summary>\n\n${message.reasoning}\n\n</details>\n")
                        }
                        if (message.toolCalls.isNotEmpty()) {
                            for (tc in message.toolCalls) {
                                lines.add("> **Tool**: `${tc.displayName}` (${tc.source})")
                                tc.output?.let { out ->
                                    lines.add("> Output: ${out.take(500)}")
                                }
                            }
                            lines.add("")
                        }
                        lines.add(message.content)
                        lines.add("")
                    }

                    MessageRole.tool, MessageRole.system -> Unit
                }
            }
            return lines.joinToString("\n")
        }

        fun exportJSON(conversation: Conversation): String {
            return prettyJson.encodeToString(conversation)
        }
    }
}
