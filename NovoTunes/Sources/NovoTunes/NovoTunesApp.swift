import AppKit
import NovoTunesCore
import SwiftUI

final class NovoTunesAppDelegate: NSObject, NSApplicationDelegate {
    var onWillTerminate: (() -> Void)?

    func applicationDidFinishLaunching(_ notification: Notification) {
        NSApp.setActivationPolicy(.regular)
        NSApp.activate(ignoringOtherApps: true)
    }

    func applicationShouldTerminateAfterLastWindowClosed(_ sender: NSApplication) -> Bool {
        true
    }

    func applicationWillTerminate(_ notification: Notification) {
        onWillTerminate?()
    }
}

@main
struct NovoTunesApp: App {
    @NSApplicationDelegateAdaptor(NovoTunesAppDelegate.self) private var appDelegate
    @State private var library = LibraryViewModel()

    var body: some Scene {
        WindowGroup("NovoTunes") {
            ContentView(library: library)
                .frame(minWidth: 900, minHeight: 600)
                .onAppear {
                    appDelegate.onWillTerminate = { [library] in
                        library.persistLastPlaybackState()
                    }
                }
        }
        .windowStyle(.titleBar)
        .defaultSize(width: 1120, height: 720)
        .commands {
            CommandGroup(after: .newItem) {
                Button("Add Local Folder…") {
                    library.quickAddLocalFolder()
                }
                .keyboardShortcut("o", modifiers: .command)

                Button("Rescan All Folders") {
                    Task { await library.rescanAllSources() }
                }
                .keyboardShortcut("r", modifiers: .command)

                Divider()

                Button("Reveal Config File in Finder") {
                    library.revealConfigFileInFinder()
                }
            }

            CommandMenu("Playback") {
                Button(library.player.isPlaying ? "Pause" : "Play") {
                    library.player.togglePlayPause()
                }
                .keyboardShortcut("p", modifiers: .command)

                Button("Next Track") {
                    library.player.nextTrack(automatic: false)
                }
                .keyboardShortcut(.rightArrow, modifiers: .command)

                Button("Previous Track") {
                    library.player.previousTrack()
                }
                .keyboardShortcut(.leftArrow, modifiers: .command)

                Divider()

                Button(library.player.queue.shuffleEnabled ? "Turn Shuffle Off" : "Turn Shuffle On") {
                    library.player.toggleShuffle()
                }
                .keyboardShortcut("s", modifiers: [.command, .shift])

                Button("Cycle Repeat Mode (\(library.player.queue.repeatMode.label))") {
                    library.player.cycleRepeatMode()
                }
                .keyboardShortcut("l", modifiers: .command)

                Divider()

                Button("Volume Up") {
                    library.player.volume = min(1.0, library.player.volume + 0.1)
                }
                .keyboardShortcut(.upArrow, modifiers: .command)

                Button("Volume Down") {
                    library.player.volume = max(0.0, library.player.volume - 0.1)
                }
                .keyboardShortcut(.downArrow, modifiers: .command)

                Button(library.player.isMuted ? "Unmute" : "Mute") {
                    library.player.isMuted.toggle()
                }
                .keyboardShortcut("m", modifiers: [.command, .shift])
            }
        }

        Settings {
            SettingsView(library: library)
        }
    }
}
