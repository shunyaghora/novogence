import AppKit
import Foundation
import NovoTunesCore
import Observation

enum SidebarSelection: Hashable {
    case allTracks
    case folder(nodeID: String)
}

enum SourceSyncState: Equatable {
    case idle
    case scanning
    case ready(trackCount: Int)
    case error(String)
}

enum TrackSortOption: String, CaseIterable, Identifiable {
    case filename = "File Order"
    case title = "Title"
    case artist = "Artist"
    case album = "Album"
    case duration = "Duration"

    var id: String { rawValue }
}

@MainActor
@Observable
final class LibraryViewModel {
    var config: AppConfig
    var sourceTrees: [UUID: FolderNode] = [:]
    var syncStates: [UUID: SourceSyncState] = [:]
    var selection: SidebarSelection? = .allTracks
    var includeSubfolders: Bool
    var searchQuery: String = ""
    var sortOption: TrackSortOption = .filename
    var sortAscending: Bool = true
    var isScanningAny: Bool = false
    var cacheSizeLabel: String = "0 MB"

    let configStore: ConfigStore
    let cacheManager: RemoteCacheManager
    let folderScanner = FolderScanner()
    let smbService = SMBMountService()
    let sftpService: SFTPService
    let webDAVService: WebDAVService
    let metadataExtractor = MetadataExtractor()
    var player: AudioPlayerEngine!

    private var metadataEnrichmentTasks: [UUID: Task<Void, Never>] = [:]
    private var pendingRestoreState: LastPlaybackState?
    private var lifecycleObservers: [NSObjectProtocol] = []

    init(configStore: ConfigStore = ConfigStore()) {
        self.configStore = configStore
        let loaded = configStore.load()
        self.config = loaded
        self.includeSubfolders = loaded.includeSubfoldersByDefault
        self.pendingRestoreState = loaded.lastPlaybackState
        if let savedFolderID = loaded.lastPlaybackState?.selectedFolderNodeID {
            self.selection = .folder(nodeID: savedFolderID)
        }

        let cache = RemoteCacheManager(maxMB: loaded.remoteCacheMaxMB)
        self.cacheManager = cache
        self.sftpService = SFTPService(cacheManager: cache)
        self.webDAVService = WebDAVService(cacheManager: cache)

        self.player = AudioPlayerEngine(
            sftpService: sftpService,
            webDAVService: webDAVService,
            metadataExtractor: metadataExtractor,
            initialShuffle: loaded.shuffleEnabled,
            initialRepeat: loaded.repeatMode,
            initialVolume: loaded.volume,
            sourceLookup: { [weak self] id in
                self?.config.sources.first(where: { $0.id == id })
            }
        )

        self.player.onTrackMetadataUpdated = { [weak self] updatedTrack in
            self?.applyTrackMetadataUpdate(updatedTrack)
        }
        self.player.onPlaybackPreferencesChanged = { [weak self] in
            self?.syncPlaybackPrefsToConfig()
        }
        self.player.onPlaybackStateChanged = { [weak self] in
            self?.persistLastPlaybackState()
        }

        let willTerminate = NotificationCenter.default.addObserver(
            forName: NSApplication.willTerminateNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.persistLastPlaybackState()
            }
        }
        let willResign = NotificationCenter.default.addObserver(
            forName: NSApplication.willResignActiveNotification,
            object: nil,
            queue: .main
        ) { [weak self] _ in
            MainActor.assumeIsolated {
                self?.persistLastPlaybackState()
            }
        }
        lifecycleObservers = [willTerminate, willResign]

        Task {
            await refreshCacheSizeLabel()
            await rescanAllSources()
        }
    }

    var enabledSources: [MusicSource] {
        config.sources.filter(\.isEnabled)
    }

    var allTracks: [Track] {
        enabledSources.flatMap { source in
            sourceTrees[source.id]?.allTracksRecursive ?? []
        }
    }

    var selectedFolderNode: FolderNode? {
        guard case .folder(let nodeID) = selection else { return nil }
        for tree in sourceTrees.values {
            if let found = tree.findNode(id: nodeID) {
                return found
            }
        }
        return nil
    }

    var currentHeaderTitle: String {
        switch selection {
        case .allTracks, .none:
            return "All Music"
        case .folder:
            return selectedFolderNode?.name ?? "Folder"
        }
    }

    var currentHeaderSubtitle: String {
        switch selection {
        case .allTracks, .none:
            let sourceCount = enabledSources.count
            return "\(sourceCount) configured \(sourceCount == 1 ? "source" : "sources")"
        case .folder:
            guard let node = selectedFolderNode else { return "" }
            let sourceName = config.sources.first(where: { $0.id == node.sourceID })?.name ?? ""
            if node.relativePath.isEmpty {
                return sourceName
            }
            return "\(sourceName) / \(node.relativePath)"
        }
    }

    var displayedTracks: [Track] {
        let base: [Track]
        switch selection {
        case .allTracks, .none:
            base = allTracks
        case .folder:
            if let node = selectedFolderNode {
                base = includeSubfolders ? node.allTracksRecursive : node.directTracks
            } else {
                base = []
            }
        }

        let trimmedQuery = searchQuery.trimmingCharacters(in: .whitespacesAndNewlines)
        let filtered: [Track]
        if trimmedQuery.isEmpty {
            filtered = base
        } else {
            filtered = base.filter { track in
                track.title.localizedCaseInsensitiveContains(trimmedQuery) ||
                track.artist.localizedCaseInsensitiveContains(trimmedQuery) ||
                track.album.localizedCaseInsensitiveContains(trimmedQuery) ||
                track.fileName.localizedCaseInsensitiveContains(trimmedQuery) ||
                track.relativeFolderPath.localizedCaseInsensitiveContains(trimmedQuery)
            }
        }

        return sortTracks(filtered)
    }

    private func sortTracks(_ tracks: [Track]) -> [Track] {
        let sorted = tracks.sorted { lhs, rhs in
            switch sortOption {
            case .filename:
                if lhs.relativeFolderPath != rhs.relativeFolderPath {
                    return lhs.relativeFolderPath.localizedStandardCompare(rhs.relativeFolderPath) == .orderedAscending
                }
                if let lNum = lhs.trackNumber, let rNum = rhs.trackNumber, lNum != rNum {
                    return lNum < rNum
                }
                return lhs.fileName.localizedStandardCompare(rhs.fileName) == .orderedAscending
            case .title:
                return lhs.title.localizedStandardCompare(rhs.title) == .orderedAscending
            case .artist:
                let cmp = lhs.artist.localizedStandardCompare(rhs.artist)
                if cmp != .orderedSame { return cmp == .orderedAscending }
                return lhs.title.localizedStandardCompare(rhs.title) == .orderedAscending
            case .album:
                let cmp = lhs.album.localizedStandardCompare(rhs.album)
                if cmp != .orderedSame { return cmp == .orderedAscending }
                return lhs.fileName.localizedStandardCompare(rhs.fileName) == .orderedAscending
            case .duration:
                return (lhs.duration ?? 0) < (rhs.duration ?? 0)
            }
        }
        return sortAscending ? sorted : sorted.reversed()
    }

    // MARK: - Source Management

    func addSource(_ source: MusicSource, password: String?) {
        config.sources.append(source)
        if let password, !password.isEmpty {
            KeychainHelper.savePassword(password, for: source.id)
        }
        saveConfig()
        Task {
            await rescanSource(source)
        }
    }

    func updateSource(_ source: MusicSource, newPassword: String?) {
        guard let idx = config.sources.firstIndex(where: { $0.id == source.id }) else { return }
        config.sources[idx] = source
        if let newPassword {
            if newPassword.isEmpty {
                KeychainHelper.deletePassword(for: source.id)
            } else {
                KeychainHelper.savePassword(newPassword, for: source.id)
            }
        }
        saveConfig()
        if source.isEnabled {
            Task { await rescanSource(source) }
        } else {
            sourceTrees.removeValue(forKey: source.id)
            syncStates[source.id] = .idle
        }
    }

    func removeSource(_ source: MusicSource) {
        metadataEnrichmentTasks[source.id]?.cancel()
        metadataEnrichmentTasks.removeValue(forKey: source.id)
        config.sources.removeAll { $0.id == source.id }
        sourceTrees.removeValue(forKey: source.id)
        syncStates.removeValue(forKey: source.id)
        KeychainHelper.deletePassword(for: source.id)
        saveConfig()
    }

    func quickAddLocalFolder() {
        let panel = NSOpenPanel()
        panel.canChooseFiles = false
        panel.canChooseDirectories = true
        panel.allowsMultipleSelection = true
        panel.prompt = "Add Music Folder"
        panel.message = "Select one or more local folders containing music files."

        if panel.runModal() == .OK {
            for url in panel.urls {
                let source = MusicSource(
                    name: url.lastPathComponent,
                    type: .local,
                    location: url.path,
                    recursive: true,
                    isEnabled: true
                )
                addSource(source, password: nil)
            }
        }
    }

    func rescanAllSources() async {
        isScanningAny = true
        await withTaskGroup(of: Void.self) { group in
            for source in enabledSources {
                group.addTask {
                    await self.rescanSource(source)
                }
            }
        }
        isScanningAny = false
        attemptRestoreLastPlaybackIfNeeded(allowPartialQueue: true)
    }

    func rescanSource(_ source: MusicSource) async {
        guard source.isEnabled else {
            sourceTrees.removeValue(forKey: source.id)
            syncStates[source.id] = .idle
            return
        }

        syncStates[source.id] = .scanning
        let password = KeychainHelper.loadPassword(for: source.id)

        do {
            let tree: FolderNode
            switch source.type {
            case .local:
                let scanner = self.folderScanner
                tree = try await Task.detached(priority: .userInitiated) {
                    try scanner.scan(source: source)
                }.value
            case .smb:
                let smb = self.smbService
                let scanner = self.folderScanner
                tree = try await Task.detached(priority: .userInitiated) {
                    let mountedURL = try smb.resolveLocalDirectory(for: source, password: password)
                    return try scanner.scan(source: source, rootURL: mountedURL)
                }.value
            case .sftp:
                tree = try await sftpService.scan(source: source)
            case .webdav:
                tree = try await webDAVService.scan(source: source, password: password)
            }

            sourceTrees[source.id] = tree
            syncStates[source.id] = .ready(trackCount: tree.totalTrackCount)

            attemptRestoreLastPlaybackIfNeeded(allowPartialQueue: !isScanningAny)

            // Kick off lightweight background metadata enrichment for local & mounted SMB tracks
            if source.type == .local || source.type == .smb {
                startBackgroundMetadataEnrichment(for: source.id, tracks: tree.allTracksRecursive)
            }
        } catch {
            syncStates[source.id] = .error(error.localizedDescription)
        }
    }

    private func startBackgroundMetadataEnrichment(for sourceID: UUID, tracks: [Track]) {
        metadataEnrichmentTasks[sourceID]?.cancel()
        let extractor = self.metadataExtractor
        metadataEnrichmentTasks[sourceID] = Task.detached(priority: .utility) { [weak self] in
            for track in tracks {
                guard !Task.isCancelled else { return }
                guard case .local(let url) = track.location else { continue }
                let meta = await extractor.metadata(for: track, assetURL: url)
                var updated = track
                var changed = false
                if let title = meta.title, title != updated.title {
                    updated.title = title
                    changed = true
                }
                if let artist = meta.artist, artist != updated.artist {
                    updated.artist = artist
                    changed = true
                }
                if let album = meta.album, album != updated.album {
                    updated.album = album
                    changed = true
                }
                if let num = meta.trackNumber, num != updated.trackNumber {
                    updated.trackNumber = num
                    changed = true
                }
                if let dur = meta.duration, dur != updated.duration {
                    updated.duration = dur
                    changed = true
                }
                if changed {
                    let finalTrack = updated
                    await MainActor.run { [weak self] in
                        self?.applyTrackMetadataUpdate(finalTrack)
                    }
                }
            }
        }
    }

    private func applyTrackMetadataUpdate(_ updated: Track) {
        guard var tree = sourceTrees[updated.sourceID] else { return }
        if replaceTrack(updated, in: &tree) {
            sourceTrees[updated.sourceID] = tree
        }
    }

    private func replaceTrack(_ updated: Track, in node: inout FolderNode) -> Bool {
        if let idx = node.directTracks.firstIndex(where: { $0.id == updated.id }) {
            node.directTracks[idx] = updated
            return true
        }
        for i in node.subfolders.indices {
            if replaceTrack(updated, in: &node.subfolders[i]) {
                return true
            }
        }
        return false
    }

    // MARK: - Playback Triggers

    func playTrack(_ track: Track) {
        pendingRestoreState = nil
        let list = displayedTracks
        if list.contains(where: { $0.id == track.id }) {
            player.play(tracks: list, startingAt: track.id)
        } else {
            player.play(tracks: [track], startingAt: track.id)
        }
    }

    func playCurrentSelection(shuffled: Bool = false) {
        pendingRestoreState = nil
        let list = displayedTracks
        guard !list.isEmpty else { return }
        if shuffled && !player.queue.shuffleEnabled {
            player.toggleShuffle()
        }
        player.play(tracks: list, startingAt: shuffled ? list.randomElement()?.id : list.first?.id)
    }

    func playFolderNode(_ node: FolderNode, recursive: Bool) {
        pendingRestoreState = nil
        let tracks = recursive ? node.allTracksRecursive : node.directTracks
        guard !tracks.isEmpty else { return }
        selection = .folder(nodeID: node.id)
        includeSubfolders = recursive
        player.play(tracks: tracks, startingAt: tracks.first?.id)
    }

    // MARK: - Session Persistence & Restoration

    func persistLastPlaybackState() {
        guard let current = player.currentTrack else {
            // If we haven't finished restoring yet, preserve the previously saved state.
            return
        }

        let selectedFolderID: String?
        if case .folder(let nodeID) = selection {
            selectedFolderID = nodeID
        } else {
            selectedFolderID = nil
        }

        let queueIDs = player.queue.orderedTracks.map(\.id)
        config.lastPlaybackState = LastPlaybackState(
            trackID: current.id,
            timestamp: player.currentPlaybackTimestamp,
            selectedFolderNodeID: selectedFolderID,
            queueTrackIDs: queueIDs.isEmpty ? nil : queueIDs
        )
        config.shuffleEnabled = player.queue.shuffleEnabled
        config.repeatMode = player.queue.repeatMode
        config.volume = player.volume
        config.includeSubfoldersByDefault = includeSubfolders
        try? configStore.save(config)
    }

    private func attemptRestoreLastPlaybackIfNeeded(allowPartialQueue: Bool) {
        guard let saved = pendingRestoreState, player.currentTrack == nil else { return }

        let allAvailable = allTracks
        let tracksByID = Dictionary(allAvailable.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        guard let savedTrack = tracksByID[saved.trackID] else { return }

        var restoredQueue: [Track] = []
        if let savedQueueIDs = saved.queueTrackIDs, !savedQueueIDs.isEmpty {
            let resolved = savedQueueIDs.compactMap { tracksByID[$0] }
            if !allowPartialQueue && resolved.count < savedQueueIDs.count {
                // Wait for remaining sources in the scan batch before locking in a partial queue.
                return
            }
            if resolved.contains(where: { $0.id == saved.trackID }) {
                restoredQueue = resolved
            }
        }

        if restoredQueue.isEmpty {
            if let folderID = saved.selectedFolderNodeID {
                selection = .folder(nodeID: folderID)
                if let node = selectedFolderNode {
                    let folderTracks = includeSubfolders ? node.allTracksRecursive : node.directTracks
                    if folderTracks.contains(where: { $0.id == saved.trackID }) {
                        restoredQueue = folderTracks
                    }
                }
            }
        }

        if restoredQueue.isEmpty {
            if let sourceTracks = sourceTrees[savedTrack.sourceID]?.allTracksRecursive,
               sourceTracks.contains(where: { $0.id == saved.trackID }) {
                restoredQueue = sourceTracks
            } else {
                restoredQueue = [savedTrack]
            }
        }

        if let folderID = saved.selectedFolderNodeID {
            let folderExists = sourceTrees.values.contains { $0.findNode(id: folderID) != nil }
            if folderExists {
                selection = .folder(nodeID: folderID)
            } else if allowPartialQueue {
                selection = .allTracks
            }
        }

        pendingRestoreState = nil
        player.restore(tracks: restoredQueue, trackID: saved.trackID, timestamp: saved.timestamp)
    }

    // MARK: - Config & Cache

    func saveConfig() {
        config.includeSubfoldersByDefault = includeSubfolders
        try? configStore.save(config)
    }

    func syncPlaybackPrefsToConfig() {
        config.shuffleEnabled = player.queue.shuffleEnabled
        config.repeatMode = player.queue.repeatMode
        config.volume = player.volume
        try? configStore.save(config)
    }

    func updateCacheLimit(maxMB: Int) {
        config.remoteCacheMaxMB = maxMB
        saveConfig()
        Task {
            await cacheManager.updateLimit(maxMB: maxMB)
            await cacheManager.pruneIfNeeded()
            await refreshCacheSizeLabel()
        }
    }

    func clearRemoteCache() {
        Task {
            try? await cacheManager.clearAll()
            await refreshCacheSizeLabel()
        }
    }

    func refreshCacheSizeLabel() async {
        let bytes = await cacheManager.currentCacheSizeBytes()
        let formatter = ByteCountFormatter()
        formatter.countStyle = .file
        cacheSizeLabel = formatter.string(fromByteCount: bytes)
    }

    func revealConfigFileInFinder() {
        if !FileManager.default.fileExists(atPath: configStore.configURL.path) {
            saveConfig()
        }
        NSWorkspace.shared.activateFileViewerSelecting([configStore.configURL])
    }
}
