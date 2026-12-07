import AppKit
import NovoChatCore
import SwiftUI

struct MessageBubbleView: View {
    let message: ChatMessage
    let isLastAssistant: Bool
    let onRegenerate: () -> Void

    @State private var showReasoning = false
    @State private var copied = false
    @State private var previewAttachment: ChatAttachment?

    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            if message.role == .user {
                Spacer(minLength: 60)
                userBubble
            } else if message.role == .assistant {
                assistantRow
                Spacer(minLength: 24)
            }
        }
        .sheet(item: $previewAttachment) { attachment in
            AttachmentPreviewSheet(attachment: attachment)
        }
    }

    private var userBubble: some View {
        VStack(alignment: .trailing, spacing: 8) {
            if !message.attachments.isEmpty {
                HStack(spacing: 8) {
                    ForEach(message.attachments) { att in
                        Button {
                            previewAttachment = att
                        } label: {
                            attachmentBadge(att)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }

            if !message.content.isEmpty {
                Text(message.content)
                    .font(.body)
                    .textSelection(.enabled)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                    .background(Color.accentColor.opacity(0.16), in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .overlay(
                        RoundedRectangle(cornerRadius: 14, style: .continuous)
                            .strokeBorder(Color.accentColor.opacity(0.25), lineWidth: 1)
                    )
            }
        }
    }

    private var assistantRow: some View {
        HStack(alignment: .top, spacing: 12) {
            ZStack {
                Circle()
                    .fill(
                        LinearGradient(
                            colors: [Color.accentColor.opacity(0.85), Color.indigo],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing
                        )
                    )
                    .frame(width: 28, height: 28)
                Image(systemName: "sparkles")
                    .font(.system(size: 12, weight: .semibold))
                    .foregroundStyle(.white)
            }
            .padding(.top, 2)

            VStack(alignment: .leading, spacing: 10) {
                HStack(spacing: 6) {
                    Text(message.modelID ?? "Assistant")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    if message.isStreaming {
                        ProgressView()
                            .controlSize(.mini)
                    }
                }

                // Collapsible Reasoning / Think block
                if !message.reasoning.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                    DisclosureGroup(isExpanded: $showReasoning) {
                        Text(message.reasoning.trimmingCharacters(in: .whitespacesAndNewlines))
                            .font(.callout)
                            .foregroundStyle(.secondary)
                            .textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(10)
                            .background(Color.primary.opacity(0.03), in: RoundedRectangle(cornerRadius: 8))
                    } label: {
                        HStack(spacing: 6) {
                            Image(systemName: "brain.head.profile")
                                .font(.caption)
                                .foregroundStyle(.purple)
                            Text(message.isStreaming && message.content.isEmpty ? "Thinking..." : "Thought Process")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(.secondary)
                        }
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 6)
                    .background(Color.purple.opacity(0.05), in: RoundedRectangle(cornerRadius: 9))
                }

                // Tool call cards
                if !message.toolCalls.isEmpty {
                    VStack(spacing: 6) {
                        ForEach(message.toolCalls) { tc in
                            ToolCallCardView(record: tc)
                        }
                    }
                }

                // Main Markdown Response
                if !message.content.isEmpty {
                    MarkdownContentView(text: message.content)
                } else if message.isStreaming && message.toolCalls.isEmpty && message.reasoning.isEmpty {
                    HStack(spacing: 6) {
                        ProgressView().controlSize(.small)
                        Text("Generating response...")
                            .font(.callout)
                            .foregroundStyle(.secondary)
                    }
                }

                // Action bar
                if !message.isStreaming && !message.content.isEmpty {
                    HStack(spacing: 12) {
                        Button {
                            NSPasteboard.general.clearContents()
                            NSPasteboard.general.setString(message.content, forType: .string)
                            copied = true
                            DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) {
                                copied = false
                            }
                        } label: {
                            Label(copied ? "Copied" : "Copy", systemImage: copied ? "checkmark" : "doc.on.doc")
                                .font(.caption)
                        }
                        .buttonStyle(.borderless)

                        if isLastAssistant {
                            Button {
                                onRegenerate()
                            } label: {
                                Label("Regenerate", systemImage: "arrow.clockwise")
                                    .font(.caption)
                            }
                            .buttonStyle(.borderless)
                        }
                    }
                    .foregroundStyle(.secondary)
                    .padding(.top, 2)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    @ViewBuilder
    private func attachmentBadge(_ att: ChatAttachment) -> some View {
        HStack(spacing: 6) {
            if att.kind == .image, let data = att.thumbnailData, let nsImage = NSImage(data: data) {
                Image(nsImage: nsImage)
                    .resizable()
                    .scaledToFill()
                    .frame(width: 34, height: 34)
                    .clipShape(RoundedRectangle(cornerRadius: 6))
            } else {
                Image(systemName: att.kind == .image ? "photo" : "doc.text.fill")
                    .font(.callout)
                    .foregroundStyle(Color.accentColor)
                    .frame(width: 24)
            }
            VStack(alignment: .leading, spacing: 1) {
                Text(att.filename)
                    .font(.caption.weight(.medium))
                    .lineLimit(1)
                    .frame(maxWidth: 160, alignment: .leading)
                HStack(spacing: 4) {
                    Text(att.formattedSize)
                    if let pages = att.pageCount {
                        Text("· \(pages)p")
                    }
                    Text("· ~\(att.estimatedTokens) tok")
                }
                .font(.caption2)
                .foregroundStyle(.secondary)
            }
        }
        .padding(.horizontal, 8)
        .padding(.vertical, 5)
        .background(Color.primary.opacity(0.06), in: RoundedRectangle(cornerRadius: 8, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 8, style: .continuous)
                .strokeBorder(Color.primary.opacity(0.1), lineWidth: 1)
        )
    }
}

struct AttachmentPreviewSheet: View {
    let attachment: ChatAttachment
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(attachment.filename)
                        .font(.headline)
                    HStack(spacing: 8) {
                        Text(attachment.mimeType)
                        Text("· \(attachment.formattedSize)")
                        if let pages = attachment.pageCount {
                            Text("· \(pages) pages")
                        }
                        if attachment.truncated {
                            Text("· Truncated")
                                .foregroundStyle(.orange)
                        }
                    }
                    .font(.caption)
                    .foregroundStyle(.secondary)
                }
                Spacer()
                Button("Close") { dismiss() }
                    .keyboardShortcut(.cancelAction)
            }

            Divider()

            if attachment.kind == .image,
               let b64 = attachment.imageBase64,
               let data = Data(base64Encoded: b64),
               let nsImg = NSImage(data: data) {
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        Image(nsImage: nsImg)
                            .resizable()
                            .scaledToFit()
                            .frame(maxHeight: 360)
                            .clipShape(RoundedRectangle(cornerRadius: 8))
                        if let ocr = attachment.ocrText, !ocr.isEmpty {
                            Text("On-Device Vision OCR Text")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(.secondary)
                            Text(ocr)
                                .font(.system(.caption, design: .monospaced))
                                .textSelection(.enabled)
                                .padding(10)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .background(Color.primary.opacity(0.05), in: RoundedRectangle(cornerRadius: 8))
                        }
                    }
                }
            } else {
                ScrollView {
                    Text(attachment.extractedText ?? "(No text extracted)")
                        .font(.system(.callout, design: .monospaced))
                        .textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(10)
                }
                .background(Color.primary.opacity(0.04), in: RoundedRectangle(cornerRadius: 8))
            }
        }
        .padding(18)
        .frame(width: 640, height: 500)
    }
}
