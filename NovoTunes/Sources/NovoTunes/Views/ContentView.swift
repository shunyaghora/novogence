import NovoTunesCore
import SwiftUI

struct ContentView: View {
    @Bindable var library: LibraryViewModel
    @State private var showingSourcesSheet = false
    @State private var showingAddSourceSheet = false
    @State private var addSourceInitialType: SourceType = .smb

    var body: some View {
        VStack(spacing: 0) {
            NavigationSplitView {
                SidebarView(
                    library: library,
                    onManageSources: { showingSourcesSheet = true },
                    onAddRemoteSource: {
                        addSourceInitialType = .smb
                        showingAddSourceSheet = true
                    }
                )
                .navigationSplitViewColumnWidth(min: 230, ideal: 270, max: 380)
            } detail: {
                TrackListView(
                    library: library,
                    onAddRemoteSource: { type in
                        addSourceInitialType = type
                        showingAddSourceSheet = true
                    },
                    onManageSources: { showingSourcesSheet = true }
                )
            }

            if let error = library.player.lastPlaybackError {
                HStack(spacing: 8) {
                    Image(systemName: "exclamationmark.triangle.fill")
                        .foregroundStyle(.yellow)
                    Text(error)
                        .font(.caption)
                        .lineLimit(2)
                    Spacer()
                    Button("Dismiss") {
                        library.player.lastPlaybackError = nil
                    }
                    .buttonStyle(.borderless)
                    .font(.caption)
                }
                .padding(.horizontal, 14)
                .padding(.vertical, 6)
                .background(Color.red.opacity(0.14))
            }

            Divider()

            PlayerBarView(player: library.player)
        }
        .sheet(isPresented: $showingSourcesSheet) {
            VStack(spacing: 0) {
                HStack {
                    Text("Configured Music Folders")
                        .font(.headline)
                    Spacer()
                    Button("Done") {
                        showingSourcesSheet = false
                    }
                    .keyboardShortcut(.cancelAction)
                }
                .padding()
                Divider()
                SettingsView(library: library)
            }
            .frame(width: 680, height: 500)
        }
        .sheet(isPresented: $showingAddSourceSheet) {
            SourceEditorSheet(
                existingSource: nil,
                initialType: addSourceInitialType,
                onSave: { source, password in
                    library.addSource(source, password: password)
                }
            )
        }
    }
}
