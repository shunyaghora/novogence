import AppKit
import SwiftUI

final class NovoChatAppDelegate: NSObject, NSApplicationDelegate {
    var onTerminate: (@MainActor () async -> Void)?

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.regular)
        NSApp.activate(ignoringOtherApps: true)
    }

    func applicationWillTerminate(_ notification: Notification) {
        if let onTerminate {
            let semaphore = DispatchSemaphore(value: 0)
            Task { @MainActor in
                await onTerminate()
                semaphore.signal()
            }
            _ = semaphore.wait(timeout: .now() + 2.0)
        }
    }
}

@main
struct NovoChatApp: App {
    @NSApplicationDelegateAdaptor(NovoChatAppDelegate.self) var appDelegate
    @State private var appState = AppState()

    var body: some Scene {
        WindowGroup("NovoChat") {
            MainView(appState: appState)
                .frame(minWidth: 940, minHeight: 620)
                .onAppear {
                    appDelegate.onTerminate = { [appState] in
                        await appState.shutdown()
                    }
                }
        }
        .windowStyle(.titleBar)
        .windowToolbarStyle(.unified(showsTitle: false))
        .commands {
            CommandGroup(replacing: .newItem) {
                Button("New Temporary Chat") {
                    appState.startNewTemporaryChat()
                }
                .keyboardShortcut("n", modifiers: .command)

                Button("Save Chat...") {
                    if !appState.currentConversation.messages.isEmpty {
                        appState.showingSaveChatSheet = true
                    }
                }
                .keyboardShortcut("s", modifiers: .command)
                .disabled(appState.currentConversation.messages.isEmpty || !appState.currentConversation.isTemporary)

                Divider()

                Button("Export as Markdown...") {
                    appState.exportCurrentConversation(asJSON: false)
                }
                .disabled(appState.currentConversation.messages.isEmpty)

                Button("Export as JSON...") {
                    appState.exportCurrentConversation(asJSON: true)
                }
                .disabled(appState.currentConversation.messages.isEmpty)
            }

            CommandMenu("Chat") {
                Button("Refresh Models") {
                    if let provider = appState.activeProvider {
                        Task { await appState.refreshModels(for: provider) }
                    }
                }
                .keyboardShortcut("r", modifiers: .command)

                Toggle("Web Search (DuckDuckGo)", isOn: $appState.webSearchEnabled)
                    .keyboardShortcut("w", modifiers: [.command, .shift])

                Divider()

                Button("Settings...") {
                    appState.showingSettingsSheet = true
                }
                .keyboardShortcut(",", modifiers: .command)
            }
        }
    }
}
