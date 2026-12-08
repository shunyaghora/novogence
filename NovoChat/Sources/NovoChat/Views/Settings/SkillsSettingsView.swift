import AppKit
import NovoChatCore
import SwiftUI
import UniformTypeIdentifiers

struct SkillsSettingsView: View {
    @Bindable var appState: AppState
    @State private var selectedSkillID: String?
    @State private var draftName = ""
    @State private var draftDescription = ""
    @State private var draftInstructions = ""
    @State private var isCreatingNew = false

    private var selectedSkill: SkillDefinition? {
        guard !isCreatingNew, let id = selectedSkillID else { return nil }
        return appState.availableSkills.first(where: { $0.id == id })
    }

    var body: some View {
        HSplitView {
            // Left: Skills List + Import / New / Folders
            VStack(spacing: 0) {
                HStack(spacing: 6) {
                    Text("Skills (.md)")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    Spacer()
                    Button {
                        appState.reloadSkills()
                    } label: {
                        Image(systemName: "arrow.clockwise")
                    }
                    .buttonStyle(.borderless)
                    .help("Rescan skills folders")

                    Button {
                        importMarkdownSkills()
                    } label: {
                        Image(systemName: "square.and.arrow.down")
                    }
                    .buttonStyle(.borderless)
                    .help("Import .md skill file(s)")

                    Button {
                        startCreatingNewSkill()
                    } label: {
                        Image(systemName: "plus")
                    }
                    .buttonStyle(.borderless)
                    .help("Create new .md skill")
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 10)

                Divider()

                if appState.availableSkills.isEmpty {
                    VStack(spacing: 8) {
                        Spacer()
                        Image(systemName: "doc.text.magnifyingglass")
                            .font(.title2)
                            .foregroundStyle(.tertiary)
                        Text("No Skills Found")
                            .font(.callout.weight(.medium))
                            .foregroundStyle(.secondary)
                        Text("Create a skill, import .md files, or add a local skills folder.")
                            .font(.caption)
                            .foregroundStyle(.tertiary)
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, 14)
                        Spacer()
                    }
                } else {
                    List(selection: $selectedSkillID) {
                        ForEach(appState.availableSkills) { skill in
                            let isDefault = appState.config.defaultEnabledSkillIDs.contains(skill.id)
                            let isActive = appState.activeSkillIDs.contains(skill.id)
                            HStack(spacing: 8) {
                                Circle()
                                    .fill(isActive ? Color.green : (isDefault ? Color.accentColor : Color.secondary.opacity(0.3)))
                                    .frame(width: 7, height: 7)
                                VStack(alignment: .leading, spacing: 2) {
                                    HStack(spacing: 4) {
                                        Text(skill.name)
                                            .font(.callout.weight(.medium))
                                            .lineLimit(1)
                                        if isDefault {
                                            Image(systemName: "star.fill")
                                                .font(.system(size: 9))
                                                .foregroundStyle(.yellow)
                                        }
                                    }
                                    Text("/\(skill.slug) · ~\(skill.estimatedTokens) tok")
                                        .font(.caption2.monospaced())
                                        .foregroundStyle(.secondary)
                                        .lineLimit(1)
                                }
                                Spacer()
                            }
                            .tag(skill.id)
                        }
                    }
                    .listStyle(.sidebar)
                    .onChange(of: selectedSkillID) { _, newValue in
                        if newValue != nil {
                            isCreatingNew = false
                            loadDraftFromSelection()
                        }
                    }
                }

                Divider()

                HStack {
                    Button {
                        NSWorkspace.shared.open(SkillManager.defaultSkillsDirectory())
                    } label: {
                        Label("Open Skills Folder", systemImage: "folder")
                            .font(.caption)
                    }
                    .buttonStyle(.borderless)
                    Spacer()
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 8)
            }
            .frame(minWidth: 220, maxWidth: 255)

            // Right: Editor / Viewer + Additional Skill Folders
            ScrollView {
                VStack(alignment: .leading, spacing: 18) {
                    if isCreatingNew {
                        skillEditorView(existing: nil)
                    } else if let skill = selectedSkill {
                        skillEditorView(existing: skill)
                    } else {
                        emptySelectionView
                    }

                    Divider()

                    additionalFoldersSection
                }
                .padding(20)
            }
        }
        .onAppear {
            appState.reloadSkills()
            if selectedSkillID == nil && !isCreatingNew {
                selectedSkillID = appState.availableSkills.first?.id
                loadDraftFromSelection()
            }
        }
    }

    @ViewBuilder
    private func skillEditorView(existing: SkillDefinition?) -> some View {
        let isEditable = existing == nil || existing?.isManaged == true

        VStack(alignment: .leading, spacing: 12) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(existing == nil ? "New Markdown Skill" : existing!.name)
                        .font(.headline)
                    if let existing {
                        HStack(spacing: 8) {
                            Text("Invoke via /\(existing.slug) or toggle in chat")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            if !existing.isManaged {
                                Text("External Folder")
                                    .font(.caption2.weight(.medium))
                                    .padding(.horizontal, 6)
                                    .padding(.vertical, 2)
                                    .background(Color.secondary.opacity(0.15), in: Capsule())
                            }
                        }
                    }
                }
                Spacer()

                if let existing {
                    Button {
                        NSWorkspace.shared.activateFileViewerSelecting([URL(fileURLWithPath: existing.filePath)])
                    } label: {
                        Label("Reveal .md", systemImage: "doc.text")
                            .font(.caption)
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)

                    if existing.isManaged {
                        Button(role: .destructive) {
                            appState.deleteSkill(existing)
                            selectedSkillID = appState.availableSkills.first?.id
                            loadDraftFromSelection()
                        } label: {
                            Image(systemName: "trash")
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                    }
                }
            }

            if let existing {
                HStack(spacing: 16) {
                    Toggle("Active in current chat", isOn: Binding(
                        get: { appState.activeSkillIDs.contains(existing.id) },
                        set: { _ in appState.toggleSkillForCurrentChat(id: existing.id) }
                    ))
                    .toggleStyle(.switch)

                    Toggle("Always on by default", isOn: Binding(
                        get: { appState.config.defaultEnabledSkillIDs.contains(existing.id) },
                        set: { _ in appState.toggleDefaultSkill(id: existing.id) }
                    ))
                    .toggleStyle(.switch)
                }
                .padding(10)
                .background(Color.primary.opacity(0.04), in: RoundedRectangle(cornerRadius: 8))
            }

            Grid(alignment: .leading, horizontalSpacing: 12, verticalSpacing: 10) {
                GridRow {
                    Text("Name")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                        .frame(width: 90, alignment: .trailing)
                    TextField("e.g. Code Reviewer", text: $draftName)
                        .textFieldStyle(.roundedBorder)
                        .disabled(!isEditable)
                }

                GridRow {
                    Text("Description")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                        .frame(width: 90, alignment: .trailing)
                    TextField("Short summary of when/how to use this skill", text: $draftDescription)
                        .textFieldStyle(.roundedBorder)
                        .disabled(!isEditable)
                }
            }

            VStack(alignment: .leading, spacing: 5) {
                HStack {
                    Text("Instructions (Markdown)")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    Spacer()
                    Text("~\(max(1, draftInstructions.count / 4)) tokens")
                        .font(.caption2.monospacedDigit())
                        .foregroundStyle(.secondary)
                }
                TextEditor(text: $draftInstructions)
                    .font(.system(.callout, design: .monospaced))
                    .frame(minHeight: 170)
                    .padding(6)
                    .background(Color(nsColor: .textBackgroundColor), in: RoundedRectangle(cornerRadius: 8))
                    .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(Color.primary.opacity(0.15)))
                    .disabled(!isEditable)
            }

            if isEditable {
                HStack {
                    if let existing {
                        Text(existing.filePath)
                            .font(.caption2.monospaced())
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                            .truncationMode(.middle)
                    }
                    Spacer()
                    if isCreatingNew {
                        Button("Cancel") {
                            isCreatingNew = false
                            loadDraftFromSelection()
                        }
                        .buttonStyle(.bordered)
                    }
                    Button(existing == nil ? "Create Skill (.md)" : "Save Changes") {
                        if let saved = appState.saveManagedSkill(
                            existingFilePath: existing?.filePath,
                            name: draftName,
                            description: draftDescription,
                            instructions: draftInstructions
                        ) {
                            isCreatingNew = false
                            selectedSkillID = saved.id
                            loadDraftFromSelection()
                        }
                    }
                    .buttonStyle(.borderedProminent)
                    .disabled(draftName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            } else if let existing {
                Text("External file: \(existing.filePath) (edit in your editor and click Refresh).")
                    .font(.caption2.monospaced())
                    .foregroundStyle(.secondary)
                    .textSelection(.enabled)
            }
        }
    }

    private var emptySelectionView: some View {
        VStack(spacing: 12) {
            Text("Markdown Skills (.md)")
                .font(.headline)
            Text("Skills are reusable Markdown instruction files (with optional YAML frontmatter like SKILL.md). Enable them per chat, set them as defaults, or invoke them directly by typing /skill-name.")
                .font(.callout)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .frame(maxWidth: 440)
            HStack(spacing: 10) {
                Button("Create New Skill") {
                    startCreatingNewSkill()
                }
                .buttonStyle(.borderedProminent)

                Button("Import .md Files...") {
                    importMarkdownSkills()
                }
                .buttonStyle(.bordered)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 24)
    }

    private var additionalFoldersSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Additional Local Skill Folders")
                        .font(.subheadline.weight(.semibold))
                    Text("NovoChat scans both <folder>/*.md and <folder>/<name>/SKILL.md.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
                Spacer()
                Button {
                    pickSkillFolder()
                } label: {
                    Label("Add Folder...", systemImage: "folder.badge.plus")
                        .font(.caption)
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
            }

            if appState.config.additionalSkillDirectories.isEmpty {
                Text("Only scanning default folder: \(SkillManager.defaultSkillsDirectory().path)")
                    .font(.caption.monospaced())
                    .foregroundStyle(.secondary)
            } else {
                ForEach(appState.config.additionalSkillDirectories, id: \.self) { dir in
                    HStack {
                        Image(systemName: "folder")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        Text(dir)
                            .font(.caption.monospaced())
                            .lineLimit(1)
                            .truncationMode(.middle)
                        Spacer()
                        Button {
                            appState.removeSkillDirectory(path: dir)
                        } label: {
                            Image(systemName: "minus.circle")
                                .foregroundStyle(.red)
                        }
                        .buttonStyle(.borderless)
                    }
                    .padding(.horizontal, 8)
                    .padding(.vertical, 5)
                    .background(Color.primary.opacity(0.03), in: RoundedRectangle(cornerRadius: 6))
                }
            }
        }
    }

    private func startCreatingNewSkill() {
        isCreatingNew = true
        draftName = ""
        draftDescription = ""
        draftInstructions = """
        # Instructions

        Describe the role, constraints, formatting rules, or workflow the model should follow when this skill is active.
        """
    }

    private func loadDraftFromSelection() {
        guard let skill = selectedSkill else { return }
        draftName = skill.name
        draftDescription = skill.description
        draftInstructions = skill.instructions
    }

    private func importMarkdownSkills() {
        let panel = NSOpenPanel()
        panel.allowsMultipleSelection = true
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        panel.title = "Import Markdown Skill Files (.md)"
        panel.allowedContentTypes = [
            UTType(filenameExtension: "md") ?? .plainText,
            .plainText
        ]
        if panel.runModal() == .OK {
            appState.importSkillFiles(urls: panel.urls)
            if selectedSkillID == nil {
                selectedSkillID = appState.availableSkills.first?.id
                loadDraftFromSelection()
            }
        }
    }

    private func pickSkillFolder() {
        let panel = NSOpenPanel()
        panel.allowsMultipleSelection = false
        panel.canChooseFiles = false
        panel.canChooseDirectories = true
        panel.title = "Select Folder Containing .md Skills"
        if panel.runModal() == .OK, let url = panel.url {
            appState.addSkillDirectory(path: url.path)
        }
    }
}
