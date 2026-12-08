import SwiftUI

struct SettingsView: View {
    @Bindable var appState: AppState
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        VStack(spacing: 0) {
            HStack {
                Text("NovoChat Settings")
                    .font(.headline)
                Spacer()
                Picker("", selection: $appState.settingsSelectedTab) {
                    Label("Connections", systemImage: "server.rack").tag(SettingsTab.connections)
                    Label("Skills", systemImage: "doc.text.magnifyingglass").tag(SettingsTab.skills)
                    Label("MCP Servers", systemImage: "puzzlepiece.extension").tag(SettingsTab.mcp)
                    Label("Tools & Parsing", systemImage: "wrench.and.screwdriver").tag(SettingsTab.tools)
                }
                .pickerStyle(.segmented)
                .frame(maxWidth: 520)
                Spacer()
                Button("Done") {
                    appState.saveConfig()
                    dismiss()
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.small)
                .keyboardShortcut(.cancelAction)
            }
            .padding(.horizontal, 18)
            .padding(.vertical, 12)
            .background(.bar)

            Divider()

            Group {
                switch appState.settingsSelectedTab {
                case .connections:
                    ProvidersSettingsView(appState: appState)
                case .skills:
                    SkillsSettingsView(appState: appState)
                case .mcp:
                    MCPSettingsView(appState: appState)
                case .tools:
                    ToolsAndParsingSettingsView(appState: appState)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .frame(width: 820, height: 590)
    }
}
