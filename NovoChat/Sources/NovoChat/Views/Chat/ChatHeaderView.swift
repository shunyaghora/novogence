import NovoChatCore
import SwiftUI

struct ChatHeaderView: View {
    @Bindable var appState: AppState
    @State private var showingModelPicker = false
    @State private var modelSearch = ""
    @State private var showingToolsPopover = false

    var body: some View {
        HStack(spacing: 12) {
            // Model Selector Button (Open WebUI Style)
            Button {
                showingModelPicker.toggle()
            } label: {
                HStack(spacing: 7) {
                    Image(systemName: "cpu")
                        .font(.system(size: 12, weight: .semibold))
                        .foregroundStyle(Color.accentColor)
                    VStack(alignment: .leading, spacing: 0) {
                        HStack(spacing: 4) {
                            Text(appState.selectedModelID.isEmpty ? "Select a Model" : appState.selectedModelID)
                                .font(.callout.weight(.semibold))
                                .lineLimit(1)
                            if appState.selectedModelID == appState.config.defaultModelID &&
                                appState.selectedProviderID == appState.config.defaultProviderID &&
                                !appState.selectedModelID.isEmpty {
                                Image(systemName: "star.fill")
                                    .font(.system(size: 9))
                                    .foregroundStyle(.yellow)
                            }
                        }
                        if let provider = appState.activeProvider {
                            Text(provider.name)
                                .font(.caption2)
                                .foregroundStyle(.secondary)
                        }
                    }
                    Image(systemName: "chevron.down")
                        .font(.system(size: 10, weight: .semibold))
                        .foregroundStyle(.secondary)
                }
                .padding(.horizontal, 10)
                .padding(.vertical, 5)
                .background(Color.primary.opacity(0.05), in: RoundedRectangle(cornerRadius: 8, style: .continuous))
            }
            .buttonStyle(.plain)
            .popover(isPresented: $showingModelPicker, arrowEdge: .bottom) {
                modelPickerPopover
            }

            Spacer()

            // Temporary Mode Pill + Save Chat CTA  OR  Saved Chat Title
            if appState.currentConversation.isTemporary {
                let canSave = !appState.currentConversation.messages.isEmpty
                HStack(spacing: 8) {
                    HStack(spacing: 5) {
                        Image(systemName: "eye.slash")
                            .font(.caption)
                        Text("Temporary Mode")
                            .font(.caption.weight(.medium))
                    }
                    .foregroundStyle(.orange)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 4)
                    .frame(minWidth: 126, minHeight: 24)
                    .background(Color.orange.opacity(0.12), in: Capsule())
                    .help("This conversation lives only in memory and will not be saved unless you click Save Chat.")

                    Button {
                        appState.showingSaveChatSheet = true
                    } label: {
                        HStack(spacing: 5) {
                            Image(systemName: "bookmark.fill")
                                .font(.caption)
                            Text("Save Chat")
                                .font(.caption.weight(.semibold))
                        }
                        .foregroundStyle(.white)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 4)
                        .frame(minWidth: 126, minHeight: 24)
                        .background(
                            canSave ? Color.accentColor : Color.accentColor.opacity(0.35),
                            in: Capsule()
                        )
                        .contentShape(Capsule())
                    }
                    .buttonStyle(.plain)
                    .disabled(!canSave)
                    .help("Save this temporary conversation with a title (⌘S)")
                }
            } else {
                HStack(spacing: 8) {
                    HStack(spacing: 5) {
                        Image(systemName: "bookmark.fill")
                            .font(.caption2)
                            .foregroundStyle(Color.accentColor)
                        Text(appState.currentConversation.title)
                            .font(.callout.weight(.medium))
                            .lineLimit(1)
                            .frame(maxWidth: 220, alignment: .leading)
                    }
                    Menu {
                        Button("Export as Markdown...") {
                            appState.exportCurrentConversation(asJSON: false)
                        }
                        Button("Export as JSON...") {
                            appState.exportCurrentConversation(asJSON: true)
                        }
                    } label: {
                        Image(systemName: "square.and.arrow.up")
                            .font(.caption)
                    }
                    .menuStyle(.borderlessButton)
                    .frame(width: 24)
                    .help("Export conversation")
                }
            }

            // Tools Quick Popover
            Button {
                showingToolsPopover.toggle()
            } label: {
                HStack(spacing: 5) {
                    Image(systemName: "wrench.and.screwdriver")
                        .font(.caption)
                    let activeCount = (appState.webSearchEnabled ? 1 : 0) + appState.activeMCPToolCount + appState.activeSkills.count
                    if activeCount > 0 {
                        Text("\(activeCount)")
                            .font(.caption2.weight(.bold))
                            .padding(.horizontal, 5)
                            .padding(.vertical, 1)
                            .background(Color.accentColor.opacity(0.18), in: Capsule())
                    }
                }
                .padding(.horizontal, 8)
                .padding(.vertical, 5)
                .background(Color.primary.opacity(0.05), in: RoundedRectangle(cornerRadius: 7, style: .continuous))
            }
            .buttonStyle(.plain)
            .help("Active Tools & MCP Servers")
            .popover(isPresented: $showingToolsPopover, arrowEdge: .bottom) {
                toolsPopover
            }

            Button {
                appState.showingSettingsSheet = true
            } label: {
                Image(systemName: "slider.horizontal.3")
                    .font(.system(size: 13))
                    .padding(6)
                    .background(Color.primary.opacity(0.05), in: RoundedRectangle(cornerRadius: 7, style: .continuous))
            }
            .buttonStyle(.plain)
            .help("Settings (⌘,)")
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(.bar)
    }

    private var modelPickerPopover: some View {
        VStack(alignment: .leading, spacing: 10) {
            // Provider Switcher
            if appState.config.providers.count > 1 {
                Picker("Provider", selection: Binding(
                    get: { appState.selectedProviderID ?? appState.config.providers.first?.id ?? UUID() },
                    set: { newID in
                        appState.selectedProviderID = newID
                        if let p = appState.config.providers.first(where: { $0.id == newID }) {
                            Task { await appState.refreshModels(for: p, silent: true) }
                        }
                    }
                )) {
                    ForEach(appState.config.providers) { p in
                        Text(p.name).tag(p.id)
                    }
                }
                .pickerStyle(.segmented)
            }

            HStack(spacing: 6) {
                Image(systemName: "magnifyingglass")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                TextField("Filter models...", text: $modelSearch)
                    .textFieldStyle(.plain)
                Button {
                    if let provider = appState.activeProvider {
                        Task { await appState.refreshModels(for: provider) }
                    }
                } label: {
                    if appState.isFetchingModels {
                        ProgressView().controlSize(.small)
                    } else {
                        Image(systemName: "arrow.clockwise")
                    }
                }
                .buttonStyle(.borderless)
                .help("Refresh models from server")
            }
            .padding(7)
            .background(Color.primary.opacity(0.06), in: RoundedRectangle(cornerRadius: 7))

            let filtered = appState.availableModelsForActiveProvider.filter { model in
                modelSearch.isEmpty || model.id.localizedCaseInsensitiveContains(modelSearch)
            }

            if filtered.isEmpty {
                VStack(spacing: 8) {
                    Text(appState.isFetchingModels ? "Loading models..." : "No models loaded")
                        .font(.callout.weight(.medium))
                        .foregroundStyle(.secondary)
                    if let err = appState.lastModelFetchError {
                        Text(err)
                            .font(.caption)
                            .foregroundStyle(.red)
                            .lineLimit(3)
                    }
                    Button("Configure Connection...") {
                        showingModelPicker = false
                        appState.settingsSelectedTab = .connections
                        appState.showingSettingsSheet = true
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 16)
            } else {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 3) {
                        ForEach(filtered) { model in
                            let providerID = appState.activeProvider?.id ?? UUID()
                            let isCurrent = appState.selectedModelID == model.id
                            let isDefault = appState.config.defaultModelID == model.id &&
                                appState.config.defaultProviderID == providerID

                            HStack(spacing: 8) {
                                Button {
                                    appState.selectModel(providerID: providerID, modelID: model.id)
                                    showingModelPicker = false
                                } label: {
                                    HStack(spacing: 6) {
                                        Image(systemName: isCurrent ? "checkmark.circle.fill" : "circle")
                                            .font(.caption)
                                            .foregroundStyle(isCurrent ? Color.accentColor : .secondary)
                                        Text(model.id)
                                            .font(.callout)
                                            .lineLimit(1)
                                            .truncationMode(.middle)
                                        Spacer()
                                    }
                                    .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)

                                Button {
                                    appState.setDefaultModel(providerID: providerID, modelID: model.id)
                                } label: {
                                    Image(systemName: isDefault ? "star.fill" : "star")
                                        .font(.caption)
                                        .foregroundStyle(isDefault ? .yellow : .secondary)
                                }
                                .buttonStyle(.plain)
                                .help(isDefault ? "Default model" : "Set as default model")
                            }
                            .padding(.horizontal, 8)
                            .padding(.vertical, 6)
                            .background(
                                isCurrent ? Color.accentColor.opacity(0.12) : Color.clear,
                                in: RoundedRectangle(cornerRadius: 6)
                            )
                        }
                    }
                }
                .frame(maxHeight: 280)
            }

            Divider()
            HStack {
                Text("Click ★ to set default model")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                Spacer()
                Button("Manage Servers...") {
                    showingModelPicker = false
                    appState.settingsSelectedTab = .connections
                    appState.showingSettingsSheet = true
                }
                .font(.caption)
                .buttonStyle(.link)
            }
        }
        .padding(12)
        .frame(width: 340)
    }

    private var toolsPopover: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Tools for This Chat")
                .font(.headline)

            Toggle(isOn: $appState.webSearchEnabled) {
                HStack(spacing: 6) {
                    Image(systemName: "globe")
                        .foregroundStyle(.blue)
                    VStack(alignment: .leading, spacing: 1) {
                        Text("DuckDuckGo Web Search")
                            .font(.callout.weight(.medium))
                        Text("Local search + webpage reader (no API key)")
                            .font(.caption2)
                            .foregroundStyle(.secondary)
                    }
                }
            }
            .toggleStyle(.switch)

            Divider()

            HStack {
                Text("Skills (.md)")
                    .font(.subheadline.weight(.semibold))
                Spacer()
                Button("Manage...") {
                    showingToolsPopover = false
                    appState.settingsSelectedTab = .skills
                    appState.showingSettingsSheet = true
                }
                .font(.caption)
                .buttonStyle(.link)
            }

            if appState.availableSkills.isEmpty {
                Text("No .md skills installed yet.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            } else {
                ForEach(appState.availableSkills.prefix(6)) { skill in
                    Toggle(isOn: Binding(
                        get: { appState.activeSkillIDs.contains(skill.id) },
                        set: { _ in appState.toggleSkillForCurrentChat(id: skill.id) }
                    )) {
                        VStack(alignment: .leading, spacing: 1) {
                            Text(skill.name)
                                .font(.callout.weight(.medium))
                            Text("/\(skill.slug)")
                                .font(.caption2.monospaced())
                                .foregroundStyle(.secondary)
                        }
                    }
                    .toggleStyle(.switch)
                }
            }

            Divider()

            HStack {
                Text("MCP Servers")
                    .font(.subheadline.weight(.semibold))
                Spacer()
                Button("Configure...") {
                    showingToolsPopover = false
                    appState.settingsSelectedTab = .mcp
                    appState.showingSettingsSheet = true
                }
                .font(.caption)
                .buttonStyle(.link)
            }

            let enabledServers = appState.config.mcpServers.filter(\.enabled)
            if enabledServers.isEmpty {
                Text("No enabled MCP servers. Add one in Settings → MCP Servers.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            } else {
                ForEach(enabledServers) { server in
                    let snap = appState.mcpSnapshots[server.id]
                    let isOn = appState.activeMCPServerIDs.contains(server.id)
                    Toggle(isOn: Binding(
                        get: { isOn },
                        set: { enabled in
                            if enabled {
                                appState.activeMCPServerIDs.insert(server.id)
                            } else {
                                appState.activeMCPServerIDs.remove(server.id)
                            }
                        }
                    )) {
                        HStack(spacing: 6) {
                            Circle()
                                .fill(snap?.state.isConnected == true ? Color.green : Color.orange)
                                .frame(width: 7, height: 7)
                            VStack(alignment: .leading, spacing: 1) {
                                Text(server.name)
                                    .font(.callout.weight(.medium))
                                Text(snap?.state.label ?? "Disconnected")
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
                    .toggleStyle(.switch)
                }
            }
        }
        .padding(14)
        .frame(width: 310)
    }
}
