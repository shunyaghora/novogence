import NovoChatCore
import SwiftUI

struct ToolsAndParsingSettingsView: View {
    @Bindable var appState: AppState

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 20) {
                // Web Search
                VStack(alignment: .leading, spacing: 10) {
                    Label("DuckDuckGo Local Web Search", systemImage: "globe")
                        .font(.headline)

                    Toggle("Enable DuckDuckGo Web Search by default on new chats", isOn: $appState.config.webSearchEnabledByDefault)
                        .onChange(of: appState.config.webSearchEnabledByDefault) { _, newVal in
                            appState.webSearchEnabled = newVal
                            appState.saveConfig()
                        }

                    Toggle("Auto-fallback for models without native tool calling", isOn: $appState.config.generation.preFetchWebSearchFallback)
                        .onChange(of: appState.config.generation.preFetchWebSearchFallback) { _, _ in appState.saveConfig() }
                    Text("If a model rejects OpenAI function-calling tools, NovoChat will automatically search DuckDuckGo locally and inject the results into the prompt context.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }

                Divider()

                // Local Document & Image Parsing
                VStack(alignment: .leading, spacing: 10) {
                    Label("Local Document & Image Parsers (100% On-Device)", systemImage: "doc.viewfinder")
                        .font(.headline)

                    Toggle("Run on-device Apple Vision OCR on scanned PDF pages", isOn: $appState.config.generation.enableScannedPDFOCR)
                        .onChange(of: appState.config.generation.enableScannedPDFOCR) { _, _ in appState.saveConfig() }

                    Toggle("Also run on-device Vision OCR on uploaded images (helps non-vision text models)", isOn: $appState.config.generation.enableImageOCR)
                        .onChange(of: appState.config.generation.enableImageOCR) { _, _ in appState.saveConfig() }

                    HStack(spacing: 12) {
                        Text("Max characters per parsed document:")
                            .font(.callout)
                        TextField("60000", value: $appState.config.generation.maxDocumentCharacters, format: .number)
                            .textFieldStyle(.roundedBorder)
                            .frame(width: 100)
                            .onChange(of: appState.config.generation.maxDocumentCharacters) { _, _ in appState.saveConfig() }
                        Text("chars (~15k tokens at 60k)")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }

                    Text("Supported locally: PDF (PDFKit + Vision OCR), DOCX & XLSX (local XML), DOC/RTF/ODT (AppKit), HTML, CSV/TSV, Markdown, JSON, source code, and PNG/JPG/WEBP/HEIC/GIF/TIFF images.")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }

                Divider()

                // Agent Loop & Security
                VStack(alignment: .leading, spacing: 10) {
                    Label("Agentic Tool Loop & Storage", systemImage: "lock.shield")
                        .font(.headline)

                    HStack(spacing: 12) {
                        Text("Max tool-calling iterations per turn:")
                            .font(.callout)
                        Stepper(
                            "\(appState.config.generation.maxToolIterations)",
                            value: $appState.config.generation.maxToolIterations,
                            in: 1...25
                        )
                        .onChange(of: appState.config.generation.maxToolIterations) { _, _ in appState.saveConfig() }
                    }

                    Toggle("Store API keys in macOS Keychain (otherwise uses 0600 local secrets file)", isOn: $appState.config.useKeychainForSecrets)
                        .onChange(of: appState.config.useKeychainForSecrets) { _, _ in appState.saveConfig() }

                    Text("Local data directory: \(AppPaths.applicationSupportDirectory.path)")
                        .font(.caption.monospaced())
                        .foregroundStyle(.secondary)
                        .textSelection(.enabled)
                }
            }
            .padding(22)
        }
    }
}
