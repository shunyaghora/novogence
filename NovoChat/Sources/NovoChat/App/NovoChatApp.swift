import AppKit
import SwiftUI

final class NovoChatAppDelegate: NSObject, NSApplicationDelegate {
    var onTerminate: (@MainActor () async -> Void)?
    var onReopenMainWindow: (@MainActor () -> Void)?

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.regular)
        NSApp.activate(ignoringOtherApps: true)
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        if !flag {
            if let minimized = sender.windows.first(where: { $0.isMiniaturized }) {
                minimized.deminiaturize(nil)
                minimized.makeKeyAndOrderFront(nil)
            } else {
                Task { @MainActor [weak self] in
                    self?.onReopenMainWindow?()
                }
            }
            sender.activate(ignoringOtherApps: true)
        }
        return true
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
    @Environment(\.openWindow) private var openWindow
    @State private var appState = AppState()

    var body: some Scene {
        Window("NovoChat", id: "main") {
            MainView(appState: appState)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(WindowMinSizeConfigurator(minSize: NSSize(width: 820, height: 560)))
                .onAppear {
                    appDelegate.onTerminate = { [appState] in
                        await appState.shutdown()
                    }
                    appDelegate.onReopenMainWindow = { [openWindow] in
                        openWindow(id: "main")
                        NSApp.activate(ignoringOtherApps: true)
                    }
                }
        }
        .defaultSize(width: 1120, height: 740)
        .windowStyle(.titleBar)
        .commands {
            CommandGroup(replacing: .newItem) {
                Button("New Temporary Chat") {
                    openWindow(id: "main")
                    NSApp.activate(ignoringOtherApps: true)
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
                    openWindow(id: "main")
                    NSApp.activate(ignoringOtherApps: true)
                    appState.showingSettingsSheet = true
                }
                .keyboardShortcut(",", modifiers: .command)
            }
        }
    }
}

/// Ensures the backing NSWindow enforces the exact minimum content size so SwiftUI never clips top/bottom views.
private struct WindowMinSizeConfigurator: NSViewRepresentable {
    let minSize: NSSize

    func makeNSView(context: Context) -> NSView {
        let view = NSView()
        DispatchQueue.main.async {
            apply(to: view.window)
        }
        return view
    }

    func updateNSView(_ nsView: NSView, context: Context) {
        DispatchQueue.main.async {
            apply(to: nsView.window)
        }
    }

    private func apply(to window: NSWindow?) {
        guard let window else { return }
        if window.contentMinSize != minSize {
            window.contentMinSize = minSize
        }
    }
}
