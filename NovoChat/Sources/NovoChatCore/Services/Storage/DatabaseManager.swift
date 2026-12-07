import Foundation
import SQLite3

private let SQLITE_TRANSIENT = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

public enum DatabaseError: Error, LocalizedError {
    case openFailed(String)
    case executeFailed(String)
    case prepareFailed(String)

    public var errorDescription: String? {
        switch self {
        case .openFailed(let msg): return "Failed to open database: \(msg)"
        case .executeFailed(let msg): return "Database error: \(msg)"
        case .prepareFailed(let msg): return "Failed to prepare query: \(msg)"
        }
    }
}

private final class SQLiteConnectionHandle: @unchecked Sendable {
    let pointer: OpaquePointer
    init(pointer: OpaquePointer) {
        self.pointer = pointer
    }
    deinit {
        sqlite3_close(pointer)
    }
}

public actor DatabaseManager {
    private let dbURL: URL
    private let handle: SQLiteConnectionHandle
    private var db: OpaquePointer { handle.pointer }

    public init(directoryURL: URL = AppPaths.applicationSupportDirectory) throws {
        try FileManager.default.createDirectory(at: directoryURL, withIntermediateDirectories: true)
        self.dbURL = directoryURL.appendingPathComponent("chats.sqlite")

        var pointer: OpaquePointer?
        if sqlite3_open(dbURL.path, &pointer) != SQLITE_OK || pointer == nil {
            let msg = pointer.flatMap { String(cString: sqlite3_errmsg($0)) } ?? "Unknown SQLite error"
            if let pointer { sqlite3_close(pointer) }
            throw DatabaseError.openFailed(msg)
        }
        let opened = pointer!
        self.handle = SQLiteConnectionHandle(pointer: opened)
        try Self.initializeSchema(db: opened)
    }

    private static func initializeSchema(db: OpaquePointer?) throws {
        let sql = """
        PRAGMA foreign_keys = ON;
        PRAGMA journal_mode = WAL;

        CREATE TABLE IF NOT EXISTS conversations (
            id TEXT PRIMARY KEY,
            title TEXT NOT NULL,
            is_pinned INTEGER NOT NULL DEFAULT 0,
            provider_id TEXT,
            model_id TEXT,
            created_at REAL NOT NULL,
            updated_at REAL NOT NULL
        );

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
            created_at REAL NOT NULL,
            FOREIGN KEY (conversation_id) REFERENCES conversations(id) ON DELETE CASCADE
        );

        CREATE INDEX IF NOT EXISTS idx_messages_conversation_pos
            ON messages(conversation_id, position);
        """
        var errMsg: UnsafeMutablePointer<CChar>?
        if sqlite3_exec(db, sql, nil, nil, &errMsg) != SQLITE_OK {
            let msg = errMsg.map { String(cString: $0) } ?? "Schema init failed"
            sqlite3_free(errMsg)
            throw DatabaseError.executeFailed(msg)
        }
    }

    private func exec(_ sql: String) throws {
        var errMsg: UnsafeMutablePointer<CChar>?
        if sqlite3_exec(db, sql, nil, nil, &errMsg) != SQLITE_OK {
            let msg = errMsg.map { String(cString: $0) } ?? "SQL execution failed"
            sqlite3_free(errMsg)
            throw DatabaseError.executeFailed(msg)
        }
    }

    public func saveConversation(_ conversation: Conversation) throws {
        guard !conversation.isTemporary else { return }
        try exec("BEGIN IMMEDIATE TRANSACTION;")
        do {
            let upsertSQL = """
            INSERT INTO conversations (id, title, is_pinned, provider_id, model_id, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(id) DO UPDATE SET
                title = excluded.title,
                is_pinned = excluded.is_pinned,
                provider_id = excluded.provider_id,
                model_id = excluded.model_id,
                updated_at = excluded.updated_at;
            """
            var stmt: OpaquePointer?
            guard sqlite3_prepare_v2(db, upsertSQL, -1, &stmt, nil) == SQLITE_OK else {
                throw DatabaseError.prepareFailed(lastError())
            }
            defer { sqlite3_finalize(stmt) }

            bindText(stmt, 1, conversation.id.uuidString)
            bindText(stmt, 2, conversation.title)
            sqlite3_bind_int(stmt, 3, conversation.isPinned ? 1 : 0)
            bindOptionalText(stmt, 4, conversation.providerID?.uuidString)
            bindOptionalText(stmt, 5, conversation.modelID)
            sqlite3_bind_double(stmt, 6, conversation.createdAt.timeIntervalSince1970)
            sqlite3_bind_double(stmt, 7, conversation.updatedAt.timeIntervalSince1970)

            guard sqlite3_step(stmt) == SQLITE_DONE else {
                throw DatabaseError.executeFailed(lastError())
            }

            // Replace messages cleanly to preserve ordering & edits/regenerations.
            let deleteSQL = "DELETE FROM messages WHERE conversation_id = ?;"
            var delStmt: OpaquePointer?
            guard sqlite3_prepare_v2(db, deleteSQL, -1, &delStmt, nil) == SQLITE_OK else {
                throw DatabaseError.prepareFailed(lastError())
            }
            defer { sqlite3_finalize(delStmt) }
            bindText(delStmt, 1, conversation.id.uuidString)
            guard sqlite3_step(delStmt) == SQLITE_DONE else {
                throw DatabaseError.executeFailed(lastError())
            }

            let insertMsgSQL = """
            INSERT INTO messages (
                id, conversation_id, position, role, content, reasoning,
                attachments_json, tool_calls_json, tool_call_id, tool_name, model_id, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?);
            """
            var msgStmt: OpaquePointer?
            guard sqlite3_prepare_v2(db, insertMsgSQL, -1, &msgStmt, nil) == SQLITE_OK else {
                throw DatabaseError.prepareFailed(lastError())
            }
            defer { sqlite3_finalize(msgStmt) }

            let encoder = JSONEncoder()
            for (index, message) in conversation.messages.enumerated() {
                sqlite3_reset(msgStmt)
                sqlite3_clear_bindings(msgStmt)

                let attachmentsJSON = (try? String(data: encoder.encode(message.attachments), encoding: .utf8)) ?? "[]"
                let toolCallsJSON = (try? String(data: encoder.encode(message.toolCalls), encoding: .utf8)) ?? "[]"

                bindText(msgStmt, 1, message.id.uuidString)
                bindText(msgStmt, 2, conversation.id.uuidString)
                sqlite3_bind_int(msgStmt, 3, Int32(index))
                bindText(msgStmt, 4, message.role.rawValue)
                bindText(msgStmt, 5, message.content)
                bindText(msgStmt, 6, message.reasoning)
                bindText(msgStmt, 7, attachmentsJSON)
                bindText(msgStmt, 8, toolCallsJSON)
                bindOptionalText(msgStmt, 9, message.toolCallID)
                bindOptionalText(msgStmt, 10, message.toolName)
                bindOptionalText(msgStmt, 11, message.modelID)
                sqlite3_bind_double(msgStmt, 12, message.createdAt.timeIntervalSince1970)

                guard sqlite3_step(msgStmt) == SQLITE_DONE else {
                    throw DatabaseError.executeFailed(lastError())
                }
            }

            try exec("COMMIT;")
        } catch {
            try? exec("ROLLBACK;")
            throw error
        }
    }

    public func listConversationSummaries(searchQuery: String = "") throws -> [ConversationSummary] {
        let trimmed = searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        let sql: String
        if trimmed.isEmpty {
            sql = """
            SELECT c.id, c.title, c.is_pinned, c.provider_id, c.model_id, c.created_at, c.updated_at,
                   (SELECT COUNT(*) FROM messages m WHERE m.conversation_id = c.id) AS msg_count
            FROM conversations c
            ORDER BY c.is_pinned DESC, c.updated_at DESC;
            """
        } else {
            sql = """
            SELECT DISTINCT c.id, c.title, c.is_pinned, c.provider_id, c.model_id, c.created_at, c.updated_at,
                   (SELECT COUNT(*) FROM messages m2 WHERE m2.conversation_id = c.id) AS msg_count
            FROM conversations c
            LEFT JOIN messages m ON m.conversation_id = c.id
            WHERE c.title LIKE ? COLLATE NOCASE
               OR m.content LIKE ? COLLATE NOCASE
            ORDER BY c.is_pinned DESC, c.updated_at DESC;
            """
        }

        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK else {
            throw DatabaseError.prepareFailed(lastError())
        }
        defer { sqlite3_finalize(stmt) }

        if !trimmed.isEmpty {
            let pattern = "%\(trimmed)%"
            bindText(stmt, 1, pattern)
            bindText(stmt, 2, pattern)
        }

        var results: [ConversationSummary] = []
        while sqlite3_step(stmt) == SQLITE_ROW {
            guard let idStr = readText(stmt, 0), let id = UUID(uuidString: idStr) else { continue }
            let title = readText(stmt, 1) ?? "Untitled Chat"
            let isPinned = sqlite3_column_int(stmt, 2) != 0
            let providerID = readText(stmt, 3).flatMap(UUID.init(uuidString:))
            let modelID = readText(stmt, 4)
            let createdAt = Date(timeIntervalSince1970: sqlite3_column_double(stmt, 5))
            let updatedAt = Date(timeIntervalSince1970: sqlite3_column_double(stmt, 6))
            let count = Int(sqlite3_column_int(stmt, 7))
            results.append(
                ConversationSummary(
                    id: id,
                    title: title,
                    isPinned: isPinned,
                    providerID: providerID,
                    modelID: modelID,
                    updatedAt: updatedAt,
                    createdAt: createdAt,
                    messageCount: count
                )
            )
        }
        return results
    }

    public func loadConversation(id: UUID) throws -> Conversation? {
        let convSQL = """
        SELECT id, title, is_pinned, provider_id, model_id, created_at, updated_at
        FROM conversations WHERE id = ?;
        """
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, convSQL, -1, &stmt, nil) == SQLITE_OK else {
            throw DatabaseError.prepareFailed(lastError())
        }
        defer { sqlite3_finalize(stmt) }
        bindText(stmt, 1, id.uuidString)

        guard sqlite3_step(stmt) == SQLITE_ROW else {
            return nil
        }

        let title = readText(stmt, 1) ?? "Untitled Chat"
        let isPinned = sqlite3_column_int(stmt, 2) != 0
        let providerID = readText(stmt, 3).flatMap(UUID.init(uuidString:))
        let modelID = readText(stmt, 4)
        let createdAt = Date(timeIntervalSince1970: sqlite3_column_double(stmt, 5))
        let updatedAt = Date(timeIntervalSince1970: sqlite3_column_double(stmt, 6))

        let msgSQL = """
        SELECT id, role, content, reasoning, attachments_json, tool_calls_json,
               tool_call_id, tool_name, model_id, created_at
        FROM messages
        WHERE conversation_id = ?
        ORDER BY position ASC;
        """
        var msgStmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, msgSQL, -1, &msgStmt, nil) == SQLITE_OK else {
            throw DatabaseError.prepareFailed(lastError())
        }
        defer { sqlite3_finalize(msgStmt) }
        bindText(msgStmt, 1, id.uuidString)

        let decoder = JSONDecoder()
        var messages: [ChatMessage] = []
        while sqlite3_step(msgStmt) == SQLITE_ROW {
            let msgID = readText(msgStmt, 0).flatMap(UUID.init(uuidString:)) ?? UUID()
            let role = readText(msgStmt, 1).flatMap(MessageRole.init(rawValue:)) ?? .user
            let content = readText(msgStmt, 2) ?? ""
            let reasoning = readText(msgStmt, 3) ?? ""
            let attachmentsJSON = readText(msgStmt, 4) ?? "[]"
            let toolCallsJSON = readText(msgStmt, 5) ?? "[]"
            let toolCallID = readText(msgStmt, 6)
            let toolName = readText(msgStmt, 7)
            let msgModelID = readText(msgStmt, 8)
            let msgCreatedAt = Date(timeIntervalSince1970: sqlite3_column_double(msgStmt, 9))

            let attachments = (attachmentsJSON.data(using: .utf8).flatMap {
                try? decoder.decode([ChatAttachment].self, from: $0)
            }) ?? []
            let toolCalls = (toolCallsJSON.data(using: .utf8).flatMap {
                try? decoder.decode([ToolCallRecord].self, from: $0)
            }) ?? []

            messages.append(
                ChatMessage(
                    id: msgID,
                    role: role,
                    content: content,
                    reasoning: reasoning,
                    attachments: attachments,
                    toolCalls: toolCalls,
                    toolCallID: toolCallID,
                    toolName: toolName,
                    modelID: msgModelID,
                    createdAt: msgCreatedAt,
                    isStreaming: false
                )
            )
        }

        return Conversation(
            id: id,
            title: title,
            isTemporary: false,
            isPinned: isPinned,
            providerID: providerID,
            modelID: modelID,
            messages: messages,
            createdAt: createdAt,
            updatedAt: updatedAt
        )
    }

    public func renameConversation(id: UUID, newTitle: String) throws {
        let sql = "UPDATE conversations SET title = ?, updated_at = ? WHERE id = ?;"
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK else {
            throw DatabaseError.prepareFailed(lastError())
        }
        defer { sqlite3_finalize(stmt) }
        bindText(stmt, 1, newTitle)
        sqlite3_bind_double(stmt, 2, Date().timeIntervalSince1970)
        bindText(stmt, 3, id.uuidString)
        guard sqlite3_step(stmt) == SQLITE_DONE else {
            throw DatabaseError.executeFailed(lastError())
        }
    }

    public func setPinned(id: UUID, pinned: Bool) throws {
        let sql = "UPDATE conversations SET is_pinned = ? WHERE id = ?;"
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK else {
            throw DatabaseError.prepareFailed(lastError())
        }
        defer { sqlite3_finalize(stmt) }
        sqlite3_bind_int(stmt, 1, pinned ? 1 : 0)
        bindText(stmt, 2, id.uuidString)
        guard sqlite3_step(stmt) == SQLITE_DONE else {
            throw DatabaseError.executeFailed(lastError())
        }
    }

    public func deleteConversation(id: UUID) throws {
        let sql = "DELETE FROM conversations WHERE id = ?;"
        var stmt: OpaquePointer?
        guard sqlite3_prepare_v2(db, sql, -1, &stmt, nil) == SQLITE_OK else {
            throw DatabaseError.prepareFailed(lastError())
        }
        defer { sqlite3_finalize(stmt) }
        bindText(stmt, 1, id.uuidString)
        guard sqlite3_step(stmt) == SQLITE_DONE else {
            throw DatabaseError.executeFailed(lastError())
        }
    }

    public static func exportMarkdown(_ conversation: Conversation) -> String {
        var lines: [String] = ["# \(conversation.title)", ""]
        if let model = conversation.modelID {
            lines.append("_Model: `\(model)`_")
            lines.append("")
        }
        for message in conversation.messages {
            switch message.role {
            case .user:
                lines.append("## User")
                if !message.attachments.isEmpty {
                    let names = message.attachments.map(\.filename).joined(separator: ", ")
                    lines.append("_Attachments: \(names)_")
                }
                lines.append(message.content)
                lines.append("")
            case .assistant:
                lines.append("## Assistant" + (message.modelID.map { " (`\($0)`)" } ?? ""))
                if !message.reasoning.isEmpty {
                    lines.append("<details><summary>Reasoning</summary>\n\n\(message.reasoning)\n\n</details>\n")
                }
                if !message.toolCalls.isEmpty {
                    for tc in message.toolCalls {
                        lines.append("> **Tool**: `\(tc.displayName)` (\(tc.source))")
                        if let out = tc.output {
                            lines.append("> Output: \(out.prefix(500))")
                        }
                    }
                    lines.append("")
                }
                lines.append(message.content)
                lines.append("")
            case .tool, .system:
                continue
            }
        }
        return lines.joined(separator: "\n")
    }

    private func bindText(_ stmt: OpaquePointer?, _ idx: Int32, _ value: String) {
        sqlite3_bind_text(stmt, idx, value, -1, SQLITE_TRANSIENT)
    }

    private func bindOptionalText(_ stmt: OpaquePointer?, _ idx: Int32, _ value: String?) {
        if let value {
            bindText(stmt, idx, value)
        } else {
            sqlite3_bind_null(stmt, idx)
        }
    }

    private func readText(_ stmt: OpaquePointer?, _ col: Int32) -> String? {
        guard let cStr = sqlite3_column_text(stmt, col) else { return nil }
        return String(cString: cStr)
    }

    private func lastError() -> String {
        String(cString: sqlite3_errmsg(db))
    }
}
