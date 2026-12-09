import Foundation

public enum AudioFileSupport {
    public static let supportedExtensions: Set<String> = [
        "mp3", "m4a", "aac", "flac", "wav", "aiff", "aif", "alac", "caf", "m4b"
    ]

    public static let coverImageNames: Set<String> = [
        "cover.jpg", "cover.jpeg", "cover.png",
        "folder.jpg", "folder.jpeg", "folder.png",
        "front.jpg", "front.jpeg", "front.png",
        "album.jpg", "album.jpeg", "album.png",
        "artwork.jpg", "artwork.jpeg", "artwork.png"
    ]

    public static let ignoredDirectoryNames: Set<String> = [
        "@eaDir", "#recycle", "$RECYCLE.BIN", "System Volume Information", "__MACOSX"
    ]

    public static func isSupportedAudioFile(_ fileName: String) -> Bool {
        let ext = (fileName as NSString).pathExtension.lowercased()
        return !ext.isEmpty && supportedExtensions.contains(ext)
    }

    public static func isCoverImage(_ fileName: String) -> Bool {
        coverImageNames.contains(fileName.lowercased())
    }

    public static func shouldSkipDirectory(_ name: String) -> Bool {
        name.hasPrefix(".") || ignoredDirectoryNames.contains(name)
    }

    public static func shouldSkipFile(_ name: String) -> Bool {
        name.hasPrefix(".") || name.hasPrefix("._")
    }
}

public enum TrackLocation: Codable, Hashable, Sendable {
    case local(url: URL)
    case sftp(sourceID: UUID, remotePath: String)
    case webdav(sourceID: UUID, remoteURL: URL)

    public var isRemote: Bool {
        switch self {
        case .local: return false
        case .sftp, .webdav: return true
        }
    }
}

public struct Track: Identifiable, Hashable, Sendable {
    public let id: String
    public let sourceID: UUID
    public let sourceName: String
    public let relativeFolderPath: String
    public let fileName: String
    public let location: TrackLocation
    public var title: String
    public var artist: String
    public var album: String
    public var trackNumber: Int?
    public var duration: TimeInterval?
    public var fileSize: Int64?
    public var folderArtworkURL: URL?

    public init(
        id: String? = nil,
        sourceID: UUID,
        sourceName: String,
        relativeFolderPath: String,
        fileName: String,
        location: TrackLocation,
        title: String? = nil,
        artist: String? = nil,
        album: String? = nil,
        trackNumber: Int? = nil,
        duration: TimeInterval? = nil,
        fileSize: Int64? = nil,
        folderArtworkURL: URL? = nil
    ) {
        let normalizedFolder = relativeFolderPath
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let relativeFull = normalizedFolder.isEmpty ? fileName : "\(normalizedFolder)/\(fileName)"
        self.id = id ?? "\(sourceID.uuidString)::\(relativeFull)"
        self.sourceID = sourceID
        self.sourceName = sourceName
        self.relativeFolderPath = normalizedFolder
        self.fileName = fileName
        self.location = location

        let baseTitle = (fileName as NSString).deletingPathExtension
        self.title = (title?.isEmpty == false) ? title! : baseTitle

        let folderComponents = normalizedFolder.split(separator: "/").map(String.init)
        let defaultAlbum = folderComponents.last ?? sourceName
        let defaultArtist = folderComponents.count >= 2 ? folderComponents[folderComponents.count - 2] : ""
        self.artist = artist ?? defaultArtist
        self.album = album ?? defaultAlbum
        self.trackNumber = trackNumber
        self.duration = duration
        self.fileSize = fileSize
        self.folderArtworkURL = folderArtworkURL
    }

    public var fileExtension: String {
        (fileName as NSString).pathExtension.uppercased()
    }

    public var displaySubtitle: String {
        if !artist.isEmpty && !album.isEmpty {
            return "\(artist) — \(album)"
        } else if !artist.isEmpty {
            return artist
        } else if !album.isEmpty {
            return album
        } else {
            return relativeFolderPath.isEmpty ? sourceName : relativeFolderPath
        }
    }

    public var formattedDuration: String {
        guard let duration, duration.isFinite, duration >= 0 else { return "--:--" }
        return Self.formatTime(duration)
    }

    public static func formatTime(_ seconds: TimeInterval) -> String {
        guard seconds.isFinite, seconds >= 0 else { return "0:00" }
        let total = Int(seconds.rounded(.down))
        let hours = total / 3600
        let minutes = (total % 3600) / 60
        let secs = total % 60
        if hours > 0 {
            return String(format: "%d:%02d:%02d", hours, minutes, secs)
        }
        return String(format: "%d:%02d", minutes, secs)
    }
}
