package com.novogence.novochat.services

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.novogence.novochat.data.models.SkillDefinition
import java.io.File

object SkillManager {
    fun defaultSkillsDirectory(context: Context): File {
        val dir = File(context.filesDir, "skills")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun loadSkills(
        context: Context,
        additionalTreeUris: List<String> = emptyList()
    ): List<SkillDefinition> {
        val found = mutableListOf<SkillDefinition>()
        val seenIds = mutableSetOf<String>()

        // 1. Scan managed skills directory
        val managedDir = defaultSkillsDirectory(context)
        scanLocalDirectory(managedDir, isManaged = true, seenIds = seenIds, found = found)

        // 2. Scan user-added SAF folders
        for (treeUriStr in additionalTreeUris) {
            try {
                val treeUri = Uri.parse(treeUriStr)
                val rootDoc = DocumentFile.fromTreeUri(context, treeUri) ?: continue
                if (!rootDoc.exists() || !rootDoc.isDirectory) continue
                scanDocumentTree(context, rootDoc, seenIds, found)
            } catch (_: Exception) {
                // Skip inaccessible tree URIs
            }
        }

        return found.sortedBy { it.name.lowercase() }
    }

    private fun scanLocalDirectory(
        directory: File,
        isManaged: Boolean,
        seenIds: MutableSet<String>,
        found: MutableList<SkillDefinition>
    ) {
        if (!directory.exists() || !directory.isDirectory) return
        val items = directory.listFiles() ?: return
        for (item in items) {
            if (item.name.startsWith(".")) continue
            if (item.isDirectory) {
                val skillMd = File(item, "SKILL.md").takeIf { it.exists() }
                    ?: File(item, "skill.md").takeIf { it.exists() }
                if (skillMd != null) {
                    val path = skillMd.canonicalPath
                    if (seenIds.add(path)) {
                        runCatching { loadLocalSkillFile(skillMd, isManaged) }.getOrNull()?.let(found::add)
                    }
                } else {
                    item.listFiles()?.forEach { sub ->
                        if (sub.isFile && sub.extension.equals("md", ignoreCase = true)) {
                            val path = sub.canonicalPath
                            if (seenIds.add(path)) {
                                runCatching { loadLocalSkillFile(sub, isManaged) }.getOrNull()?.let(found::add)
                            }
                        }
                    }
                }
            } else if (item.isFile && item.extension.equals("md", ignoreCase = true)) {
                val path = item.canonicalPath
                if (seenIds.add(path)) {
                    runCatching { loadLocalSkillFile(item, isManaged) }.getOrNull()?.let(found::add)
                }
            }
        }
    }

    private fun scanDocumentTree(
        context: Context,
        rootDir: DocumentFile,
        seenIds: MutableSet<String>,
        found: MutableList<SkillDefinition>
    ) {
        for (item in rootDir.listFiles()) {
            val name = item.name ?: continue
            if (name.startsWith(".")) continue
            if (item.isDirectory) {
                val skillDoc = item.findFile("SKILL.md") ?: item.findFile("skill.md")
                if (skillDoc != null && skillDoc.isFile) {
                    val uriStr = skillDoc.uri.toString()
                    if (seenIds.add(uriStr)) {
                        readDocumentSkill(context, skillDoc, fallbackName = name)?.let(found::add)
                    }
                } else {
                    for (sub in item.listFiles()) {
                        val subName = sub.name ?: continue
                        if (sub.isFile && subName.endsWith(".md", ignoreCase = true)) {
                            val uriStr = sub.uri.toString()
                            if (seenIds.add(uriStr)) {
                                readDocumentSkill(context, sub, fallbackName = subName.removeSuffix(".md"))?.let(found::add)
                            }
                        }
                    }
                }
            } else if (item.isFile && name.endsWith(".md", ignoreCase = true)) {
                val uriStr = item.uri.toString()
                if (seenIds.add(uriStr)) {
                    readDocumentSkill(context, item, fallbackName = name.removeSuffix(".md"))?.let(found::add)
                }
            }
        }
    }

    private fun readDocumentSkill(
        context: Context,
        doc: DocumentFile,
        fallbackName: String
    ): SkillDefinition? {
        return runCatching {
            val content = context.contentResolver.openInputStream(doc.uri)?.use {
                it.bufferedReader(Charsets.UTF_8).readText()
            } ?: return null
            parseSkillMarkdown(
                rawContent = content,
                fileIdentifier = doc.uri.toString(),
                fallbackName = fallbackName,
                isManaged = false
            )
        }.getOrNull()
    }

    fun loadLocalSkillFile(file: File, isManaged: Boolean): SkillDefinition {
        val content = file.readText(Charsets.UTF_8)
        val stem = file.nameWithoutExtension
        val fallbackName = if (stem.equals("skill", ignoreCase = true)) {
            file.parentFile?.name ?: stem
        } else {
            stem
        }
        return parseSkillMarkdown(
            rawContent = content,
            fileIdentifier = file.canonicalPath,
            fallbackName = fallbackName,
            isManaged = isManaged
        )
    }

    fun parseSkillMarkdown(
        rawContent: String,
        fileIdentifier: String,
        fallbackName: String,
        isManaged: Boolean
    ): SkillDefinition {
        val normalized = rawContent.replace("\r\n", "\n")
        val frontmatter = mutableMapOf<String, String>()
        var body = normalized

        if (normalized.startsWith("---\n") || normalized == "---") {
            val lines = normalized.split("\n")
            var endIdx: Int? = null
            for (idx in 1 until lines.size) {
                val t = lines[idx].trim()
                if (t == "---" || t == "...") {
                    endIdx = idx
                    break
                }
            }
            if (endIdx != null) {
                for (line in lines.subList(1, endIdx)) {
                    val colon = line.indexOf(':')
                    if (colon <= 0) continue
                    val key = line.substring(0, colon).trim().lowercase()
                    var value = line.substring(colon + 1).trim()
                    if (value.length >= 2 &&
                        ((value.startsWith("\"") && value.endsWith("\"")) ||
                            (value.startsWith("'") && value.endsWith("'")))
                    ) {
                        value = value.substring(1, value.length - 1)
                    }
                    if (key.isNotEmpty() && value.isNotEmpty()) {
                        frontmatter[key] = value
                    }
                }
                body = lines.drop(endIdx + 1).joinToString("\n")
            }
        }

        val trimmedBody = body.trim()
        var name = frontmatter["name"].orEmpty()
        if (name.isEmpty()) {
            for (line in trimmedBody.split("\n")) {
                val t = line.trim()
                if (t.startsWith("# ")) {
                    name = t.removePrefix("# ").trim()
                    break
                }
            }
        }
        if (name.isEmpty()) name = fallbackName

        var description = frontmatter["description"].orEmpty()
        if (description.isEmpty()) {
            for (line in trimmedBody.split("\n")) {
                val t = line.trim()
                if (t.isNotEmpty() && !t.startsWith("#") && !t.startsWith("```")) {
                    description = t.take(140)
                    break
                }
            }
        }

        val slug = SkillDefinition.makeSlug(frontmatter["slug"] ?: frontmatter["name"] ?: fallbackName)
        return SkillDefinition(
            id = fileIdentifier,
            slug = slug,
            name = name,
            description = description,
            instructions = trimmedBody,
            filePath = fileIdentifier,
            isManaged = isManaged
        )
    }

    fun renderSkillMarkdown(name: String, description: String, instructions: String): String {
        val escapedName = name.replace("\"", "\\\"")
        val escapedDesc = description.replace("\"", "\\\"")
        val lines = mutableListOf("---", "name: \"$escapedName\"")
        if (escapedDesc.trim().isNotEmpty()) {
            lines.add("description: \"$escapedDesc\"")
        }
        lines.add("---")
        lines.add("")
        lines.add(instructions.trim())
        lines.add("")
        return lines.joinToString("\n")
    }

    fun saveManagedSkill(
        context: Context,
        existingFilePath: String? = null,
        name: String,
        description: String,
        instructions: String
    ): SkillDefinition {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Skill name cannot be empty." }
        val managedDir = defaultSkillsDirectory(context)
        managedDir.mkdirs()

        val targetFile = if (!existingFilePath.isNullOrBlank()) {
            File(existingFilePath)
        } else {
            val slug = SkillDefinition.makeSlug(cleanName)
            var candidate = File(managedDir, "$slug.md")
            var suffix = 2
            while (candidate.exists()) {
                candidate = File(managedDir, "$slug-$suffix.md")
                suffix += 1
            }
            candidate
        }

        val md = renderSkillMarkdown(cleanName, description, instructions)
        targetFile.writeText(md, Charsets.UTF_8)
        return loadLocalSkillFile(targetFile, isManaged = true)
    }

    fun importSkillUris(context: Context, uris: List<Uri>): List<SkillDefinition> {
        val managedDir = defaultSkillsDirectory(context)
        managedDir.mkdirs()
        val imported = mutableListOf<SkillDefinition>()

        for (uri in uris) {
            val filename = resolveDisplayName(context, uri) ?: "imported-skill.md"
            val content = context.contentResolver.openInputStream(uri)?.use {
                it.bufferedReader(Charsets.UTF_8).readText()
            } ?: continue

            val stem = filename.substringBeforeLast('.', filename)
            val parsed = parseSkillMarkdown(content, filename, stem, isManaged = true)
            val baseFilename = if (filename.equals("skill.md", ignoreCase = true)) {
                "${parsed.slug}.md"
            } else if (filename.endsWith(".md", ignoreCase = true)) {
                filename
            } else {
                "${parsed.slug}.md"
            }

            val destStem = baseFilename.substringBeforeLast('.')
            var dest = File(managedDir, baseFilename)
            var counter = 2
            while (dest.exists()) {
                dest = File(managedDir, "$destStem-$counter.md")
                counter += 1
            }
            dest.writeText(content, Charsets.UTF_8)
            imported.add(loadLocalSkillFile(dest, isManaged = true))
        }
        return imported
    }

    fun deleteManagedSkill(skill: SkillDefinition) {
        require(skill.isManaged) {
            "Only skills inside NovoChat's managed skills folder can be edited or deleted directly."
        }
        File(skill.filePath).delete()
    }

    fun formatSkillsForSystemPrompt(skills: List<SkillDefinition>): String? {
        if (skills.isEmpty()) return null
        val blocks = skills.map { skill ->
            val descAttr = if (skill.description.isEmpty()) "" else " description=\"${skill.description}\""
            "<skill name=\"${skill.name}\"$descAttr>\n${skill.instructions}\n</skill>"
        }
        return "Follow the instructions in the active skill(s) below when responding to the user:\n\n" +
            blocks.joinToString("\n\n")
    }

    fun extractSlashInvokedSkill(
        prompt: String,
        availableSkills: List<SkillDefinition>
    ): Pair<SkillDefinition, String>? {
        val trimmed = prompt.trim()
        if (!trimmed.startsWith("/")) return null
        val afterSlash = trimmed.drop(1)
        val spaceIdx = afterSlash.indexOfFirst { it.isWhitespace() }
        val token = (if (spaceIdx >= 0) afterSlash.substring(0, spaceIdx) else afterSlash).lowercase()
        if (token.isEmpty()) return null

        val matched = availableSkills.firstOrNull {
            it.slug.equals(token, ignoreCase = true) || it.name.equals(token, ignoreCase = true)
        } ?: return null

        val remainder = if (spaceIdx >= 0) afterSlash.substring(spaceIdx).trim() else ""
        return matched to remainder
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) return c.getString(idx)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }
}
