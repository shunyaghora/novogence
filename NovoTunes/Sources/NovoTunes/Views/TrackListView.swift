import AppKit
import NovoTunesCore
import SwiftUI

struct TrackListView: View {
    @Bindable var library: LibraryViewModel
    let onAddRemoteSource: (SourceType) -> Void
    let onManageSources: () -> Void

    @State private var selectedTrackID: String?

    var body: some View {
        VStack(spacing: 0) {
            headerBar
            Divider()

            if library.config.sources.isEmpty {
                emptyOnboardingView
            } else if library.displayedTracks.isEmpty {
                emptyFolderView
            } else {
                trackListContent
            }
        }
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                if case .folder = library.selection {
                    Toggle(isOn: Binding(
                        get: { library.includeSubfolders },
                        set: { newVal in
                            library.includeSubfolders = newVal
                            library.saveConfig()
                        }
                    )) {
                        Label("Subfolders", systemImage: "folder.badge.plus")
                    }
                    .toggleStyle(.button)
                    .help("Include tracks from nested subfolders recursively")
                }

                Menu {
                    Picker("Sort By", selection: $library.sortOption) {
                        ForEach(TrackSortOption.allCases) { option in
                            Text(option.rawValue).tag(option)
                        }
                    }
                    Divider()
                    Button(library.sortAscending ? "Ascending ✓" : "Ascending") {
                        library.sortAscending = true
                    }
                    Button(!library.sortAscending ? "Descending ✓" : "Descending") {
                        library.sortAscending = false
                    }
                } label: {
                    Label("Sort", systemImage: "arrow.up.arrow.down")
                }
                .help("Sort tracks")

                Button {
                    Task { await library.rescanAllSources() }
                } label: {
                    Label("Rescan", systemImage: "arrow.clockwise")
                }
                .disabled(library.isScanningAny)
                .help("Rescan configured folders")
            }
        }
        .searchable(text: $library.searchQuery, prompt: "Filter tracks, artists, albums, or folders")
    }

    private var headerBar: some View {
        HStack(alignment: .center, spacing: 12) {
            VStack(alignment: .leading, spacing: 3) {
                Text(library.currentHeaderTitle)
                    .font(.title2.bold())
                    .lineLimit(1)
                HStack(spacing: 6) {
                    Text(library.currentHeaderSubtitle)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                    Text("•")
                        .font(.caption)
                        .foregroundStyle(.tertiary)
                    let count = library.displayedTracks.count
                    Text("\(count) \(count == 1 ? "track" : "tracks")")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                }
            }

            Spacer()

            HStack(spacing: 8) {
                Button {
                    library.playCurrentSelection(shuffled: false)
                } label: {
                    Label("Play", systemImage: "play.fill")
                }
                .buttonStyle(.borderedProminent)
                .disabled(library.displayedTracks.isEmpty)

                Button {
                    library.playCurrentSelection(shuffled: true)
                } label: {
                    Label("Shuffle", systemImage: "shuffle")
                }
                .buttonStyle(.bordered)
                .disabled(library.displayedTracks.isEmpty)
            }
        }
        .padding(.horizontal, 18)
        .padding(.vertical, 12)
        .background(.background)
    }

    private var trackListContent: some View {
        let tracks = library.displayedTracks
        let activeTrackID = library.player.currentTrack?.id

        return ScrollViewReader { _ in
            List(selection: $selectedTrackID) {
                ForEach(Array(tracks.enumerated()), id: \.element.id) { index, track in
                    TrackRowView(
                        index: index + 1,
                        track: track,
                        isActive: track.id == activeTrackID,
                        isPlaying: track.id == activeTrackID && library.player.isPlaying,
                        showFolderPath: shouldShowFolderSubpath
                    )
                    .tag(track.id)
                    .contentShape(Rectangle())
                    .onTapGesture(count: 2) {
                        library.playTrack(track)
                    }
                    .contextMenu {
                        Button("Play Now") {
                            library.playTrack(track)
                        }
                        Button("Play Next") {
                            library.player.enqueueNext(track)
                        }
                        Button("Add to Queue") {
                            library.player.appendToQueue(track)
                        }
                        if case .local(let url) = track.location {
                            Divider()
                            Button("Reveal in Finder") {
                                NSWorkspace.shared.activateFileViewerSelecting([url])
                            }
                        }
                    }
                }
            }
            .listStyle(.inset(alternatesRowBackgrounds: true))
        }
    }

    private var shouldShowFolderSubpath: Bool {
        if case .allTracks = library.selection { return true }
        return library.includeSubfolders
    }

    private var emptyOnboardingView: some View {
        VStack(spacing: 18) {
            Spacer()

            if let appIcon = NSApp.applicationIconImage {
                Image(nsImage: appIcon)
                    .resizable()
                    .frame(width: 84, height: 84)
                    .shadow(radius: 6, y: 3)
            } else {
                Image(systemName: "music.note.house.fill")
                    .font(.system(size: 54))
                    .foregroundStyle(Color.accentColor)
            }

            VStack(spacing: 6) {
                Text("Welcome to NovoTunes")
                    .font(.title2.bold())
                Text("Add local or remote music folders to browse and play your collection recursively.")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .frame(maxWidth: 420)
            }

            HStack(spacing: 10) {
                Button {
                    library.quickAddLocalFolder()
                } label: {
                    Label("Add Local Folder", systemImage: "folder.badge.plus")
                }
                .buttonStyle(.borderedProminent)
                .controlSize(.large)

                Menu {
                    Button {
                        onAddRemoteSource(.smb)
                    } label: {
                        Label("Network Share (SMB / NFS / AFP)", systemImage: "externaldrive.connected.to.line.below")
                    }
                    Button {
                        onAddRemoteSource(.sftp)
                    } label: {
                        Label("Remote SSH / SFTP Server", systemImage: "terminal")
                    }
                    Button {
                        onAddRemoteSource(.webdav)
                    } label: {
                        Label("Remote WebDAV Server", systemImage: "globe")
                    }
                } label: {
                    Label("Add Remote Folder", systemImage: "network")
                }
                .controlSize(.large)
            }

            Spacer()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .padding()
    }

    private var emptyFolderView: some View {
        VStack(spacing: 12) {
            Spacer()
            Image(systemName: library.searchQuery.isEmpty ? "music.note" : "magnifyingglass")
                .font(.system(size: 38))
                .foregroundStyle(.tertiary)
            Text(library.searchQuery.isEmpty ? "No audio tracks in this folder" : "No matching tracks")
                .font(.headline)
            if library.searchQuery.isEmpty && !library.includeSubfolders {
                Text("Try enabling \"Subfolders\" in the toolbar to include nested folders.")
                    .font(.caption)
                    .foregroundStyle(.secondary)
                Button("Include Subfolders") {
                    library.includeSubfolders = true
                    library.saveConfig()
                }
                .buttonStyle(.bordered)
            } else if !library.searchQuery.isEmpty {
                Button("Clear Search") {
                    library.searchQuery = ""
                }
                .buttonStyle(.bordered)
            } else {
                Button("Configure Sources") {
                    onManageSources()
                }
                .buttonStyle(.bordered)
            }
            Spacer()
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

private struct TrackRowView: View {
    let index: Int
    let track: Track
    let isActive: Bool
    let isPlaying: Bool
    let showFolderPath: Bool

    var body: some View {
        HStack(spacing: 12) {
            Group {
                if isActive {
                    Image(systemName: isPlaying ? "speaker.wave.2.fill" : "pause.fill")
                        .foregroundStyle(Color.accentColor)
                        .font(.caption)
                } else {
                    Text("\(index)")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                }
            }
            .frame(width: 28, alignment: .trailing)

            VStack(alignment: .leading, spacing: 2) {
                Text(track.title)
                    .font(.body)
                    .fontWeight(isActive ? .semibold : .regular)
                    .foregroundStyle(isActive ? Color.accentColor : Color.primary)
                    .lineLimit(1)

                HStack(spacing: 6) {
                    if !track.artist.isEmpty {
                        Text(track.artist)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                    if !track.album.isEmpty && track.album != track.artist {
                        if !track.artist.isEmpty {
                            Text("•").font(.caption2).foregroundStyle(.tertiary)
                        }
                        Text(track.album)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                    if showFolderPath && !track.relativeFolderPath.isEmpty {
                        Text("•").font(.caption2).foregroundStyle(.tertiary)
                        Label(track.relativeFolderPath, systemImage: "folder")
                            .font(.caption2)
                            .foregroundStyle(.tertiary)
                            .lineLimit(1)
                    }
                }
            }

            Spacer(minLength: 8)

            if track.location.isRemote {
                Image(systemName: "network")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .help("Remote track")
            }

            Text(track.fileExtension)
                .font(.system(size: 10, weight: .medium, design: .monospaced))
                .padding(.horizontal, 5)
                .padding(.vertical, 2)
                .background(Color.secondary.opacity(0.12), in: RoundedRectangle(cornerRadius: 4))
                .foregroundStyle(.secondary)

            Text(track.formattedDuration)
                .font(.caption)
                .foregroundStyle(.secondary)
                .monospacedDigit()
                .frame(width: 48, alignment: .trailing)
        }
        .padding(.vertical, 3)
    }
}
