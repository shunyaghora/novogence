import AppKit
import NovoChatCore
import SwiftUI
import UniformTypeIdentifiers

struct ComposerView: View {
    @Bindable var appState: AppState
    @State private var previewAttachment: ChatAttachment?
    @State private var editorHeight: CGFloat = 36
    @State private var showingSkillsPopover = false

    private var slashMatchingSkills: [SkillDefinition] {
        let trimmed = appState.composerText.trimmingCharacters(in: .whitespaces)
        guard trimmed.hasPrefix("/"), !trimmed.contains(" "), !trimmed.contains("\n") else {
            return []
        }
        let query = String(trimmed.dropFirst()).lowercased()
        if query.isEmpty {
            return Array(appState.availableSkills.prefix(6))
        }
        return appState.availableSkills.filter {
            $0.slug.lowercased().contains(query) || $0.name.localizedCaseInsensitiveContains(query)
        }.prefix(6).map { $0 }
    }

    var body: some View {
        VStack(spacing: 8) {
            // Slash-command `/skill` inline autocomplete strip
            if !slashMatchingSkills.isEmpty {
                VStack(alignment: .leading, spacing: 2) {
                    ForEach(slashMatchingSkills) { skill in
                        Button {
                            appState.activeSkillIDs.insert(skill.id)
                            appState.composerText = ""
                            appState.showToast("Activated skill: \(skill.name)")
                        } label: {
                            HStack(spacing: 8) {
                                Image(systemName: "doc.text.magnifyingglass")
                                    .font(.caption)
                                    .foregroundStyle(.teal)
                                Text("/\(skill.slug)")
                                    .font(.callout.monospaced().weight(.semibold))
                                Text(skill.description.isEmpty ? skill.name : skill.description)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                                Spacer()
                                if appState.activeSkillIDs.contains(skill.id) {
                                    Text("Active")
                                        .font(.caption2.weight(.semibold))
                                        .foregroundStyle(.green)
                                }
                            }
                            .padding(.horizontal, 10)
                            .padding(.vertical, 6)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(6)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: 12, style: .continuous).strokeBorder(Color.primary.opacity(0.12), lineWidth: 1))
            }

            // Active Skills chips bar (quick visibility + one-click dismiss)
            if !appState.activeSkills.isEmpty {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(appState.activeSkills) { skill in
                            HStack(spacing: 5) {
                                Image(systemName: "doc.text.magnifyingglass")
                                    .font(.caption2)
                                    .foregroundStyle(.teal)
                                Text(skill.name)
                                    .font(.caption.weight(.medium))
                                Button {
                                    appState.toggleSkillForCurrentChat(id: skill.id)
                                } label: {
                                    Image(systemName: "xmark")
                                        .font(.system(size: 9, weight: .bold))
                                        .foregroundStyle(.secondary)
                                }
                                .buttonStyle(.plain)
                            }
                            .padding(.horizontal, 8)
                            .padding(.vertical, 4)
                            .background(Color.teal.opacity(0.12), in: Capsule())
                            .overlay(Capsule().strokeBorder(Color.teal.opacity(0.3), lineWidth: 1))
                        }
                    }
                    .padding(.horizontal, 4)
                }
            }

            // Pending Attachments Strip
            if !appState.pendingAttachments.isEmpty || appState.isProcessingAttachment {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 8) {
                        if appState.isProcessingAttachment {
                            HStack(spacing: 6) {
                                ProgressView().controlSize(.small)
                                Text("Parsing locally...")
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            .padding(.horizontal, 10)
                            .padding(.vertical, 6)
                            .background(Color.primary.opacity(0.05), in: RoundedRectangle(cornerRadius: 8))
                        }

                        ForEach(appState.pendingAttachments) { att in
                            HStack(spacing: 6) {
                                Button {
                                    previewAttachment = att
                                } label: {
                                    HStack(spacing: 6) {
                                        if att.kind == .image, let data = att.thumbnailData, let img = NSImage(data: data) {
                                            Image(nsImage: img)
                                                .resizable()
                                                .scaledToFill()
                                                .frame(width: 28, height: 28)
                                                .clipShape(RoundedRectangle(cornerRadius: 5))
                                        } else {
                                            Image(systemName: att.kind == .image ? "photo" : "doc.text.fill")
                                                .foregroundStyle(Color.accentColor)
                                        }
                                        VStack(alignment: .leading, spacing: 0) {
                                            Text(att.filename)
                                                .font(.caption.weight(.medium))
                                                .lineLimit(1)
                                                .frame(maxWidth: 140, alignment: .leading)
                                            Text("~\(att.estimatedTokens) tok\(att.truncated ? " · truncated" : "")")
                                                .font(.caption2)
                                                .foregroundStyle(att.truncated ? .orange : .secondary)
                                        }
                                    }
                                }
                                .buttonStyle(.plain)

                                Button {
                                    appState.removePendingAttachment(id: att.id)
                                } label: {
                                    Image(systemName: "xmark.circle.fill")
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                                .buttonStyle(.plain)
                            }
                            .padding(.horizontal, 8)
                            .padding(.vertical, 5)
                            .background(Color.primary.opacity(0.06), in: RoundedRectangle(cornerRadius: 9))
                            .overlay(
                                RoundedRectangle(cornerRadius: 9)
                                    .strokeBorder(Color.primary.opacity(0.1), lineWidth: 1)
                            )
                        }
                    }
                    .padding(.horizontal, 4)
                }
            }

            // Input Box
            VStack(spacing: 8) {
                ComposerTextEditor(
                    text: $appState.composerText,
                    measuredHeight: $editorHeight,
                    placeholder: "Message \(appState.selectedModelID.isEmpty ? "NovoChat" : appState.selectedModelID)... (Enter to send, Shift+Enter for newline)",
                    onSubmit: {
                        appState.sendMessage()
                    },
                    onPasteImage: {
                        appState.attachImageFromPasteboard()
                    }
                )
                .frame(height: editorHeight)

                HStack(spacing: 8) {
                    // Attach Files / Images Button
                    Button {
                        openFilePicker()
                    } label: {
                        Label("Attach", systemImage: "paperclip")
                            .font(.caption.weight(.medium))
                            .padding(.horizontal, 8)
                            .padding(.vertical, 4)
                            .background(Color.primary.opacity(0.06), in: Capsule())
                    }
                    .buttonStyle(.plain)
                    .help("Attach documents (PDF, DOCX, XLSX, CSV, TXT, Code) or images (100% local parsing)")

                    // DuckDuckGo Web Search Toggle Pill
                    Button {
                        appState.webSearchEnabled.toggle()
                    } label: {
                        HStack(spacing: 5) {
                            Image(systemName: "globe")
                            Text("Web Search")
                        }
                        .font(.caption.weight(.medium))
                        .foregroundStyle(appState.webSearchEnabled ? Color.blue : .secondary)
                        .padding(.horizontal, 9)
                        .padding(.vertical, 4)
                        .background(
                            appState.webSearchEnabled ? Color.blue.opacity(0.14) : Color.primary.opacity(0.05),
                            in: Capsule()
                        )
                        .overlay(
                            Capsule().strokeBorder(
                                appState.webSearchEnabled ? Color.blue.opacity(0.35) : Color.clear,
                                lineWidth: 1
                            )
                        )
                    }
                    .buttonStyle(.plain)
                    .help("Toggle local DuckDuckGo web search tool (⇧⌘W)")

                    // Skills (.md) Pill + Popover
                    Button {
                        showingSkillsPopover.toggle()
                    } label: {
                        HStack(spacing: 5) {
                            Image(systemName: "doc.text.magnifyingglass")
                            let activeCount = appState.activeSkills.count
                            Text(activeCount > 0 ? "Skills (\(activeCount))" : "Skills")
                        }
                        .font(.caption.weight(.medium))
                        .foregroundStyle(appState.activeSkills.isEmpty ? .secondary : Color.teal)
                        .padding(.horizontal, 9)
                        .padding(.vertical, 4)
                        .background(
                            appState.activeSkills.isEmpty ? Color.primary.opacity(0.05) : Color.teal.opacity(0.14),
                            in: Capsule()
                        )
                        .overlay(
                            Capsule().strokeBorder(
                                appState.activeSkills.isEmpty ? Color.clear : Color.teal.opacity(0.35),
                                lineWidth: 1
                            )
                        )
                    }
                    .buttonStyle(.plain)
                    .help("Toggle Markdown skills (.md) for this chat, or type /skill-name")
                    .popover(isPresented: $showingSkillsPopover, arrowEdge: .top) {
                        skillsPopover
                    }

                    // MCP Tools Pill
                    Button {
                        appState.settingsSelectedTab = .mcp
                        appState.showingSettingsSheet = true
                    } label: {
                        HStack(spacing: 5) {
                            Image(systemName: "puzzlepiece.extension")
                            let count = appState.activeMCPToolCount
                            Text(count > 0 ? "MCP (\(count))" : "MCP")
                        }
                        .font(.caption.weight(.medium))
                        .foregroundStyle(appState.activeMCPToolCount > 0 ? Color.purple : .secondary)
                        .padding(.horizontal, 9)
                        .padding(.vertical, 4)
                        .background(
                            appState.activeMCPToolCount > 0 ? Color.purple.opacity(0.14) : Color.primary.opacity(0.05),
                            in: Capsule()
                        )
                    }
                    .buttonStyle(.plain)
                    .help("Configure MCP servers")

                    Spacer()

                    if appState.isGenerating {
                        Button {
                            appState.stopGeneration()
                        } label: {
                            HStack(spacing: 4) {
                                Image(systemName: "stop.fill")
                                Text("Stop")
                            }
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(.white)
                            .padding(.horizontal, 12)
                            .padding(.vertical, 6)
                            .background(Color.red, in: Capsule())
                        }
                        .buttonStyle(.plain)
                    } else {
                        let canSend = !appState.composerText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                            || !appState.pendingAttachments.isEmpty
                        Button {
                            appState.sendMessage()
                        } label: {
                            Image(systemName: "arrow.up.circle.fill")
                                .font(.system(size: 26))
                                .foregroundStyle(canSend ? Color.accentColor : Color.secondary.opacity(0.4))
                        }
                        .buttonStyle(.plain)
                        .disabled(!canSend)
                        .help("Send message (Enter)")
                    }
                }
            }
            .padding(12)
            .background(Color(nsColor: .controlBackgroundColor), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            .overlay(
                RoundedRectangle(cornerRadius: 16, style: .continuous)
                    .strokeBorder(Color.primary.opacity(0.12), lineWidth: 1)
            )
            .shadow(color: .black.opacity(0.06), radius: 8, y: 2)
        }
        .padding(.horizontal, 18)
        .padding(.bottom, 14)
        .padding(.top, 6)
        .sheet(item: $previewAttachment) { att in
            AttachmentPreviewSheet(attachment: att)
        }
    }

    private var skillsPopover: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("Markdown Skills (.md)")
                    .font(.headline)
                Spacer()
                Button("Manage...") {
                    showingSkillsPopover = false
                    appState.settingsSelectedTab = .skills
                    appState.showingSettingsSheet = true
                }
                .font(.caption)
                .buttonStyle(.link)
            }

            if appState.availableSkills.isEmpty {
                VStack(alignment: .leading, spacing: 8) {
                    Text("No .md skills found yet.")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                    Button("Add or Import Skills...") {
                        showingSkillsPopover = false
                        appState.settingsSelectedTab = .skills
                        appState.showingSettingsSheet = true
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.small)
                }
                .padding(.vertical, 6)
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: 6) {
                        ForEach(appState.availableSkills) { skill in
                            let isOn = appState.activeSkillIDs.contains(skill.id)
                            Toggle(isOn: Binding(
                                get: { isOn },
                                set: { _ in appState.toggleSkillForCurrentChat(id: skill.id) }
                            )) {
                                VStack(alignment: .leading, spacing: 1) {
                                    HStack(spacing: 4) {
                                        Text(skill.name)
                                            .font(.callout.weight(.medium))
                                        Text("/\(skill.slug)")
                                            .font(.caption2.monospaced())
                                            .foregroundStyle(.secondary)
                                    }
                                    if !skill.description.isEmpty {
                                        Text(skill.description)
                                            .font(.caption2)
                                            .foregroundStyle(.secondary)
                                            .lineLimit(2)
                                    }
                                }
                            }
                            .toggleStyle(.switch)
                        }
                    }
                }
                .frame(maxHeight: 260)
            }
        }
        .padding(14)
        .frame(width: 310)
    }

    private func openFilePicker() {
        let panel = NSOpenPanel()
        panel.allowsMultipleSelection = true
        panel.canChooseDirectories = false
        panel.canChooseFiles = true
        panel.title = "Attach Documents or Images"
        panel.allowedContentTypes = [
            .pdf, .plainText, .utf8PlainText, .json, .xml, .yaml, .html, .rtf,
            .commaSeparatedText, .tabSeparatedText, .sourceCode, .image,
            UTType(filenameExtension: "docx") ?? .data,
            UTType(filenameExtension: "xlsx") ?? .data,
            UTType(filenameExtension: "md") ?? .plainText,
            .data
        ]
        if panel.runModal() == .OK {
            appState.attachFiles(urls: panel.urls)
        }
    }
}

/// Custom AppKit-backed NSTextView for reliable Enter-to-send, Shift+Enter newline, Cmd+V image paste, and compact auto-sizing.
struct ComposerTextEditor: NSViewRepresentable {
    @Binding var text: String
    @Binding var measuredHeight: CGFloat
    let placeholder: String
    let onSubmit: () -> Void
    let onPasteImage: () -> Bool

    private static let minHeight: CGFloat = 34
    private static let maxHeight: CGFloat = 136

    func makeCoordinator() -> Coordinator {
        Coordinator(self)
    }

    func makeNSView(context: Context) -> NSScrollView {
        let scrollView = NSScrollView()
        scrollView.hasVerticalScroller = true
        scrollView.autohidesScrollers = true
        scrollView.drawsBackground = false
        scrollView.borderType = .noBorder

        let textView = SubmittingTextView()
        textView.delegate = context.coordinator
        textView.onSubmit = onSubmit
        textView.onPasteImage = onPasteImage
        textView.placeholderString = placeholder
        textView.isRichText = false
        textView.allowsUndo = true
        textView.font = NSFont.systemFont(ofSize: NSFont.systemFontSize + 1)
        textView.drawsBackground = false
        textView.textContainerInset = NSSize(width: 2, height: 6)
        textView.isVerticallyResizable = true
        textView.isHorizontallyResizable = false
        textView.autoresizingMask = [.width]
        textView.textContainer?.widthTracksTextView = true
        textView.string = text

        scrollView.documentView = textView
        DispatchQueue.main.async {
            context.coordinator.recalculateHeight(for: textView)
        }
        return scrollView
    }

    func updateNSView(_ nsView: NSScrollView, context: Context) {
        context.coordinator.parent = self
        guard let textView = nsView.documentView as? SubmittingTextView else { return }
        textView.onSubmit = onSubmit
        textView.onPasteImage = onPasteImage
        textView.placeholderString = placeholder
        if textView.string != text {
            textView.string = text
            DispatchQueue.main.async {
                context.coordinator.recalculateHeight(for: textView)
            }
        }
        textView.needsDisplay = true
    }

    @MainActor
    final class Coordinator: NSObject, NSTextViewDelegate {
        var parent: ComposerTextEditor
        init(_ parent: ComposerTextEditor) { self.parent = parent }

        func textDidChange(_ notification: Notification) {
            guard let textView = notification.object as? NSTextView else { return }
            parent.text = textView.string
            recalculateHeight(for: textView)
            textView.needsDisplay = true
        }

        func recalculateHeight(for textView: NSTextView) {
            guard let layoutManager = textView.layoutManager,
                  let textContainer = textView.textContainer else { return }
            layoutManager.ensureLayout(for: textContainer)
            let usedRect = layoutManager.usedRect(for: textContainer)
            let inset = textView.textContainerInset.height * 2
            let contentHeight = usedRect.height + inset + 4
            let clamped = min(max(contentHeight, ComposerTextEditor.minHeight), ComposerTextEditor.maxHeight)
            if abs(parent.measuredHeight - clamped) > 0.5 {
                let target = clamped
                DispatchQueue.main.async {
                    self.parent.measuredHeight = target
                }
            }
        }
    }
}

private final class SubmittingTextView: NSTextView {
    var onSubmit: (() -> Void)?
    var onPasteImage: (() -> Bool)?
    var placeholderString: String = ""

    override func keyDown(with event: NSEvent) {
        let isReturn = event.keyCode == 36 || event.keyCode == 76
        if isReturn && !event.modifierFlags.contains(.shift) && !hasMarkedText() {
            onSubmit?()
            return
        }
        super.keyDown(with: event)
    }

    override func paste(_ sender: Any?) {
        let pb = NSPasteboard.general
        let hasPlainText = pb.string(forType: .string) != nil
        let hasImageOrFile = pb.data(forType: .png) != nil
            || pb.data(forType: .tiff) != nil
            || (pb.readObjects(forClasses: [NSURL.self], options: [.urlReadingFileURLsOnly: true])?.isEmpty == false)

        if hasImageOrFile && !hasPlainText, let onPasteImage, onPasteImage() {
            return
        }
        super.paste(sender)
    }

    override func draw(_ dirtyRect: NSRect) {
        super.draw(dirtyRect)
        if string.isEmpty && !placeholderString.isEmpty {
            let attrs: [NSAttributedString.Key: Any] = [
                .foregroundColor: NSColor.placeholderTextColor,
                .font: font ?? NSFont.systemFont(ofSize: NSFont.systemFontSize + 1)
            ]
            let inset = textContainerInset
            let rect = NSRect(
                x: inset.width + 6,
                y: inset.height,
                width: bounds.width - inset.width * 2 - 12,
                height: bounds.height - inset.height * 2
            )
            placeholderString.draw(in: rect, withAttributes: attrs)
        }
    }
}
