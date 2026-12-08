import Foundation

public struct SkillDefinition: Identifiable, Codable, Sendable, Equatable, Hashable {
    public var id: String
    public var slug: String
    public var name: String
    public var description: String
    public var instructions: String
    public var filePath: String
    public var isManaged: Bool

    public init(
        id: String? = nil,
        slug: String,
        name: String,
        description: String,
        instructions: String,
        filePath: String,
        isManaged: Bool
    ) {
        self.id = id ?? filePath
        self.slug = slug
        self.name = name
        self.description = description
        self.instructions = instructions
        self.filePath = filePath
        self.isManaged = isManaged
    }

    public var estimatedTokens: Int {
        max(1, instructions.count / 4)
    }

    public static func makeSlug(from raw: String) -> String {
        let lower = raw.lowercased()
        let mapped = lower.map { ch -> Character in
            (ch.isLetter || ch.isNumber) ? ch : "-"
        }
        let collapsed = String(mapped)
            .split(separator: "-")
            .joined(separator: "-")
        return collapsed.isEmpty ? "skill" : collapsed
    }
}
