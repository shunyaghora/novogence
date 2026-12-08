import Foundation

public enum SkillManagerError: Error, LocalizedError {
    case invalidSkillName
    case invalidFile(String)
    case notManagedSkill

    public var errorDescription: String? {
        switch self {
        case .invalidSkillName:
            return "Skill name cannot be empty."
        case .invalidFile(let name):
            return "Could not read Markdown skill file '\(name)'."
        case .notManagedSkill:
            return "Only skills inside NovoChat's managed skills folder can be edited or deleted directly."
        }
    }
}

public enum SkillManager {
    public static func defaultSkillsDirectory(
        baseDirectory: URL = AppPaths.applicationSupportDirectory
    ) -> URL {
        let dir = baseDirectory.appendingPathComponent("skills", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    /// Discovers `.md` skills in NovoChat's managed skills directory plus any user-configured directories.
    /// Supports both `<dir>/<name>.md` and `<dir>/<name>/SKILL.md` conventions.
    public static func loadSkills(
        managedDirectory: URL = defaultSkillsDirectory(),
        additionalDirectories: [String] = []
    ) -> [SkillDefinition] {
        var found: [SkillDefinition] = []
        var seenPaths = Set<String>()

        func scan(directory: URL, isManaged: Bool) {
            let fm = FileManager.default
            guard fm.fileExists(atPath: directory.path) else { return }
            guard let items = try? fm.contentsOfDirectory(
                at: directory,
                includingPropertiesForKeys: [.isDirectoryKey],
                options: [.skipsHiddenFiles]
            ) else {
                return
            }

            for item in items {
                let values = try? item.resourceValues(forKeys: [.isDirectoryKey])
                if values?.isDirectory == true {
                    // Check for <subdir>/SKILL.md (standard Agent Skills layout)
                    let skillMD = item.appendingPathComponent("SKILL.md")
                    let lowerSkillMD = item.appendingPathComponent("skill.md")
                    let candidate = fm.fileExists(atPath: skillMD.path) ? skillMD : (fm.fileExists(atPath: lowerSkillMD.path) ? lowerSkillMD : nil)
                    if let candidate {
                        let stdPath = candidate.standardizedFileURL.path
                        if !seenPaths.contains(stdPath),
                           let skill = try? loadSkillFile(at: candidate, isManaged: isManaged) {
                            seenPaths.insert(stdPath)
                            found.append(skill)
                        }
                    } else {
                        // Also inspect direct .md files one level deep
                        if let subItems = try? fm.contentsOfDirectory(
                            at: item,
                            includingPropertiesForKeys: nil,
                            options: [.skipsHiddenFiles]
                        ) {
                            for sub in subItems where sub.pathExtension.lowercased() == "md" {
                                let stdPath = sub.standardizedFileURL.path
                                if !seenPaths.contains(stdPath),
                                   let skill = try? loadSkillFile(at: sub, isManaged: isManaged) {
                                    seenPaths.insert(stdPath)
                                    found.append(skill)
                                }
                            }
                        }
                    }
                } else if item.pathExtension.lowercased() == "md" {
                    let stdPath = item.standardizedFileURL.path
                    if !seenPaths.contains(stdPath),
                       let skill = try? loadSkillFile(at: item, isManaged: isManaged) {
                        seenPaths.insert(stdPath)
                        found.append(skill)
                    }
                }
            }
        }

        scan(directory: managedDirectory, isManaged: true)
        for rawPath in additionalDirectories {
            let expanded = (rawPath as NSString).expandingTildeInPath.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !expanded.isEmpty else { continue }
            scan(directory: URL(fileURLWithPath: expanded, isDirectory: true), isManaged: false)
        }

        return found.sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    public static func loadSkillFile(at url: URL, isManaged: Bool) throws -> SkillDefinition {
        let data = try Data(contentsOf: url)
        guard let content = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) else {
            throw SkillManagerError.invalidFile(url.lastPathComponent)
        }
        return parseSkillMarkdown(content, fileURL: url, isManaged: isManaged)
    }

    /// Parses a Markdown skill file with optional YAML frontmatter (`--- ... ---`).
    public static func parseSkillMarkdown(
        _ rawContent: String,
        fileURL: URL,
        isManaged: Bool
    ) -> SkillDefinition {
        let normalized = rawContent.replacingOccurrences(of: "\r\n", with: "\n")
        var frontmatter: [String: String] = [:]
        var body = normalized

        if normalized.hasPrefix("---\n") || normalized == "---" {
            let lines = normalized.components(separatedBy: "\n")
            var endIdx: Int?
            for idx in 1..<lines.count {
                let trimmed = lines[idx].trimmingCharacters(in: .whitespaces)
                if trimmed == "---" || trimmed == "..." {
                    endIdx = idx
                    break
                }
            }
            if let endIdx {
                let yamlLines = lines[1..<endIdx]
                for line in yamlLines {
                    guard let colon = line.firstIndex(of: ":") else { continue }
                    let key = String(line[..<colon]).trimmingCharacters(in: .whitespaces).lowercased()
                    var val = String(line[line.index(after: colon)...]).trimmingCharacters(in: .whitespaces)
                    if (val.hasPrefix("\"") && val.hasSuffix("\"")) || (val.hasPrefix("'") && val.hasSuffix("'")), val.count >= 2 {
                        val = String(val.dropFirst().dropLast())
                    }
                    if !key.isEmpty && !val.isEmpty {
                        frontmatter[key] = val
                    }
                }
                body = lines[(endIdx + 1)...].joined(separator: "\n")
            }
        }

        let trimmedBody = body.trimmingCharacters(in: .whitespacesAndNewlines)

        // Determine display name
        let filenameStem = fileURL.deletingPathExtension().lastPathComponent
        let fallbackName: String
        if filenameStem.lowercased() == "skill" {
            fallbackName = fileURL.deletingLastPathComponent().lastPathComponent
        } else {
            fallbackName = filenameStem
        }

        var name = frontmatter["name"] ?? ""
        if name.isEmpty {
            // Look for a leading Markdown H1 heading
            for line in trimmedBody.components(separatedBy: "\n") {
                let t = line.trimmingCharacters(in: .whitespaces)
                if t.hasPrefix("# ") {
                    name = String(t.dropFirst(2)).trimmingCharacters(in: .whitespaces)
                    break
                }
            }
        }
        if name.isEmpty {
            name = fallbackName
        }

        // Determine description
        var description = frontmatter["description"] ?? ""
        if description.isEmpty {
            for line in trimmedBody.components(separatedBy: "\n") {
                let t = line.trimmingCharacters(in: .whitespaces)
                if !t.isEmpty && !t.hasPrefix("#") && !t.hasPrefix("```") {
                    description = String(t.prefix(140))
                    break
                }
            }
        }

        let slug = SkillDefinition.makeSlug(from: frontmatter["slug"] ?? frontmatter["name"] ?? fallbackName)
        return SkillDefinition(
            id: fileURL.standardizedFileURL.path,
            slug: slug,
            name: name,
            description: description,
            instructions: trimmedBody,
            filePath: fileURL.standardizedFileURL.path,
            isManaged: isManaged
        )
    }

    public static func renderSkillMarkdown(
        name: String,
        description: String,
        instructions: String
    ) -> String {
        let escapedName = name.replacingOccurrences(of: "\"", with: "\\\"")
        let escapedDesc = description.replacingOccurrences(of: "\"", with: "\\\"")
        var lines: [String] = ["---", "name: \"\(escapedName)\""]
        if !escapedDesc.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            lines.append("description: \"\(escapedDesc)\"")
        }
        lines.append("---")
        lines.append("")
        lines.append(instructions.trimmingCharacters(in: .whitespacesAndNewlines))
        lines.append("")
        return lines.joined(separator: "\n")
    }

    @discardableResult
    public static func saveManagedSkill(
        existingFilePath: String? = nil,
        name: String,
        description: String,
        instructions: String,
        managedDirectory: URL = defaultSkillsDirectory()
    ) throws -> SkillDefinition {
        let cleanName = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanName.isEmpty else { throw SkillManagerError.invalidSkillName }
        try FileManager.default.createDirectory(at: managedDirectory, withIntermediateDirectories: true)

        let targetURL: URL
        if let existingFilePath, !existingFilePath.isEmpty {
            targetURL = URL(fileURLWithPath: existingFilePath)
        } else {
            let slug = SkillDefinition.makeSlug(from: cleanName)
            var candidate = managedDirectory.appendingPathComponent("\(slug).md")
            var suffix = 2
            while FileManager.default.fileExists(atPath: candidate.path) {
                candidate = managedDirectory.appendingPathComponent("\(slug)-\(suffix).md")
                suffix += 1
            }
            targetURL = candidate
        }

        let markdown = renderSkillMarkdown(name: cleanName, description: description, instructions: instructions)
        try markdown.write(to: targetURL, atomically: true, encoding: .utf8)
        return try loadSkillFile(at: targetURL, isManaged: true)
    }

    @discardableResult
    public static func importSkillFiles(
        urls: [URL],
        managedDirectory: URL = defaultSkillsDirectory()
    ) throws -> [SkillDefinition] {
        try FileManager.default.createDirectory(at: managedDirectory, withIntermediateDirectories: true)
        var imported: [SkillDefinition] = []
        let fm = FileManager.default

        for url in urls {
            let accessed = url.startAccessingSecurityScopedResource()
            defer { if accessed { url.stopAccessingSecurityScopedResource() } }

            guard url.pathExtension.lowercased() == "md" else { continue }
            let parsed = try loadSkillFile(at: url, isManaged: true)
            let baseFilename: String
            if url.lastPathComponent.lowercased() == "skill.md" {
                baseFilename = "\(parsed.slug).md"
            } else {
                baseFilename = url.lastPathComponent
            }

            var destination = managedDirectory.appendingPathComponent(baseFilename)
            if destination.standardizedFileURL != url.standardizedFileURL {
                var counter = 2
                let stem = destination.deletingPathExtension().lastPathComponent
                while fm.fileExists(atPath: destination.path) {
                    destination = managedDirectory.appendingPathComponent("\(stem)-\(counter).md")
                    counter += 1
                }
                let data = try Data(contentsOf: url)
                try data.write(to: destination, options: .atomic)
            }
            imported.append(try loadSkillFile(at: destination, isManaged: true))
        }
        return imported
    }

    public static func deleteManagedSkill(_ skill: SkillDefinition) throws {
        guard skill.isManaged else { throw SkillManagerError.notManagedSkill }
        try FileManager.default.removeItem(atPath: skill.filePath)
    }

    /// Formats active skills into a clean system-prompt block for the LLM.
    public static func formatSkillsForSystemPrompt(_ skills: [SkillDefinition]) -> String? {
        guard !skills.isEmpty else { return nil }
        let blocks = skills.map { skill -> String in
            let descAttr = skill.description.isEmpty ? "" : " description=\"\(skill.description)\""
            return "<skill name=\"\(skill.name)\"\(descAttr)>\n\(skill.instructions)\n</skill>"
        }
        return "Follow the instructions in the active skill(s) below when responding to the user:\n\n" + blocks.joined(separator: "\n\n")
    }

    /// Detects if a user prompt begins with `/<skill-slug>` and returns the matched skill + remaining prompt.
    public static func extractSlashInvokedSkill(
        from prompt: String,
        availableSkills: [SkillDefinition]
    ) -> (skill: SkillDefinition, remainder: String)? {
        let trimmed = prompt.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.hasPrefix("/") else { return nil }
        let afterSlash = trimmed.dropFirst()
        let tokenEnd = afterSlash.firstIndex(where: { $0.isWhitespace }) ?? afterSlash.endIndex
        let token = String(afterSlash[..<tokenEnd]).lowercased()
        guard !token.isEmpty else { return nil }

        guard let matched = availableSkills.first(where: {
            $0.slug.lowercased() == token || $0.name.lowercased() == token
        }) else {
            return nil
        }

        let remainder = String(afterSlash[tokenEnd...]).trimmingCharacters(in: .whitespacesAndNewlines)
        return (matched, remainder)
    }
}
