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
        let original = AppConfig(
            sources: sources,
            includeSubfoldersByDefault: false,
            shuffleEnabled: true,
            repeatMode: .all,
            volume: 0.6,
            remoteCacheMaxMB: 1024
        )

        try store.save(original)
        let reloaded = store.load()

        #expect(reloaded == original)
    }
}
