import NovoTunesCore
import SwiftUI

struct SidebarView: View {
    @Bindable var library: LibraryViewModel
    let onManageSources: () -> Void
    let onAddRemoteSource: () -> Void

    var body: some View {
        VStack(spacing: 0) {
            List(selection: $library.selection) {
                Section("Library") {
                    HStack {
                        Label("All Music", systemImage: "music.note.list")
                        Spacer()
                        Text("\(library.allTracks.count)")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .monospacedDigit()
                    }
                    .tag(SidebarSelection.allTracks)
                }

                Section("Music Folders") {
                    if library.enabledSources.isEmpty {
                        Text("No folders configured")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .padding(.vertical, 4)
                    } else {
                        ForEach(library.enabledSources) { source in
                            SourceSidebarGroup(source: source, library: library)
                        }
                    }
                }
            }
            .listStyle(.sidebar)

            Divider()

            HStack(spacing: 8) {
                Menu {
                    Button {
                        library.quickAddLocalFolder()
                    } label: {
                        Label("Add Local Folder…", systemImage: "folder.badge.plus")
                    }

                    Button {
                        onAddRemoteSource()
                    } label: {
                        Label("Add Remote Folder (SMB / SFTP / WebDAV)…", systemImage: "network")
                    }

                    Divider()

                    Button {
                        onManageSources()
                    } label: {
                        Label("Configure All Sources…", systemImage: "slider.horizontal.3")
                    }
                } label: {
                    Label("Add Folder", systemImage: "plus")
                        .font(.caption)
                }
                .menuStyle(.borderlessButton)
                .fixedSize()

                Spacer()

                Button {
                    Task { await library.rescanAllSources() }
                } label: {
                    Image(systemName: "arrow.clockwise")
                }
                .buttonStyle(.borderless)
                .help("Rescan all configured folders")
                .disabled(library.isScanningAny)

                Button {
                    onManageSources()
                } label: {
                    Image(systemName: "gearshape")
                }
                .buttonStyle(.borderless)
                .help("Configure music folders and preferences")
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 8)
            .background(.bar)
        }
    }
}

private struct SourceSidebarGroup: View {
    let source: MusicSource
    @Bindable var library: LibraryViewModel

    var body: some View {
        let state = library.syncStates[source.id] ?? .idle

        if let rootNode = library.sourceTrees[source.id] {
            FolderTreeBranch(
                node: rootNode,
                source: source,
                isSourceRoot: true,
                syncState: state,
                library: library
            )
        } else {
            HStack(spacing: 6) {
                Image(systemName: source.type.systemImage)
                    .foregroundStyle(.secondary)
                VStack(alignment: .leading, spacing: 2) {
                    Text(source.name)
                        .lineLimit(1)
                    statusSubtitle(state)
                }
                Spacer()
                if case .scanning = state {
                    ProgressView()
                        .controlSize(.small)
                }
            }
            .padding(.vertical, 2)
            .contextMenu {
                Button("Rescan Source") {
                    Task { await library.rescanSource(source) }
                }
            }
        }
    }

    @ViewBuilder
    private func statusSubtitle(_ state: SourceSyncState) -> some View {
        switch state {
        case .scanning:
            Text("Scanning…")
                .font(.caption2)
                .foregroundStyle(.secondary)
        case .error(let msg):
            Text(msg)
                .font(.caption2)
                .foregroundStyle(.red)
                .lineLimit(2)
        case .idle, .ready:
            Text(source.type.shortLabel)
                .font(.caption2)
                .foregroundStyle(.secondary)
        }
    }
}

private struct FolderTreeBranch: View {
    let node: FolderNode
    let source: MusicSource
    let isSourceRoot: Bool
    let syncState: SourceSyncState
    @Bindable var library: LibraryViewModel

    @State private var isExpanded: Bool = true

    var body: some View {
        if node.subfolders.isEmpty {
            rowLabel
                .tag(SidebarSelection.folder(nodeID: node.id))
                .contextMenu { folderContextMenu }
        } else {
            DisclosureGroup(isExpanded: $isExpanded) {
                ForEach(node.subfolders) { child in
                    FolderTreeBranch(
                        node: child,
                        source: source,
                        isSourceRoot: false,
                        syncState: .idle,
                        library: library
                    )
                }
            } label: {
                rowLabel
                    .tag(SidebarSelection.folder(nodeID: node.id))
                    .contextMenu { folderContextMenu }
            }
        }
    }

    private var rowLabel: some View {
        HStack(spacing: 6) {
            Image(systemName: isSourceRoot ? source.type.systemImage : "folder")
                .foregroundStyle(isSourceRoot ? Color.accentColor : Color.secondary)
                .frame(width: 16)

            Text(node.name)
                .lineLimit(1)
                .fontWeight(isSourceRoot ? .medium : .regular)

            Spacer(minLength: 4)

            if isSourceRoot, case .scanning = syncState {
                ProgressView()
                    .controlSize(.mini)
            } else if isSourceRoot, case .error(let message) = syncState {
                Image(systemName: "exclamationmark.triangle.fill")
                    .foregroundStyle(.orange)
                    .help(message)
            }

            if isSourceRoot && source.type != .local {
                Text(source.type.shortLabel)
                    .font(.system(size: 9, weight: .semibold))
                    .padding(.horizontal, 4)
                    .padding(.vertical, 1)
                    .background(Color.accentColor.opacity(0.14), in: Capsule())
                    .foregroundStyle(Color.accentColor)
            }

            Text("\(node.totalTrackCount)")
                .font(.caption2)
                .foregroundStyle(.secondary)
                .monospacedDigit()
        }
        .contentShape(Rectangle())
    }

    @ViewBuilder
    private var folderContextMenu: some View {
        Button("Play Folder (Include Subfolders)") {
            library.playFolderNode(node, recursive: true)
        }
        .disabled(node.totalTrackCount == 0)

        Button("Play This Folder Only") {
            library.playFolderNode(node, recursive: false)
        }
        .disabled(node.directTrackCount == 0)

        if isSourceRoot {
            Divider()
            Button("Rescan \(source.name)") {
                Task { await library.rescanSource(source) }
            }
        }
    }
}
