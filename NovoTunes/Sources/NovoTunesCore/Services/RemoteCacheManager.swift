import CryptoKit
import Foundation

public actor RemoteCacheManager {
    public let cacheRootURL: URL
    public var maxBytes: Int64

    public init(cacheRootURL: URL? = nil, maxMB: Int = 512) {
        if let cacheRootURL {
            self.cacheRootURL = cacheRootURL
        } else {
            let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
                ?? URL(fileURLWithPath: NSTemporaryDirectory())
            self.cacheRootURL = caches
                .appendingPathComponent("NovoTunes", isDirectory: true)
                .appendingPathComponent("RemoteCache", isDirectory: true)
        }
        self.maxBytes = Int64(max(64, maxMB)) * 1024 * 1024
    }

    public func updateLimit(maxMB: Int) {
        self.maxBytes = Int64(max(64, maxMB)) * 1024 * 1024
    }

    public func cachedFileURL(sourceID: UUID, remoteKey: String, fileExtension: String) -> URL {
        let digest = SHA256.hash(data: Data(remoteKey.utf8))
        let hex = digest.map { String(format: "%02x", $0) }.joined()
        let ext = fileExtension.isEmpty ? "audio" : fileExtension.lowercased()
        let sourceDir = cacheRootURL.appendingPathComponent(sourceID.uuidString, isDirectory: true)
        try? FileManager.default.createDirectory(at: sourceDir, withIntermediateDirectories: true)
        return sourceDir.appendingPathComponent("\(hex).\(ext)")
    }

    public func existingCachedFile(sourceID: UUID, remoteKey: String, fileExtension: String) -> URL? {
        let url = cachedFileURL(sourceID: sourceID, remoteKey: remoteKey, fileExtension: fileExtension)
        guard FileManager.default.fileExists(atPath: url.path) else { return nil }
        // Touch modification date for LRU tracking
        try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: url.path)
        return url
    }

    public func pruneIfNeeded() {
        let fm = FileManager.default
        guard let enumerator = fm.enumerator(
            at: cacheRootURL,
            includingPropertiesForKeys: [.fileSizeKey, .contentModificationDateKey, .isRegularFileKey],
            options: [.skipsHiddenFiles]
        ) else { return }

        struct Entry {
            let url: URL
            let size: Int64
            let modified: Date
        }

        var entries: [Entry] = []
        var totalSize: Int64 = 0

        for case let fileURL as URL in enumerator {
            guard let values = try? fileURL.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey, .isRegularFileKey]),
                  values.isRegularFile == true else { continue }
            let size = Int64(values.fileSize ?? 0)
            let modified = values.contentModificationDate ?? .distantPast
            entries.append(Entry(url: fileURL, size: size, modified: modified))
            totalSize += size
        }

        guard totalSize > maxBytes else { return }

        entries.sort { $0.modified < $1.modified }
        for entry in entries {
            try? fm.removeItem(at: entry.url)
            totalSize -= entry.size
            if totalSize <= (maxBytes * 8) / 10 {
                break
            }
        }
    }

    public func currentCacheSizeBytes() -> Int64 {
        let fm = FileManager.default
        guard let enumerator = fm.enumerator(
            at: cacheRootURL,
            includingPropertiesForKeys: [.fileSizeKey, .isRegularFileKey],
            options: [.skipsHiddenFiles]
        ) else { return 0 }

        var total: Int64 = 0
        for case let fileURL as URL in enumerator {
            if let values = try? fileURL.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey]),
               values.isRegularFile == true {
                total += Int64(values.fileSize ?? 0)
            }
        }
        return total
    }

    public func clearAll() throws {
        let fm = FileManager.default
        if fm.fileExists(atPath: cacheRootURL.path) {
            try fm.removeItem(at: cacheRootURL)
        }
    }
}
