import NovoChatCore
import SwiftUI

struct SidebarView: View {
    @Bindable var appState: AppState
    @State private var renamingSummary: ConversationSummary?
    @State private var renameDraft: String = ""

    var body: some View {
        VStack(spacing: 0) {
            // Brand + New Temporary Chat button
            VStack(spacing: 10) {
                HStack(spacing: 8) {
                    ZStack {
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .fill(
                                LinearGradient(
                                    colors: [Color.accentColor, Color.indigo],
                                    startPoint: .topLeading,
                                    endPoint: .bottomTrailing
                                )
                            )
                            .frame(width: 26, height: 26)
                        Image(systemName: "sparkles")
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(.white)
                    }
                    Text("NovoChat")
                        .font(.system(size: 16, weight: .bold))
                    Spacer()
                    Button {
                        appState.startNewTemporaryChat()
                    } label: {
                        Image(systemName: "square.and.pencil")
                            .font(.system(size: 14, weight: .medium))
                    }
                    .buttonStyle(.borderless)
                    .help("New Temporary Chat (⌘N)")
                }

                Button {
                    appState.startNewTemporaryChat()
                } label: {
                    HStack(spacing: 6) {
                        Image(systemName: "plus.bubble")
                        Text("New Temporary Chat")
                            .font(.callout.weight(.medium))
                        Spacer()
                        Text("⌘N")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }
                    .padding(.horizontal, 10)
                    .padding(.vertical, 7)
                    .background(
                        appState.currentConversation.isTemporary
                            ? Color.accentColor.opacity(0.14)
                            : Color.primary.opacity(0.05),
                        in: RoundedRectangle(cornerRadius: 8, style: .continuous)
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: 8, style: .continuous)
                            .strokeBorder(
                                appState.currentConversation.isTemporary
                                    ? Color.accentColor.opacity(0.35)
                                    : Color.clear,
                                lineWidth: 1
                            )
                    )
                }
                .buttonStyle(.plain)

                // Search saved chats
                HStack(spacing: 6) {
                    Image(systemName: "magnifyingglass")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    TextField("Search saved chats...", text: $appState.sidebarSearchQuery)
                        .textFieldStyle(.plain)
                        .font(.callout)
                        .onChange(of: appState.sidebarSearchQuery) { _, _ in
                            Task { await appState.reloadSidebar() }
                        }
                    if !appState.sidebarSearchQuery.isEmpty {
                        Button {
                            appState.sidebarSearchQuery = ""
                        } label: {
                            Image(systemName: "xmark.circle.fill")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 8)
                .padding(.vertical, 6)
                .background(Color.primary.opacity(0.05), in: RoundedRectangle(cornerRadius: 7, style: .continuous))
            }
            .padding(.horizontal, 12)
            .padding(.top, 12)
            .padding(.bottom, 10)

            Divider()

            // Saved Chats List
            if appState.savedConversations.isEmpty {
                VStack(spacing: 8) {
                    Spacer()
                    Image(systemName: "tray")
                        .font(.system(size: 24))
                        .foregroundStyle(.tertiary)
                    Text(appState.sidebarSearchQuery.isEmpty ? "No Saved Chats" : "No Matching Chats")
                        .font(.callout.weight(.medium))
                        .foregroundStyle(.secondary)
                    Text(
                        appState.sidebarSearchQuery.isEmpty
                            ? "Chats start in Temporary Mode.\nClick Save Chat (⌘S) to keep one."
                            : "Try a different search term."
                    )
                    .font(.caption)
                    .foregroundStyle(.tertiary)
                    .multilineTextAlignment(.center)
                    .padding(.horizontal, 18)
                    Spacer()
                }
                .frame(maxWidth: .infinity)
            } else {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 2) {
                        let pinned = appState.savedConversations.filter(\.isPinned)
                        let regular = appState.savedConversations.filter { !$0.isPinned }

                        if !pinned.isEmpty {
                            sectionHeader("Pinned")
                            ForEach(pinned) { summary in
                                sidebarRow(summary)
                            }
                        }

                        if !regular.isEmpty {
                            sectionHeader(pinned.isEmpty ? "Saved Chats" : "Recent")
                            ForEach(regular) { summary in
                                sidebarRow(summary)
                            }
                        }
                    }
                    .padding(.horizontal, 8)
                    .padding(.vertical, 8)
                }
            }

            Divider()

            // Footer: Provider status + Settings button
            HStack(spacing: 8) {
                Button {
                    appState.settingsSelectedTab = .connections
                    appState.showingSettingsSheet = true
                } label: {
                    HStack(spacing: 7) {
                        Circle()
                            .fill(appState.availableModelsForActiveProvider.isEmpty ? Color.orange : Color.green)
                            .frame(width: 7, height: 7)
                        VStack(alignment: .leading, spacing: 1) {
                            Text(appState.activeProvider?.name ?? "No Provider")
                                .font(.caption.weight(.semibold))
                                .lineLimit(1)
                            Text(appState.selectedModelID.isEmpty ? "No model selected" : appState.selectedModelID)
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                        Spacer()
                        Image(systemName: "gearshape")
                            .font(.system(size: 13))
                            .foregroundStyle(.secondary)
                    }
                    .padding(.horizontal, 8)
                    .padding(.vertical, 6)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .help("Settings (⌘,)")
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 6)
        }
        .background(Color(nsColor: .windowBackgroundColor).opacity(0.6))
        .alert("Rename Chat", isPresented: Binding(
            get: { renamingSummary != nil },
            set: { if !$0 { renamingSummary = nil } }
        )) {
            TextField("Chat title", text: $renameDraft)
            Button("Cancel", role: .cancel) { renamingSummary = nil }
            Button("Rename") {
                if let target = renamingSummary {
                    Task { await appState.renameConversation(id: target.id, newTitle: renameDraft) }
                }
                renamingSummary = nil
            }
        }
    }

    private func sectionHeader(_ title: String) -> some View {
        Text(title.uppercased())
            .font(.system(size: 10, weight: .semibold))
            .foregroundStyle(.secondary)
            .padding(.horizontal, 8)
            .padding(.top, 8)
            .padding(.bottom, 3)
    }

    private func sidebarRow(_ summary: ConversationSummary) -> some View {
        let isSelected = !appState.currentConversation.isTemporary && appState.currentConversation.id == summary.id
        return Button {
            Task { await appState.selectSavedConversation(id: summary.id) }
        } label: {
            HStack(spacing: 8) {
                Image(systemName: summary.isPinned ? "pin.fill" : "bubble.left")
                    .font(.system(size: 11))
                    .foregroundStyle(summary.isPinned ? Color.accentColor : .secondary)
                    .frame(width: 14)

                VStack(alignment: .leading, spacing: 2) {
                    Text(summary.title)
                        .font(.callout.weight(isSelected ? .semibold : .regular))
                        .lineLimit(1)
                    Text(summary.updatedAt, style: .relative)
                        .font(.caption2)
                        .foregroundStyle(.tertiary)
                }
                Spacer()
            }
            .padding(.horizontal, 8)
            .padding(.vertical, 6)
            .background(
                isSelected ? Color.accentColor.opacity(0.16) : Color.clear,
                in: RoundedRectangle(cornerRadius: 7, style: .continuous)
            )
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .contextMenu {
            Button("Rename...") {
                renameDraft = summary.title
                renamingSummary = summary
            }
            Button(summary.isPinned ? "Unpin" : "Pin to Top") {
                Task { await appState.togglePinConversation(id: summary.id, currentPinned: summary.isPinned) }
            }
            Divider()
            Button("Delete", role: .destructive) {
                Task { await appState.deleteConversation(id: summary.id) }
            }
        }
    }
}
