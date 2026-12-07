import NovoChatCore
import SwiftUI

struct ProvidersSettingsView: View {
    @Bindable var appState: AppState
    @State private var selectedID: UUID?
    @State private var revealAPIKey = false
    @State private var testStatus: String?
    @State private var testIsError = false
    @State private var isTesting = false
    @State private var manualModelDraft = ""

    private var activeIndex: Int? {
        if let selectedID {
            return appState.config.providers.firstIndex(where: { $0.id == selectedID })
        }
        return appState.config.providers.indices.first
    }

    var body: some View {
        HSplitView {
            // Left: Providers list
            VStack(spacing: 0) {
                HStack {
                    Text("API Connections")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    Spacer()
                    Button {
                        let newProvider = APIProviderConfig(
                            name: "Custom OpenAI API",
                            baseURL: "https://api.openai.com/v1"
                        )
                        appState.config.providers.append(newProvider)
                        selectedID = newProvider.id
                        appState.saveConfig()
                    } label: {
                        Image(systemName: "plus")
                    }
                    .buttonStyle(.borderless)
                    .help("Add OpenAI-compatible provider")
                }
                .padding(.horizontal, 12)
                .padding(.vertical, 10)

                Divider()

                List(selection: $selectedID) {
                    ForEach(appState.config.providers) { provider in
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                HStack(spacing: 4) {
                                    Text(provider.name)
                                        .font(.callout.weight(.medium))
                                    if appState.config.defaultProviderID == provider.id {
                                        Image(systemName: "star.fill")
                                            .font(.caption2)
                                            .foregroundStyle(.yellow)
                                    }
                                }
                                Text(provider.baseURL)
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                            }
                            Spacer()
                        }
                        .tag(provider.id)
                    }
                }
                .listStyle(.sidebar)
            }
            .frame(minWidth: 210, maxWidth: 240)

            // Right: Selected Provider Editor + Generation Settings
            if let idx = activeIndex {
                ScrollView {
                    VStack(alignment: .leading, spacing: 18) {
                        providerEditor(index: idx)
                        Divider()
                        defaultModelSection(provider: appState.config.providers[idx])
                        Divider()
                        generationSection
                    }
                    .padding(20)
                }
            } else {
                Text("Select or add an API provider.")
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .onAppear {
            if selectedID == nil {
                selectedID = appState.selectedProviderID ?? appState.config.providers.first?.id
            }
        }
    }

    @ViewBuilder
    private func providerEditor(index idx: Int) -> some View {
        let provider = appState.config.providers[idx]
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("Connection Details")
                    .font(.headline)
                Spacer()
                if appState.config.providers.count > 1 {
                    Button(role: .destructive) {
                        let removedID = provider.id
                        appState.config.providers.remove(at: idx)
                        selectedID = appState.config.providers.first?.id
                        if appState.selectedProviderID == removedID {
                            appState.selectedProviderID = appState.config.providers.first?.id
                        }
                        if appState.config.defaultProviderID == removedID {
                            appState.config.defaultProviderID = appState.config.providers.first?.id
                        }
                        appState.saveConfig()
                    } label: {
                        Label("Delete", systemImage: "trash")
                            .font(.caption)
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                }
            }

            Grid(alignment: .leading, horizontalSpacing: 12, verticalSpacing: 10) {
                GridRow {
                    Text("Name")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                        .frame(width: 100, alignment: .trailing)
                    TextField("LM Studio", text: $appState.config.providers[idx].name)
                        .textFieldStyle(.roundedBorder)
                        .onChange(of: appState.config.providers[idx].name) { _, _ in appState.saveConfig() }
                }

                GridRow {
                    Text("Base URL")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                        .frame(width: 100, alignment: .trailing)
                    VStack(alignment: .leading, spacing: 3) {
                        TextField("http://your-server:1234/v1", text: $appState.config.providers[idx].baseURL)
                            .textFieldStyle(.roundedBorder)
                            .onChange(of: appState.config.providers[idx].baseURL) { _, _ in appState.saveConfig() }
                        Text("Normalized endpoint: \(provider.normalizedBaseURL)")
                            .font(.caption2.monospaced())
                            .foregroundStyle(.secondary)
                    }
                }

                GridRow {
                    Text("API Key")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                        .frame(width: 100, alignment: .trailing)
                    HStack(spacing: 6) {
                        let keyBinding = Binding<String>(
                            get: { appState.apiKeys[provider.id] ?? "" },
                            set: { appState.updateAPIKey($0, for: provider.id) }
                        )
                        if revealAPIKey {
                            TextField("Bearer API Key (optional for local servers)", text: keyBinding)
                                .textFieldStyle(.roundedBorder)
                        } else {
                            SecureField("Bearer API Key (optional for local servers)", text: keyBinding)
                                .textFieldStyle(.roundedBorder)
                        }
                        Button {
                            revealAPIKey.toggle()
                        } label: {
                            Image(systemName: revealAPIKey ? "eye.slash" : "eye")
                        }
                        .buttonStyle(.bordered)
                        .controlSize(.small)
                    }
                }

                GridRow {
                    Text("TLS")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                        .frame(width: 100, alignment: .trailing)
                    Toggle("Allow self-signed HTTPS certificates (for LAN servers)", isOn: $appState.config.providers[idx].allowSelfSignedTLS)
                        .onChange(of: appState.config.providers[idx].allowSelfSignedTLS) { _, _ in appState.saveConfig() }
                }
            }

            // Custom Headers
            VStack(alignment: .leading, spacing: 6) {
                HStack {
                    Text("Custom HTTP Headers")
                        .font(.caption.weight(.semibold))
                        .foregroundStyle(.secondary)
                    Spacer()
                    Button {
                        appState.config.providers[idx].customHeaders.append(KeyValuePair())
                        appState.saveConfig()
                    } label: {
                        Label("Add Header", systemImage: "plus")
                            .font(.caption)
                    }
                    .buttonStyle(.bordered)
                    .controlSize(.small)
                }

                ForEach(appState.config.providers[idx].customHeaders.indices, id: \.self) { hIdx in
                    HStack(spacing: 6) {
                        TextField("Header Name", text: $appState.config.providers[idx].customHeaders[hIdx].key)
                            .textFieldStyle(.roundedBorder)
                        TextField("Value", text: $appState.config.providers[idx].customHeaders[hIdx].value)
                            .textFieldStyle(.roundedBorder)
                        Button {
                            appState.config.providers[idx].customHeaders.remove(at: hIdx)
                            appState.saveConfig()
                        } label: {
                            Image(systemName: "minus.circle")
                                .foregroundStyle(.red)
                        }
                        .buttonStyle(.borderless)
                    }
                    .onChange(of: appState.config.providers[idx].customHeaders) { _, _ in appState.saveConfig() }
                }
            }
            .padding(.top, 4)

            // Test Connection Button
            HStack(spacing: 12) {
                Button {
                    isTesting = true
                    testStatus = nil
                    Task {
                        let result = await appState.testConnection(provider: appState.config.providers[idx])
                        isTesting = false
                        switch result {
                        case .success(let res):
                            testIsError = false
                            testStatus = "Connected! Found \(res.models.count) model\(res.models.count == 1 ? "" : "s") in \(res.latencyMs) ms."
                            if appState.selectedProviderID == provider.id && appState.selectedModelID.isEmpty,
                               let first = res.models.first {
                                appState.selectedModelID = first.id
                            }
                        case .failure(let err):
                            testIsError = true
                            testStatus = err.localizedDescription
                        }
                    }
                } label: {
                    HStack(spacing: 6) {
                        if isTesting { ProgressView().controlSize(.small) }
                        Text("Test Connection & Fetch Models")
                    }
                }
                .buttonStyle(.borderedProminent)
                .disabled(isTesting)

                if let testStatus {
                    Text(testStatus)
                        .font(.caption)
                        .foregroundStyle(testIsError ? .red : .green)
                        .lineLimit(2)
                }
            }
        }
    }

    @ViewBuilder
    private func defaultModelSection(provider: APIProviderConfig) -> some View {
        let fetched = appState.modelsByProvider[provider.id] ?? []
        VStack(alignment: .leading, spacing: 10) {
            Text("Models & Default Selection")
                .font(.headline)

            if let defModel = appState.config.defaultModelID, !defModel.isEmpty {
                let defProviderName = appState.config.providers.first(where: { $0.id == appState.config.defaultProviderID })?.name ?? "Provider"
                HStack(spacing: 6) {
                    Image(systemName: "star.fill")
                        .foregroundStyle(.yellow)
                    Text("Current Default:")
                        .font(.callout.weight(.medium))
                    Text("\(defModel) (\(defProviderName))")
                        .font(.callout.monospaced())
                        .foregroundStyle(.secondary)
                }
            } else {
                Text("No default model set yet. Test connection and star a model below.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
            }

            if !fetched.isEmpty {
                VStack(alignment: .leading, spacing: 4) {
                    ForEach(fetched) { model in
                        let isDef = appState.config.defaultModelID == model.id && appState.config.defaultProviderID == provider.id
                        HStack {
                            Text(model.id)
                                .font(.callout.monospaced())
                            Spacer()
                            Button {
                                appState.setDefaultModel(providerID: provider.id, modelID: model.id)
                            } label: {
                                Label(isDef ? "Default" : "Set Default", systemImage: isDef ? "star.fill" : "star")
                                    .font(.caption)
                            }
                            .buttonStyle(.bordered)
                            .controlSize(.small)
                            .tint(isDef ? .yellow : nil)
                        }
                        .padding(.horizontal, 8)
                        .padding(.vertical, 5)
                        .background(Color.primary.opacity(0.03), in: RoundedRectangle(cornerRadius: 6))
                    }
                }
            }

            // Manual Model ID entry
            if let idx = activeIndex {
                HStack(spacing: 8) {
                    TextField("Add manual model ID (optional fallback)...", text: $manualModelDraft)
                        .textFieldStyle(.roundedBorder)
                    Button("Add") {
                        let trimmed = manualModelDraft.trimmingCharacters(in: .whitespacesAndNewlines)
                        guard !trimmed.isEmpty else { return }
                        if !appState.config.providers[idx].manualModelIDs.contains(trimmed) {
                            appState.config.providers[idx].manualModelIDs.append(trimmed)
                            appState.saveConfig()
                        }
                        manualModelDraft = ""
                    }
                    .buttonStyle(.bordered)
                }
            }
        }
    }

    private var generationSection: some View {
        VStack(alignment: .leading, spacing: 12) {
            Text("Default Generation Parameters")
                .font(.headline)

            VStack(alignment: .leading, spacing: 4) {
                Text("System Prompt")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.secondary)
                TextEditor(text: $appState.config.generation.systemPrompt)
                    .font(.callout)
                    .frame(height: 68)
                    .padding(4)
                    .background(Color(nsColor: .textBackgroundColor), in: RoundedRectangle(cornerRadius: 6))
                    .overlay(RoundedRectangle(cornerRadius: 6).strokeBorder(Color.primary.opacity(0.15), lineWidth: 1))
                    .onChange(of: appState.config.generation.systemPrompt) { _, _ in appState.saveConfig() }
            }

            HStack(spacing: 24) {
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text("Temperature")
                            .font(.caption)
                        Spacer()
                        Text(String(format: "%.2f", appState.config.generation.temperature))
                            .font(.caption.monospacedDigit())
                    }
                    Slider(value: $appState.config.generation.temperature, in: 0...2, step: 0.05)
                        .onChange(of: appState.config.generation.temperature) { _, _ in appState.saveConfig() }
                }

                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Text("Top-P")
                            .font(.caption)
                        Spacer()
                        Text(String(format: "%.2f", appState.config.generation.topP))
                            .font(.caption.monospacedDigit())
                    }
                    Slider(value: $appState.config.generation.topP, in: 0.05...1.0, step: 0.05)
                        .onChange(of: appState.config.generation.topP) { _, _ in appState.saveConfig() }
                }
            }

            HStack(spacing: 20) {
                HStack(spacing: 8) {
                    Text("Max Tokens (0 = server default)")
                        .font(.caption)
                    TextField("0", value: Binding(
                        get: { appState.config.generation.maxTokens ?? 0 },
                        set: { appState.config.generation.maxTokens = $0 > 0 ? $0 : nil; appState.saveConfig() }
                    ), format: .number)
                    .textFieldStyle(.roundedBorder)
                    .frame(width: 80)
                }

                HStack(spacing: 8) {
                    Text("Timeout (sec)")
                        .font(.caption)
                    TextField("120", value: $appState.config.generation.timeoutSeconds, format: .number)
                        .textFieldStyle(.roundedBorder)
                        .frame(width: 70)
                        .onChange(of: appState.config.generation.timeoutSeconds) { _, _ in appState.saveConfig() }
                }
            }
        }
    }
}
