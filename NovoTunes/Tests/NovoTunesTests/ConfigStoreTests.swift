import Foundation
import Testing
@testable import NovoTunesCore

@Suite("ConfigStore Tests")
struct ConfigStoreTests {
    @Test("Loads defaults when config file does not exist")
    func loadsDefaultsWhenMissing() {
        let tempURL = FileManager.default.temporaryDirectory
            .appendingPathComponent("novotunes-test-\(UUID().uuidString)")
            .appendingPathComponent("config.json")
        let store = ConfigStore(configURL: tempURL)
        let config = store.load()

        #expect(config.sources.isEmpty)
        #expect(config.includeSubfoldersByDefault == true)
        #expect(config.shuffleEnabled == false)
        #expect(config.repeatMode == .off)
        #expect(config.volume == 0.85)
    }

    @Test("Round-trips all source types and preferences")
    func roundTripsConfig() throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("novotunes-test-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let store = ConfigStore(configURL: tempDir.appendingPathComponent("config.json"))
        let sources = [
            MusicSource(name: "Local", type: .local, location: "/Users/test/Music", recursive: true),
            MusicSource(name: "NAS", type: .smb, location: "smb://nas.local/Music", recursive: true, username: "alice"),
            MusicSource(name: "Box", type: .sftp, location: "sftp://bob@box.local/srv/music", recursive: false, username: "bob", sshPort: 2222, sshIdentityFile: "~/.ssh/id_ed25519"),
            MusicSource(name: "Cloud", type: .webdav, location: "https://dav.example.com/music/", recursive: true, username: "carol")
        ]
        let playbackState = LastPlaybackState(
            trackID: "\(sources[0].id.uuidString)::Rock/01 Song.flac",
            timestamp: 142.75,
            selectedFolderNodeID: "\(sources[0].id.uuidString)::Rock",
            queueTrackIDs: [
                "\(sources[0].id.uuidString)::Rock/01 Song.flac",
                "\(sources[0].id.uuidString)::Rock/02 Song.flac"
            ]
        )
        let original = AppConfig(
            sources: sources,
            includeSubfoldersByDefault: false,
            shuffleEnabled: true,
            repeatMode: .all,
            volume: 0.6,
            remoteCacheMaxMB: 1024,
            lastPlaybackState: playbackState
        )

        try store.save(original)
        let reloaded = store.load()

        #expect(reloaded == original)
        #expect(reloaded.lastPlaybackState?.trackID == playbackState.trackID)
        #expect(reloaded.lastPlaybackState?.timestamp == 142.75)
        #expect(reloaded.lastPlaybackState?.queueTrackIDs?.count == 2)
    }

    @Test("Decodes legacy config JSON without lastPlaybackState")
    func decodesLegacyConfig() throws {
        let legacyJSON = """
        {
          "includeSubfoldersByDefault": true,
          "remoteCacheMaxMB": 512,
          "repeatMode": "off",
          "shuffleEnabled": false,
          "sources": [],
          "volume": 0.85
        }
        """
        let decoded = try JSONDecoder().decode(AppConfig.self, from: Data(legacyJSON.utf8))
        #expect(decoded.lastPlaybackState == nil)
        #expect(decoded.volume == 0.85)
    }

    @Test("Clamps invalid or negative playback timestamps to zero")
    func clampsInvalidTimestamps() {
        let negative = LastPlaybackState(trackID: "t1", timestamp: -12.5)
        #expect(negative.timestamp == 0)

        let nan = LastPlaybackState(trackID: "t2", timestamp: .nan)
        #expect(nan.timestamp == 0)
    }
}
