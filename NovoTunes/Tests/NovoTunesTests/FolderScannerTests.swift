import Foundation
import Testing
@testable import NovoTunesCore

@Suite("FolderScanner Tests")
struct FolderScannerTests {
    private func makeFixtureDirectory() throws -> URL {
        let root = FileManager.default.temporaryDirectory
            .appendingPathComponent("novotunes-scan-\(UUID().uuidString)", isDirectory: true)
        let fm = FileManager.default
        try fm.createDirectory(at: root, withIntermediateDirectories: true)

        // Root files
        try Data().write(to: root.appendingPathComponent("01 Intro.mp3"))
        try Data().write(to: root.appendingPathComponent("notes.txt"))
        try Data().write(to: root.appendingPathComponent(".hidden.mp3"))

        // Nested folders
        let rockDir = root.appendingPathComponent("Rock/Pink Floyd", isDirectory: true)
        try fm.createDirectory(at: rockDir, withIntermediateDirectories: true)
        try Data().write(to: rockDir.appendingPathComponent("01 Time.flac"))
        try Data().write(to: rockDir.appendingPathComponent("02 Money.m4a"))
        try Data([0xFF, 0xD8]).write(to: rockDir.appendingPathComponent("cover.jpg"))

        let jazzDir = root.appendingPathComponent("Jazz", isDirectory: true)
        try fm.createDirectory(at: jazzDir, withIntermediateDirectories: true)
        try Data().write(to: jazzDir.appendingPathComponent("Blue.wav"))

        // Ignored folder
        let eaDir = root.appendingPathComponent("@eaDir", isDirectory: true)
        try fm.createDirectory(at: eaDir, withIntermediateDirectories: true)
        try Data().write(to: eaDir.appendingPathComponent("ignored.mp3"))

        // Circular symlink back to root
        let cycleLink = jazzDir.appendingPathComponent("loop")
        try fm.createSymbolicLink(at: cycleLink, withDestinationURL: root)

        return root
    }

    @Test("Scans recursively, builds folder hierarchy, attaches artwork, and avoids symlink cycles")
    func scansRecursively() throws {
        let root = try makeFixtureDirectory()
        defer { try? FileManager.default.removeItem(at: root) }

        let source = MusicSource(name: "Library", type: .local, location: root.path, recursive: true)
        let tree = try FolderScanner().scan(source: source)

        #expect(tree.directTrackCount == 1)
        #expect(tree.totalTrackCount == 4)
        #expect(tree.subfolders.map(\.name) == ["Jazz", "Rock"])

        let rock = try #require(tree.subfolders.first(where: { $0.name == "Rock" }))
        let pinkFloyd = try #require(rock.subfolders.first(where: { $0.name == "Pink Floyd" }))
        #expect(pinkFloyd.directTrackCount == 2)
        #expect(pinkFloyd.directTracks.allSatisfy { $0.folderArtworkURL?.lastPathComponent == "cover.jpg" })
    }

    @Test("Non-recursive scan only returns direct tracks")
    func scansNonRecursively() throws {
        let root = try makeFixtureDirectory()
        defer { try? FileManager.default.removeItem(at: root) }

        let source = MusicSource(name: "TopOnly", type: .local, location: root.path, recursive: false)
        let tree = try FolderScanner().scan(source: source)

        #expect(tree.directTrackCount == 1)
        #expect(tree.totalTrackCount == 1)
        #expect(tree.subfolders.isEmpty)
        #expect(tree.directTracks.first?.fileName == "01 Intro.mp3")
    }
}
