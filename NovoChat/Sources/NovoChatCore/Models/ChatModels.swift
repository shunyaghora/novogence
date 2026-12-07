import Foundation

public enum MessageRole: String, Codable, Sendable {
    case system
    case user
    case assistant
    case tool
}

public enum AttachmentKind: String, Codable, Sendable {
    case image
    case document
}

public struct ChatAttachment: Identifiable, Codable, Sendable, Equatable, Hashable {
    public var id: UUID
    public var filename: String
    public var kind: AttachmentKind
    public var mimeType: String
    public var fileSizeBytes: Int
    public var extractedText: String?
    public var ocrText: String?
    public var pageCount: Int?
    public var imageBase64: String?
    public var thumbnailData: Data?
    public var truncated: Bool
    public var originalCharacterCount: Int?

    public init(
        id: UUID = UUID(),
        filename: String,
        kind: AttachmentKind,
        mimeType: String,
        fileSizeBytes: Int,
        extractedText: String? = nil,
        ocrText: String? = nil,
        pageCount: Int? = nil,
        imageBase64: String? = nil,
        thumbnailData: Data? = nil,
        truncated: Bool = false,
        originalCharacterCount: Int? = nil
    ) {
        self.id = id
        self.filename = filename
        self.kind = kind
        self.mimeType = mimeType
        self.fileSizeBytes = fileSizeBytes
        self.extractedText = extractedText
        self.ocrText = ocrText
        self.pageCount = pageCount
        self.imageBase64 = imageBase64
        self.thumbnailData = thumbnailData
        self.truncated = truncated
        self.originalCharacterCount = originalCharacterCount
    }

    public var estimatedTokens: Int {
        let chars = (extractedText?.count ?? 0) + (ocrText?.count ?? 0)
        if kind == .image {
            return 850 + (chars / 4)
        }
        return max(1, chars / 4)
    }

    public var formattedSize: String {
        ByteCountFormatter.string(fromByteCount: Int64(fileSizeBytes), countStyle: .file)
    }
}

public enum ToolCallStatus: String, Codable, Sendable {
    case pendingApproval
    case running
    case completed
    case failed
    case rejected
}

public struct ToolCallRecord: Identifiable, Codable, Sendable, Equatable, Hashable {
    public var id: String
    public var toolName: String
    public var displayName: String
    public var source: String
    public var argumentsJSON: String
    public var output: String?
    public var isError: Bool
    public var status: ToolCallStatus
    public var durationMs: Int?

    public init(
        id: String,
        toolName: String,
        displayName: String,
        source: String,
        argumentsJSON: String,
        output: String? = nil,
        isError: Bool = false,
        status: ToolCallStatus = .running,
        durationMs: Int? = nil
    ) {
        self.id = id
        self.toolName = toolName
        self.displayName = displayName
        self.source = source
        self.argumentsJSON = argumentsJSON
        self.output = output
        self.isError = isError
        self.status = status
        self.durationMs = durationMs
    }
}

public struct ChatMessage: Identifiable, Codable, Sendable, Equatable {
    public var id: UUID
    public var role: MessageRole
    public var content: String
    public var reasoning: String
    public var attachments: [ChatAttachment]
    public var toolCalls: [ToolCallRecord]
    public var toolCallID: String?
    public var toolName: String?
    public var modelID: String?
    public var createdAt: Date
    public var isStreaming: Bool

    public init(
        id: UUID = UUID(),
        role: MessageRole,
        content: String,
        reasoning: String = "",
        attachments: [ChatAttachment] = [],
        toolCalls: [ToolCallRecord] = [],
        toolCallID: String? = nil,
        toolName: String? = nil,
        modelID: String? = nil,
        createdAt: Date = Date(),
        isStreaming: Bool = false
    ) {
        self.id = id
        self.role = role
        self.content = content
        self.reasoning = reasoning
        self.attachments = attachments
        self.toolCalls = toolCalls
        self.toolCallID = toolCallID
        self.toolName = toolName
        self.modelID = modelID
        self.createdAt = createdAt
        self.isStreaming = isStreaming
    }
}

public struct ConversationSummary: Identifiable, Sendable, Equatable, Hashable {
    public var id: UUID
    public var title: String
    public var isPinned: Bool
    public var providerID: UUID?
    public var modelID: String?
    public var updatedAt: Date
    public var createdAt: Date
    public var messageCount: Int

    public init(
        id: UUID,
        title: String,
        isPinned: Bool,
        providerID: UUID?,
        modelID: String?,
        updatedAt: Date,
        createdAt: Date,
        messageCount: Int
    ) {
        self.id = id
        self.title = title
        self.isPinned = isPinned
        self.providerID = providerID
        self.modelID = modelID
        self.updatedAt = updatedAt
        self.createdAt = createdAt
        self.messageCount = messageCount
    }
}

public struct Conversation: Identifiable, Codable, Sendable, Equatable {
    public var id: UUID
    public var title: String
    public var isTemporary: Bool
    public var isPinned: Bool
    public var providerID: UUID?
    public var modelID: String?
    public var messages: [ChatMessage]
    public var createdAt: Date
    public var updatedAt: Date

    public init(
        id: UUID = UUID(),
        title: String = "Temporary Chat",
        isTemporary: Bool = true,
        isPinned: Bool = false,
        providerID: UUID? = nil,
        modelID: String? = nil,
        messages: [ChatMessage] = [],
        createdAt: Date = Date(),
        updatedAt: Date = Date()
    ) {
        self.id = id
        self.title = title
        self.isTemporary = isTemporary
        self.isPinned = isPinned
        self.providerID = providerID
        self.modelID = modelID
        self.messages = messages
        self.createdAt = createdAt
        self.updatedAt = updatedAt
    }

    public var suggestedTitle: String {
        guard let firstUser = messages.first(where: { $0.role == .user }) else {
            return "New Chat"
        }
        let cleaned = firstUser.content
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "\n", with: " ")
        if cleaned.isEmpty, let firstFile = firstUser.attachments.first?.filename {
            return "Chat about \(firstFile)"
        }
        if cleaned.count <= 48 {
            return cleaned
        }
        let idx = cleaned.index(cleaned.startIndex, offsetBy: 48)
        return String(cleaned[..<idx]).trimmingCharacters(in: .whitespaces) + "..."
    }
}
