import NovoChatCore
import SwiftUI

struct MCPSettingsView: View {
    @Bindable var appState: AppState
    @State private var selectedID: UUID?
    @State private var argsText: String = ""
    @State private var showingJSONSheet = false
    @State private var jsonImportDraft = ""
    @State private var jsonError: String?
    @State private var showLogs = false

    private var activeIndex: Int? {
        if let selectedID {
            return appState.config.mcpServers.firstIndex(where: { $0.id == selectedID })
        }
        return appState.config.mcpServers.indices.first
    }

    var body: some View {
        HSplitView {
            // Left: Server list
            VStack(spacing: 0) {
                HStack {
                    Text("MCP Servers")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    Spacer()
                    Button {
                        jsonImportDraft = MCPServerConfig.exportToStandardJSON(appState.config.mcpServers)
                        jsonError = nil
                        showingJSONSheet = true
                    } label: {
                        Image(systemName: "curlybraces")
                    }
                    .buttonStyle(.borderless)
                    .help("Import / Export mcpServers JSON")

                    Button {
                        let newServer = MCPServerConfig(
                            name: "New MCP Server",
                            enabled: true,
                            transport: .stdio,
                            command: "npx",
                            args: []
                        )
                        appState.config.mcpServers.append(newServer)
                        selectedID = newServer.id
                        argsText = ""
                        appState.saveConfig()
                    } label: {
                        Image(systemName: "plus")
                    }
                    .buttonStyle(.borderless)
                    .help("Add MCP server")
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 10)

                Divider()

                if appState.config.mcpServers.isEmpty {
                    VStack(spacing: 8) {
                        Spacer()
                        Image(systemName: "puzzlepiece.extension")
                            .font(.title2)
                            .foregroundStyle(.tertiary)
                        Text("No MCP Servers")
                            .font(.callout.weight(.medium))
                            .foregroundStyle(.secondary)
                        Text("Add a local Stdio or remote HTTP MCP server, or import JSON.")
                            .font(.caption)
                            .foregroundStyle(.tertiary)
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, 14)
                        Spacer()
                    }
                } else {
                    List(selection: $selectedID) {
                        ForEach(appState.config.mcpServers) { server in
                            let snap = appState.mcpSnapshots[server.id]
                            HStack(spacing: 8) {
                                Circle()
                                    .fill(statusColor(for: snap?.state, enabled: server.enabled))
                                    .frame(width: 8, height: 8)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(server.name)
                                        .font(.callout.weight(.medium))
                                        .lineLimit(1)
                                    Text(server.transport == .stdio ? server.command : server.url)
                                        .font(.caption2.monospaced())
                                        .foregroundStyle(.secondary)
                                        .lineLimit(1)
                                }
                            }
                            .tag(server.id)
                        }
                    }
                    .listStyle(.sidebar)
                }
            }
            .frame(minWidth: 210, maxWidth: 245)

            // Right: Editor + Discovered Tools
            if let idx = activeIndex {
                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        serverEditor(index: idx)
                        Divider()
                        discoveredToolsSection(index: idx)
                    }
                    .padding(20)
                }
                .onChange(of: selectedID) { _, _ in
                    syncArgsDraft()
                }
                .onAppear {
                    syncArgsDraft()
                }
            } else {
                VStack(spacing: 10) {
                    Text("Configure Model Context Protocol (MCP) Servers")
                        .font(.headline)
                    Text("Connect local CLI MCP servers via Stdio (e.g. filesystem, git, sqlite, uvx, npx) or remote HTTP/SSE MCP endpoints.")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: 420)
                    HStack(spacing: 10) {
                        Button("Add MCP Server") {
                            let s = MCPServerConfig(name: "Local MCP", enabled: true, transport: .stdio, command: "python3")
                            appState.config.mcpServers.append(s)
                            selectedID = s.id
                            appState.saveConfig()
                        }
                        .buttonStyle(.borderedProminent)

                        Button("Import mcpServers JSON...") {
                            jsonImportDraft = """
                            {
                              "mcpServers": {
                                "example": {
                                  "command": "npx",
                                  "args": ["-y", "@modelcontextprotocol/server-everything"]
                                }
                              }
                            }
                            """
                            jsonError = nil
                            showingJSONSheet = true
                        }
                        .buttonStyle(.bordered)
                    }
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .onAppear {
            if selectedID == nil {
                selectedID = appState.config.mcpServers.first?.id
            }
            syncArgsDraft()
        }
        .sheet(isPresented: $showingJSONSheet) {
            jsonImportSheet
        }
    }

    @ViewBuilder
    private func serverEditor(index idx: Int) -> some View {
        let server = appState.config.mcpServers[idx]
        let snapshot = appState.mcpSnapshots[server.id]

        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text(server.name.isEmpty ? "MCP Server" : server.name)
                    .font(.headline)
                Spacer()
                Toggle("Enabled", isOn: $appState.config.mcpServers[idx].enabled)
                    .toggleStyle(.switch)
                    .onChange(of: appState.config.mcpServers[idx].enabled) { _, _ in
                        appState.saveConfig()
                        Task { await appState.syncMCPServers() }
                    }
                Button(role: .destructive) {
                    let removeID = server.id
                    Task {
                        await appState.removeMCPServer(id: removeID)
                        selectedID = appState.config.mcpServers.first?.id
                    }
                } label: {
                    Image(systemName: "trash")
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
            }

            // Status Pill + Reconnect
            HStack(spacing: 10) {
                HStack(spacing: 6) {
                    Circle()
                        .fill(statusColor(for: snapshot?.state, enabled: server.enabled))
                        .frame(width: 8, height: 8)
                    Text(snapshot?.state.label ?? "Disconnected")
                        .font(.caption.weight(.medium))
                        .lineLimit(2)
                }
                Spacer()
                Button {
                    appState.saveConfig()
                    Task { await appState.reconnectMCPServer(appState.config.mcpServers[idx]) }
                } label: {
                    Label("Connect / Refresh", systemImage: "arrow.triangle.2.circlepath")
                        .font(.caption)
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.small)
            }
            .padding(10)
            .background(Color.primary.opacity(0.04), in: RoundedRectangle(cornerRadius: 8))

            Grid(alignment: .leading, horizontalSpacing: 12, verticalSpacing: 10) {
                GridRow {
                    Text("Name")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                        .frame(width: 96, alignment: .trailing)
                    TextField("Server Name", text: $appState.config.mcpServers[idx].name)
                        .textFieldStyle(.roundedBorder)
                        .onChange(of: appState.config.mcpServers[idx].name) { _, _ in appState.saveConfig() }
                }

                GridRow {
                    Text("Transport")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                        .frame(width: 96, alignment: .trailing)
                    Picker("", selection: $appState.config.mcpServers[idx].transport) {
                        ForEach(MCPTransportType.allCases) { t in
                            Text(t.displayName).tag(t)
                        }
                    }
                    .pickerStyle(.segmented)
                    .onChange(of: appState.config.mcpServers[idx].transport) { _, _ in appState.saveConfig() }
                }

                if server.transport == .stdio {
                    GridRow {
                        Text("Command")
                            .font(.callout)
                            .foregroundStyle(.secondary)
                            .frame(width: 96, alignment: .trailing)
                        TextField("e.g. npx, uvx, python3, /path/to/binary", text: $appState.config.mcpServers[idx].command)
                            .textFieldStyle(.roundedBorder)
                            .onChange(of: appState.config.mcpServers[idx].command) { _, _ in appState.saveConfig() }
                    }

                    GridRow {
                        Text("Arguments")
                            .font(.callout)
                            .foregroundStyle(.secondary)
                            .frame(width: 96, alignment: .trailing)
                        VStack(alignment: .leading, spacing: 3) {
                            TextField("One argument per line or space-separated", text: $argsText)
                                .textFieldStyle(.roundedBorder)
                                .onChange(of: argsText) { _, newValue in
                                    appState.config.mcpServers[idx].args = Self.splitArgs(newValue)
                                    appState.saveConfig()
                                }
                            Text("Parsed args: \(appState.config.mcpServers[idx].args.joined(separator: " · "))")
                                .font(.caption2.monospaced())
                                .foregroundStyle(.secondary)
                        }
                    }

                    GridRow {
                        Text("Working Dir")
                            .font(.callout)
                            .foregroundStyle(.secondary)
                            .frame(width: 96, alignment: .trailing)
                        TextField("(Optional) Working directory path", text: $appState.config.mcpServers[idx].workingDirectory)
                            .textFieldStyle(.roundedBorder)
                            .onChange(of: appState.config.mcpServers[idx].workingDirectory) { _, _ in appState.saveConfig() }
                    }
                } else {
                    GridRow {
                        Text("Endpoint URL")
                            .font(.callout)
                            .foregroundStyle(.secondary)
                            .frame(width: 96, alignment: .trailing)
                        TextField("http://localhost:8080/mcp", text: $appState.config.mcpServers[idx].url)
                            .textFieldStyle(.roundedBorder)
                            .onChange(of: appState.config.mcpServers[idx].url) { _, _ in appState.saveConfig() }
                    }
                }

                GridRow {
                    Text("Safety")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                        .frame(width: 96, alignment: .trailing)
                    Toggle("Ask for approval before executing tools from this server", isOn: $appState.config.mcpServers[idx].requireApproval)
                        .onChange(of: appState.config.mcpServers[idx].requireApproval) { _, _ in appState.saveConfig() }
                }
            }

            // Environment variables (stdio) or Headers (http)
            if server.transport == .stdio {
                keyValueEditor(
                    title: "Environment Variables",
                    addLabel: "Add Env Var",
                    pairs: $appState.config.mcpServers[idx].env
                )
            } else {
                keyValueEditor(
                    title: "HTTP Headers",
                    addLabel: "Add Header",
                    pairs: $appState.config.mcpServers[idx].headers
                )
            }
        }
    }

    private func keyValueEditor(title: String, addLabel: String, pairs: Binding<[KeyValuePair]>) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(title)
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                Spacer()
                Button {
                    pairs.wrappedValue.append(KeyValuePair())
                    appState.saveConfig()
                } label: {
                    Label(addLabel, systemImage: "plus")
                        .font(.caption)
                }
                .buttonStyle(.bordered)
                .controlSize(.small)
            }
            ForEach(pairs.wrappedValue.indices, id: \.self) { i in
                HStack(spacing: 6) {
                    TextField("Key", text: pairs[i].key)
                        .textFieldStyle(.roundedBorder)
                    TextField("Value", text: pairs[i].value)
                        .textFieldStyle(.roundedBorder)
                    Button {
                        pairs.wrappedValue.remove(at: i)
                        appState.saveConfig()
                    } label: {
                        Image(systemName: "minus.circle").foregroundStyle(.red)
                    }
                    .buttonStyle(.borderless)
                }
            }
        }
    }

    @ViewBuilder
    private func discoveredToolsSection(index idx: Int) -> some View {
        let server = appState.config.mcpServers[idx]
        let snapshot = appState.mcpSnapshots[server.id]
        let tools = snapshot?.tools ?? []

        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text("Discovered Tools (\(tools.count))")
                    .font(.headline)
                Spacer()
                if let logs = snapshot?.logs, !logs.isEmpty {
                    Button(showLogs ? "Hide Logs" : "Show Logs (\(logs.count))") {
                        showLogs.toggle()
                    }
                    .font(.caption)
                    .buttonStyle(.link)
                }
            }

            if tools.isEmpty {
                Text("Click Connect / Refresh to discover tools exposed by this server.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            } else {
                ForEach(tools) { tool in
                    let isEnabled = !server.disabledTools.contains(tool.name)
                    Toggle(isOn: Binding(
                        get: { isEnabled },
                        set: { on in
                            if on {
                                appState.config.mcpServers[idx].disabledTools.remove(tool.name)
                            } else {
                                appState.config.mcpServers[idx].disabledTools.insert(tool.name)
                            }
                            appState.saveConfig()
                        }
                    )) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(tool.name)
                                .font(.callout.monospaced().weight(.medium))
                            if !tool.description.isEmpty {
                                Text(tool.description)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(2)
                            }
                        }
                    }
                    .toggleStyle(.checkbox)
                }
            }

            if showLogs, let logs = snapshot?.logs, !logs.isEmpty {
                ScrollView {
                    Text(logs.joined(separator: "\n"))
                        .font(.system(.caption2, design: .monospaced))
                        .textSelection(.enabled)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(8)
                }
                .frame(height: 120)
                .background(Color.primary.opacity(0.04), in: RoundedRectangle(cornerRadius: 8))
            }
        }
    }

    private var jsonImportSheet: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Import / Export mcpServers JSON")
                .font(.headline)
            Text("Paste standard Claude Desktop / Cursor / Open WebUI mcpServers JSON to import servers.")
                .font(.caption)
                .foregroundStyle(.secondary)

            TextEditor(text: $jsonImportDraft)
                .font(.system(.caption, design: .monospaced))
                .padding(6)
                .background(Color(nsColor: .textBackgroundColor), in: RoundedRectangle(cornerRadius: 8))
                .overlay(RoundedRectangle(cornerRadius: 8).strokeBorder(Color.primary.opacity(0.15)))

            if let jsonError {
                Text(jsonError)
                    .font(.caption)
                    .foregroundStyle(.red)
            }

            HStack {
                Spacer()
                Button("Cancel") { showingJSONSheet = false }
                Button("Import & Replace/Merge") {
                    do {
                        let imported = try MCPServerConfig.importFromStandardJSON(jsonImportDraft)
                        for server in imported {
                            if let existingIdx = appState.config.mcpServers.firstIndex(where: { $0.name == server.name }) {
                                var updated = server
                                updated.id = appState.config.mcpServers[existingIdx].id
                                appState.config.mcpServers[existingIdx] = updated
                            } else {
                                appState.config.mcpServers.append(server)
                            }
                        }
                        selectedID = appState.config.mcpServers.first?.id
                        appState.saveConfig()
                        showingJSONSheet = false
                        Task { await appState.syncMCPServers() }
                    } catch {
                        jsonError = error.localizedDescription
                    }
                }
                .buttonStyle(.borderedProminent)
            }
        }
        .padding(18)
        .frame(width: 560, height: 420)
    }

    private func syncArgsDraft() {
        if let idx = activeIndex {
            argsText = appState.config.mcpServers[idx].args.joined(separator: " ")
        }
    }

    private func statusColor(for state: MCPServerConnectionState?, enabled: Bool) -> Color {
        guard enabled else { return .gray.opacity(0.5) }
        switch state {
        case .connected: return .green
        case .connecting: return .orange
        case .error: return .red
        case .disconnected, .none: return .gray
        }
    }

    private static func splitArgs(_ input: String) -> [String] {
        var result: [String] = []
        var current = ""
        var inQuote: Character?
        for ch in input {
            if let q = inQuote {
                if ch == q {
                    inQuote = nil
                } else {
                    current.append(ch)
                }
            } else if ch == "\"" || ch == "'" {
                inQuote = ch
            } else if ch.isWhitespace {
                if !current.isEmpty {
                    result.append(current)
                    current = ""
                }
            } else {
                current.append(ch)
            }
        }
        if !current.isEmpty { result.append(current) }
        return result
    }
}
