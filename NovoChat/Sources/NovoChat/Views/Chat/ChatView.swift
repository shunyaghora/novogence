import NovoChatCore
import SwiftUI
import UniformTypeIdentifiers

struct ChatView: View {
    @Bindable var appState: AppState
    @State private var isDropTargeted = false

    var body: some View {
        VStack(spacing: 0) {
            ChatHeaderView(appState: appState)
            Divider()

            // Error Banner
            if let error = appState.errorBanner {
                HStack(spacing: 8) {
                    Image(systemName: "exclamationmark.triangle.fill")
                        .foregroundStyle(.red)
                    Text(error)
                        .font(.callout)
                        .lineLimit(3)
                    Spacer()
                    Button {
                        appState.errorBanner = nil
                    } label: {
                        Image(systemName: "xmark")
                            .font(.caption)
                    }
                    .buttonStyle(.borderless)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .background(Color.red.opacity(0.1))
                Divider()
            }

            // Messages or Welcome Empty State
            if appState.currentConversation.messages.isEmpty {
                welcomeView
            } else {
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(spacing: 18) {
                            ForEach(Array(appState.currentConversation.messages.enumerated()), id: \.element.id) { index, message in
                                let isLastAssistant = message.role == .assistant && index == appState.currentConversation.messages.count - 1
                                MessageBubbleView(
                                    message: message,
                                    isLastAssistant: isLastAssistant,
                                    onRegenerate: { appState.regenerateLastResponse() }
                                )
                                .id(message.id)
                            }
                            Color.clear
                                .frame(height: 1)
                                .id("bottom-anchor")
                        }
                        .padding(.horizontal, 24)
                        .padding(.vertical, 20)
                        .frame(maxWidth: 860)
                        .frame(maxWidth: .infinity)
                    }
                    .onChange(of: appState.currentConversation.messages.last?.content) { _, _ in
                        withAnimation(.easeOut(duration: 0.15)) {
                            proxy.scrollTo("bottom-anchor", anchor: .bottom)
                        }
                    }
                    .onChange(of: appState.currentConversation.messages.count) { _, _ in
                        withAnimation(.easeOut(duration: 0.15)) {
                            proxy.scrollTo("bottom-anchor", anchor: .bottom)
                        }
                    }
                }
            }

            // Pending MCP Tool Approval Banner
            if let approval = appState.pendingApproval {
                approvalBanner(approval)
            }

            ComposerView(appState: appState)
                .frame(maxWidth: 880)
                .frame(maxWidth: .infinity)
        }
        .background(Color(nsColor: .textBackgroundColor))
        .overlay {
            if isDropTargeted {
                ZStack {
                    Color.accentColor.opacity(0.12)
                    VStack(spacing: 10) {
                        Image(systemName: "arrow.down.doc.fill")
                            .font(.system(size: 36))
                            .foregroundStyle(Color.accentColor)
                        Text("Drop documents or images to attach locally")
                            .font(.headline)
                        Text("PDF, DOCX, XLSX, CSV, TXT, Code, PNG, JPG, HEIC...")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    .padding(24)
                    .background(.regularMaterial, in: RoundedRectangle(cornerRadius: 16))
                    .overlay(
                        RoundedRectangle(cornerRadius: 16)
                            .strokeBorder(Color.accentColor, style: StrokeStyle(lineWidth: 2, dash: [6]))
                    )
                }
                .allowsHitTesting(false)
            }
        }
        .onDrop(of: [.fileURL], isTargeted: $isDropTargeted) { providers in
            handleFileDrop(providers: providers)
        }
    }

    private var welcomeView: some View {
        VStack(spacing: 20) {
            Spacer()

            ZStack {
                RoundedRectangle(cornerRadius: 18, style: .continuous)
                    .fill(
                        LinearGradient(
                            colors: [Color.accentColor, Color.indigo],
                            startPoint: .topLeading,
                            endPoint: .bottomTrailing
                        )
                    )
                    .frame(width: 58, height: 58)
                    .shadow(color: Color.accentColor.opacity(0.28), radius: 14, y: 5)
                Image(systemName: "sparkles")
                    .font(.system(size: 26, weight: .semibold))
                    .foregroundStyle(.white)
            }

            VStack(spacing: 6) {
                Text("Welcome to NovoChat")
                    .font(.title.weight(.bold))
                Text("Temporary Mode is active — conversations are not saved until you click Save Chat (⌘S).")
                    .font(.callout)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
            }

            if appState.selectedModelID.isEmpty {
                HStack(spacing: 10) {
                    Image(systemName: "server.rack")
                        .foregroundStyle(.orange)
                    Text("Connect your LM Studio or OpenAI-compatible server to start chatting.")
                        .font(.callout)
                    Button("Configure Server") {
                        appState.settingsSelectedTab = .connections
                        appState.showingSettingsSheet = true
                    }
                    .buttonStyle(.borderedProminent)
                    .controlSize(.small)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 10)
                .background(Color.orange.opacity(0.1), in: RoundedRectangle(cornerRadius: 10))
            }

            HStack(spacing: 12) {
                featureCard(
                    icon: "doc.viewfinder",
                    color: .blue,
                    title: "Local Docs & Vision",
                    subtitle: "Drop PDFs, DOCX, XLSX, CSV, code, or images"
                )
                featureCard(
                    icon: "globe",
                    color: .teal,
                    title: "DuckDuckGo Search",
                    subtitle: "Built-in local web search with zero API keys"
                )
                featureCard(
                    icon: "puzzlepiece.extension",
                    color: .purple,
                    title: "MCP Servers",
                    subtitle: "Connect local stdio or remote HTTP MCP tools"
                )
            }
            .frame(maxWidth: 680)

            Spacer()
        }
        .padding(.horizontal, 24)
    }

    private func featureCard(icon: String, color: Color, title: String, subtitle: String) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Image(systemName: icon)
                .font(.title3)
                .foregroundStyle(color)
            Text(title)
                .font(.callout.weight(.semibold))
            Text(subtitle)
                .font(.caption)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(Color.primary.opacity(0.035), in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        .overlay(
            RoundedRectangle(cornerRadius: 12, style: .continuous)
                .strokeBorder(Color.primary.opacity(0.08), lineWidth: 1)
        )
    }

    private func approvalBanner(_ approval: PendingApprovalPrompt) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Image(systemName: "hand.raised.fill")
                    .foregroundStyle(.orange)
                Text("Approve MCP Tool Execution?")
                    .font(.callout.weight(.semibold))
                Text("\(approval.request.serverName) → \(approval.request.toolDisplayName)")
                    .font(.caption.monospaced())
                    .foregroundStyle(.secondary)
                Spacer()
                Button("Decline") {
                    appState.resolveToolApproval(approved: false)
                }
                .buttonStyle(.bordered)
                .controlSize(.small)

                Button("Approve & Run") {
                    appState.resolveToolApproval(approved: true)
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.small)
            }
            Text(approval.request.argumentsJSON)
                .font(.system(.caption, design: .monospaced))
                .lineLimit(4)
                .padding(6)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(Color.primary.opacity(0.05), in: RoundedRectangle(cornerRadius: 6))
        }
        .padding(12)
        .background(Color.orange.opacity(0.1), in: RoundedRectangle(cornerRadius: 12))
        .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(Color.orange.opacity(0.35), lineWidth: 1))
        .padding(.horizontal, 18)
        .padding(.bottom, 6)
        .frame(maxWidth: 880)
    }

    private func handleFileDrop(providers: [NSItemProvider]) -> Bool {
        var matched = false
        for provider in providers {
            if provider.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) {
                matched = true
                provider.loadItem(forTypeIdentifier: UTType.fileURL.identifier, options: nil) { item, _ in
                    var resolvedURL: URL?
                    if let data = item as? Data, let url = URL(dataRepresentation: data, relativeTo: nil) {
                        resolvedURL = url
                    } else if let url = item as? URL {
                        resolvedURL = url
                    }
                    if let url = resolvedURL {
                        Task { @MainActor in
                            appState.attachFiles(urls: [url])
                        }
                    }
                }
            }
        }
        return matched
    }
}
