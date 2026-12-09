import AppKit
import AVFoundation
import Foundation
import MediaPlayer
import NovoTunesCore
import Observation

@MainActor
@Observable
final class AudioPlayerEngine {
    var queue: PlaybackQueue
    var isPlaying: Bool = false
    var isLoadingTrack: Bool = false
    var currentTime: TimeInterval = 0
    var duration: TimeInterval = 0
    var volume: Double {
        didSet {
            let clamped = min(max(volume, 0), 1)
            if clamped != volume { volume = clamped }
            player.volume = isMuted ? 0 : Float(clamped)
            onPlaybackPreferencesChanged?()
        }
    }
    var isMuted: Bool = false {
        didSet {
            player.volume = isMuted ? 0 : Float(volume)
        }
    }
    var currentArtwork: NSImage?
    var lastPlaybackError: String?

    var onTrackMetadataUpdated: ((Track) -> Void)?
    var onPlaybackPreferencesChanged: (() -> Void)?
    var onPlaybackStateChanged: (() -> Void)?

    private let player = AVPlayer()
    private var timeObserverToken: Any?
    private var endObserver: NSObjectProtocol?
    private var statusObservation: NSKeyValueObservation?
    private var loadTask: Task<Void, Never>?
    private var prefetchTask: Task<Void, Never>?
    private var pendingInitialSeekTime: TimeInterval?
    private var shouldPlayAfterPendingSeek: Bool = false
    private var lastPeriodicSaveDate: Date = .distantPast

    private let sftpService: SFTPService
    private let webDAVService: WebDAVService
    private let metadataExtractor: MetadataExtractor
    private var sourceLookup: (UUID) -> MusicSource?

    var currentTrack: Track? {
        queue.currentTrack
    }

    var currentPlaybackTimestamp: TimeInterval {
        if let pending = pendingInitialSeekTime {
            return max(0, pending)
        }
        if player.currentItem != nil {
            let live = CMTimeGetSeconds(player.currentTime())
            if live.isFinite && live >= 0 {
                return live
            }
        }
        return max(0, currentTime)
    }

    init(
        sftpService: SFTPService,
        webDAVService: WebDAVService,
        metadataExtractor: MetadataExtractor,
        initialShuffle: Bool = false,
        initialRepeat: RepeatMode = .off,
        initialVolume: Double = 0.85,
        sourceLookup: @escaping (UUID) -> MusicSource?
    ) {
        self.sftpService = sftpService
        self.webDAVService = webDAVService
        self.metadataExtractor = metadataExtractor
        self.queue = PlaybackQueue(shuffleEnabled: initialShuffle, repeatMode: initialRepeat)
        self.volume = initialVolume
        self.sourceLookup = sourceLookup
        self.player.volume = Float(initialVolume)

        setupTimeObserver()
        setupRemoteCommandCenter()
    }

    func play(tracks: [Track], startingAt trackID: String? = nil) {
        queue.setQueue(tracks: tracks, startingAt: trackID)
        if let track = queue.currentTrack {
            startLoading(track, initialTime: 0, autoPlay: true)
        }
    }

    /// Restores a previously saved queue, track, and playback timestamp without starting audio unexpectedly.
    func restore(tracks: [Track], trackID: String, timestamp: TimeInterval) {
        queue.setQueue(tracks: tracks, startingAt: trackID)
        if let track = queue.currentTrack {
            startLoading(track, initialTime: max(0, timestamp), autoPlay: false)
        }
    }

    func jumpToQueueTrack(id: String) {
        if let track = queue.jumpTo(trackID: id) {
            startLoading(track, initialTime: 0, autoPlay: true)
        }
    }

    func togglePlayPause() {
        guard currentTrack != nil else { return }
        if isPlaying {
            pause()
        } else {
            resume()
        }
    }

    func pause() {
        shouldPlayAfterPendingSeek = false
        player.pause()
        isPlaying = false
        updateNowPlayingInfo()
        onPlaybackStateChanged?()
    }

    func resume() {
        guard currentTrack != nil else { return }
        if let targetSeek = pendingInitialSeekTime {
            if player.currentItem?.status == .readyToPlay {
                let clamped = duration > 0 ? min(max(targetSeek, 0), max(duration - 0.5, 0)) : max(targetSeek, 0)
                let cmTime = CMTime(seconds: clamped, preferredTimescale: 600)
                pendingInitialSeekTime = nil
                shouldPlayAfterPendingSeek = false
                currentTime = clamped
                player.seek(to: cmTime, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
                    Task { @MainActor [weak self] in
                        guard let self else { return }
                        self.player.play()
                        self.isPlaying = true
                        self.updateNowPlayingInfo()
                        self.onPlaybackStateChanged?()
                    }
                }
            } else {
                shouldPlayAfterPendingSeek = true
                isPlaying = true
            }
            return
        }
        player.play()
        isPlaying = true
        updateNowPlayingInfo()
        onPlaybackStateChanged?()
    }

    func stop() {
        loadTask?.cancel()
        prefetchTask?.cancel()
        pendingInitialSeekTime = nil
        shouldPlayAfterPendingSeek = false
        player.pause()
        player.replaceCurrentItem(with: nil)
        isPlaying = false
        isLoadingTrack = false
        currentTime = 0
        duration = 0
        currentArtwork = nil
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
    }

    func nextTrack(automatic: Bool = false) {
        if automatic && queue.repeatMode == .one, queue.currentTrack != nil {
            seek(to: 0)
            player.play()
            isPlaying = true
            updateNowPlayingInfo()
            return
        }

        if let next = queue.advanceNext(automatic: automatic) {
            startLoading(next, initialTime: 0, autoPlay: true)
        } else {
            isPlaying = false
            currentTime = 0
            updateNowPlayingInfo()
            onPlaybackStateChanged?()
        }
    }

    func previousTrack() {
        // Restart current track if more than 3 seconds in
        if currentTime > 3.0 {
            seek(to: 0)
            return
        }
        if let prev = queue.movePrevious() {
            startLoading(prev, initialTime: 0, autoPlay: true)
        }
    }

    func seek(to time: TimeInterval) {
        let clamped = min(max(time, 0), max(duration, 0))
        pendingInitialSeekTime = nil
        let cmTime = CMTime(seconds: clamped, preferredTimescale: 600)
        currentTime = clamped
        player.seek(to: cmTime, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.updateNowPlayingInfo()
                self?.onPlaybackStateChanged?()
            }
        }
    }

    func toggleShuffle() {
        queue.setShuffle(!queue.shuffleEnabled)
        onPlaybackPreferencesChanged?()
        schedulePrefetchForNextTrack()
    }

    func cycleRepeatMode() {
        queue.cycleRepeatMode()
        onPlaybackPreferencesChanged?()
        schedulePrefetchForNextTrack()
    }

    func enqueueNext(_ track: Track) {
        let wasEmpty = queue.currentTrack == nil
        queue.enqueueNext(track)
        if wasEmpty, let current = queue.currentTrack {
            startLoading(current, initialTime: 0, autoPlay: true)
        }
    }

    func appendToQueue(_ track: Track) {
        let wasEmpty = queue.currentTrack == nil
        queue.append(track)
        if wasEmpty, let current = queue.currentTrack {
            startLoading(current, initialTime: 0, autoPlay: true)
        }
    }

    private func startLoading(_ track: Track, initialTime: TimeInterval, autoPlay: Bool) {
        loadTask?.cancel()
        lastPlaybackError = nil
        isLoadingTrack = true
        let clampedInitial = max(0, initialTime.isFinite ? initialTime : 0)
        pendingInitialSeekTime = clampedInitial > 0 ? clampedInitial : nil
        shouldPlayAfterPendingSeek = false
        currentTime = clampedInitial
        duration = track.duration ?? 0
        currentArtwork = nil

        if let folderArt = track.folderArtworkURL, folderArt.isFileURL {
            currentArtwork = NSImage(contentsOf: folderArt)
        }

        loadTask = Task { [weak self] in
            guard let self else { return }
            do {
                let (assetURL, headers) = try await self.resolvePlayableAsset(for: track)
                guard !Task.isCancelled else { return }

                let options: [String: Any] = headers.isEmpty
                    ? [:]
                    : ["AVURLAssetHTTPHeaderFieldsKey": headers]
                let asset = AVURLAsset(url: assetURL, options: options)
                let item = AVPlayerItem(asset: asset)

                self.replacePlayerItem(item)
                self.player.volume = self.isMuted ? 0 : Float(self.volume)
                if autoPlay {
                    self.player.play()
                    self.isPlaying = true
                } else {
                    self.player.pause()
                    self.isPlaying = false
                }
                self.isLoadingTrack = false
                self.lastPeriodicSaveDate = Date()
                if autoPlay {
                    self.onPlaybackStateChanged?()
                }

                // Load rich metadata & artwork asynchronously
                let meta = await self.metadataExtractor.metadata(for: track, assetURL: assetURL, httpHeaders: headers)
                guard !Task.isCancelled else { return }

                var enriched = track
                if let title = meta.title { enriched.title = title }
                if let artist = meta.artist { enriched.artist = artist }
                if let album = meta.album { enriched.album = album }
                if let num = meta.trackNumber { enriched.trackNumber = num }
                if let dur = meta.duration {
                    enriched.duration = dur
                    self.duration = dur
                    if self.currentTime > dur {
                        self.currentTime = max(0, dur - 0.5)
                    }
                }

                self.queue.updateTrack(enriched)
                self.onTrackMetadataUpdated?(enriched)

                if let artData = meta.artworkData, let img = NSImage(data: artData) {
                    self.currentArtwork = img
                } else if let remoteArt = track.folderArtworkURL, !remoteArt.isFileURL {
                    await self.loadRemoteArtwork(url: remoteArt, headers: headers)
                }

                self.updateNowPlayingInfo()
                self.schedulePrefetchForNextTrack()
            } catch {
                guard !Task.isCancelled else { return }
                self.isLoadingTrack = false
                self.isPlaying = false
                self.pendingInitialSeekTime = nil
                self.lastPlaybackError = "Could not play \"\(track.title)\": \(error.localizedDescription)"
            }
        }
    }

    private func resolvePlayableAsset(for track: Track) async throws -> (URL, [String: String]) {
        switch track.location {
        case .local(let url):
            return (url, [:])
        case .sftp(let sourceID, let remotePath):
            guard let source = sourceLookup(sourceID) else {
                throw SFTPError.commandFailed("Configured SFTP source no longer exists.")
            }
            let cachedURL = try await sftpService.ensureLocalCachedFile(source: source, remotePath: remotePath)
            return (cachedURL, [:])
        case .webdav(let sourceID, let remoteURL):
            guard let source = sourceLookup(sourceID) else {
                throw WebDAVError.invalidURL(remoteURL.absoluteString)
            }
            let password = KeychainHelper.loadPassword(for: source.id)
            let headers = WebDAVService.authorizationHeaders(username: source.username, password: password)
            // Stream directly over HTTP/HTTPS with auth headers; AVURLAsset supports range requests natively.
            // For FLAC or servers without smooth streaming, cache automatically if desired; direct streaming starts immediately.
            return (remoteURL, headers)
        }
    }

    private func loadRemoteArtwork(url: URL, headers: [String: String]) async {
        var req = URLRequest(url: url)
        for (k, v) in headers { req.setValue(v, forHTTPHeaderField: k) }
        if let (data, _) = try? await URLSession.shared.data(for: req),
           let image = NSImage(data: data) {
            self.currentArtwork = image
        }
    }

    private func schedulePrefetchForNextTrack() {
        prefetchTask?.cancel()
        guard let next = queue.nextPrefetchTrack else { return }
        switch next.location {
        case .sftp(let sourceID, let remotePath):
            guard let source = sourceLookup(sourceID) else { return }
            prefetchTask = Task.detached(priority: .utility) { [sftpService] in
                _ = try? await sftpService.ensureLocalCachedFile(source: source, remotePath: remotePath)
            }
        case .local, .webdav:
            break
        }
    }

    private func replacePlayerItem(_ item: AVPlayerItem) {
        if let endObserver {
            NotificationCenter.default.removeObserver(endObserver)
            self.endObserver = nil
        }
        statusObservation?.invalidate()
        statusObservation = nil

        player.replaceCurrentItem(with: item)

        endObserver = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime,
            object: item,
            queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.nextTrack(automatic: true)
            }
        }

        statusObservation = item.observe(\.status, options: [.new]) { [weak self] observedItem, _ in
            Task { @MainActor [weak self] in
                guard let self else { return }
                switch observedItem.status {
                case .readyToPlay:
                    let dur = CMTimeGetSeconds(observedItem.duration)
                    if dur.isFinite && dur > 0 {
                        self.duration = dur
                    }
                    if let targetSeek = self.pendingInitialSeekTime {
                        let clamped = self.duration > 0
                            ? min(max(targetSeek, 0), max(self.duration - 0.5, 0))
                            : max(targetSeek, 0)
                        let cmTime = CMTime(seconds: clamped, preferredTimescale: 600)
                        self.currentTime = clamped
                        self.player.seek(to: cmTime, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
                            Task { @MainActor [weak self] in
                                guard let self else { return }
                                self.pendingInitialSeekTime = nil
                                self.currentTime = clamped
                                if self.shouldPlayAfterPendingSeek {
                                    self.shouldPlayAfterPendingSeek = false
                                    self.player.play()
                                    self.isPlaying = true
                                }
                                self.updateNowPlayingInfo()
                            }
                        }
                    } else {
                        self.updateNowPlayingInfo()
                    }
                case .failed:
                    self.isPlaying = false
                    self.isLoadingTrack = false
                    self.pendingInitialSeekTime = nil
                    let msg = observedItem.error?.localizedDescription ?? "Unknown playback error"
                    self.lastPlaybackError = "Playback failed: \(msg)"
                default:
                    break
                }
            }
        }
    }

    private func setupTimeObserver() {
        let interval = CMTime(seconds: 0.25, preferredTimescale: 600)
        timeObserverToken = player.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self] time in
            Task { @MainActor [weak self] in
                guard let self else { return }
                if self.pendingInitialSeekTime == nil {
                    let secs = CMTimeGetSeconds(time)
                    if secs.isFinite && secs >= 0 {
                        self.currentTime = secs
                    }
                }
                if let item = self.player.currentItem {
                    let dur = CMTimeGetSeconds(item.duration)
                    if dur.isFinite && dur > 0 && abs(dur - self.duration) > 0.5 {
                        self.duration = dur
                    }
                }
                if self.isPlaying && Date().timeIntervalSince(self.lastPeriodicSaveDate) >= 5.0 {
                    self.lastPeriodicSaveDate = Date()
                    self.onPlaybackStateChanged?()
                }
            }
        }
    }

    private func setupRemoteCommandCenter() {
        let center = MPRemoteCommandCenter.shared()

        center.playCommand.isEnabled = true
        center.playCommand.addTarget { [weak self] _ in
            Task { @MainActor [weak self] in self?.resume() }
            return .success
        }

        center.pauseCommand.isEnabled = true
        center.pauseCommand.addTarget { [weak self] _ in
            Task { @MainActor [weak self] in self?.pause() }
            return .success
        }

        center.togglePlayPauseCommand.isEnabled = true
        center.togglePlayPauseCommand.addTarget { [weak self] _ in
            Task { @MainActor [weak self] in self?.togglePlayPause() }
            return .success
        }

        center.nextTrackCommand.isEnabled = true
        center.nextTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor [weak self] in self?.nextTrack(automatic: false) }
            return .success
        }

        center.previousTrackCommand.isEnabled = true
        center.previousTrackCommand.addTarget { [weak self] _ in
            Task { @MainActor [weak self] in self?.previousTrack() }
            return .success
        }

        center.changePlaybackPositionCommand.isEnabled = true
        center.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let posEvent = event as? MPChangePlaybackPositionCommandEvent else {
                return .commandFailed
            }
            Task { @MainActor [weak self] in
                self?.seek(to: posEvent.positionTime)
            }
            return .success
        }
    }

    private func updateNowPlayingInfo() {
        guard let track = currentTrack else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }

        var info: [String: Any] = [
            MPMediaItemPropertyTitle: track.title,
            MPMediaItemPropertyArtist: track.artist.isEmpty ? track.sourceName : track.artist,
            MPMediaItemPropertyAlbumTitle: track.album,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: currentTime,
            MPNowPlayingInfoPropertyPlaybackRate: isPlaying ? 1.0 : 0.0
        ]

        if duration > 0 {
            info[MPMediaItemPropertyPlaybackDuration] = duration
        }

        if let artworkImage = currentArtwork {
            let artwork = MPMediaItemArtwork(boundsSize: artworkImage.size) { _ in artworkImage }
            info[MPMediaItemPropertyArtwork] = artwork
        }

        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }
}
