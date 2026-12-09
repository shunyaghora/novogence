import Foundation

public enum FolderScanError: LocalizedError, Sendable {
    case directoryNotFound(String)
    case notADirectory(String)
    case accessDenied(String)

    public var errorDescription: String? {
        switch self {
        case .directoryNotFound(let path):
            return "Folder does not exist: \(path)"
        case .notADirectory(let path):
            return "Path is not a folder: \(path)"
        case .accessDenied(let path):
            return "Permission denied while reading folder: \(path)"
        }
    }
}

public struct FolderScanner: Sendable {
    public init() {}

    /// Scans a local (or mounted network share) directory and returns its hierarchical `FolderNode`.
    public func scan(source: MusicSource, rootURL: URL? = nil) throws -> FolderNode {
        let targetURL: URL
        if let rootURL {
            targetURL = rootURL
        } else {
            let expanded = NSString(string: source.location).expandingTildeInPath
            targetURL = URL(fileURLWithPath: expanded, isDirectory: true)
        }

        var isDir: ObjCBool = false
        guard FileManager.default.fileExists(atPath: targetURL.path, isDirectory: &isDir) else {
            throw FolderScanError.directoryNotFound(targetURL.path)
        }
        guard isDir.boolValue else {
            throw FolderScanError.notADirectory(targetURL.path)
        }

        var tracks: [Track] = []
        var visitedCanonicalPaths: Set<String> = []

        try walkDirectory(
            currentURL: targetURL,
            relativeFolderPath: "",
            source: source,
            recursive: source.recursive,
            visitedCanonicalPaths: &visitedCanonicalPaths,
            tracks: &tracks
        )

        return FolderTreeBuilder.buildTree(source: source, tracks: tracks)
    }

    private func walkDirectory(
        currentURL: URL,
        relativeFolderPath: String,
        source: MusicSource,
        recursive: Bool,
        visitedCanonicalPaths: inout Set<String>,
        tracks: inout [Track]
    ) throws {
        let canonical = currentURL.resolvingSymlinksInPath().standardizedFileURL.path
        guard visitedCanonicalPaths.insert(canonical).inserted else {
            return
        }

        let keys: [URLResourceKey] = [
            .isDirectoryKey,
            .isRegularFileKey,
            .isSymbolicLinkKey,
            .fileSizeKey,
            .isHiddenKey
        ]

        let entries: [URL]
        do {
            entries = try FileManager.default.contentsOfDirectory(
                at: currentURL,
                includingPropertiesForKeys: keys,
                options: [.skipsPackageDescendants]
            )
        } catch {
            if relativeFolderPath.isEmpty {
                throw FolderScanError.accessDenied(currentURL.path)
            }
            return
        }

        var folderCoverURL: URL?
        var audioFiles: [(url: URL, name: String, size: Int64?)] = []
        var childDirs: [(url: URL, name: String)] = []

        for entry in entries {
            let name = entry.lastPathComponent
            let values = try? entry.resourceValues(forKeys: Set(keys))

            // Resolve symlinks to check whether target is a directory or file
            var isDir = values?.isDirectory ?? false
            if values?.isSymbolicLink == true {
                var targetIsDir: ObjCBool = false
                if FileManager.default.fileExists(atPath: entry.path, isDirectory: &targetIsDir) {
                    isDir = targetIsDir.boolValue
                }
            }

            if isDir {
                if !AudioFileSupport.shouldSkipDirectory(name) {
                    childDirs.append((entry, name))
                }
            } else {
                if AudioFileSupport.shouldSkipFile(name) { continue }
                if folderCoverURL == nil && AudioFileSupport.isCoverImage(name) {
                    folderCoverURL = entry
                } else if AudioFileSupport.isSupportedAudioFile(name) {
                    let size = values?.fileSize.map(Int64.init)
                    audioFiles.append((entry, name, size))
                }
            }
        }

        for item in audioFiles {
            let track = Track(
                sourceID: source.id,
                sourceName: source.name,
                relativeFolderPath: relativeFolderPath,
                fileName: item.name,
                location: .local(url: item.url),
                fileSize: item.size,
                folderArtworkURL: folderCoverURL
            )
            tracks.append(track)
        }

        guard recursive else { return }

        childDirs.sort { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
        for child in childDirs {
            let nextRel = relativeFolderPath.isEmpty ? child.name : "\(relativeFolderPath)/\(child.name)"
            try walkDirectory(
                currentURL: child.url,
                relativeFolderPath: nextRel,
                source: source,
                recursive: true,
                visitedCanonicalPaths: &visitedCanonicalPaths,
                tracks: &tracks
            )
        }
    }
}
