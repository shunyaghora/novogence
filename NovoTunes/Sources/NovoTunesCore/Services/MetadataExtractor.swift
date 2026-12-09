import AVFoundation
import Foundation

public struct ExtractedMetadata: Sendable {
    public let title: String?
    public let artist: String?
    public let album: String?
    public let trackNumber: Int?
    public let duration: TimeInterval?
    public let artworkData: Data?

    public init(
        title: String? = nil,
        artist: String? = nil,
        album: String? = nil,
        trackNumber: Int? = nil,
        duration: TimeInterval? = nil,
        artworkData: Data? = nil
    ) {
        self.title = title
        self.artist = artist
        self.album = album
        self.trackNumber = trackNumber
        self.duration = duration
        self.artworkData = artworkData
    }
}

public actor MetadataExtractor {
    private var cache: [String: ExtractedMetadata] = [:]

    public init() {}

    public func metadata(for track: Track, assetURL: URL, httpHeaders: [String: String] = [:]) async -> ExtractedMetadata {
        if let cached = cache[track.id] {
            return cached
        }

        let options: [String: Any] = httpHeaders.isEmpty
            ? [:]
            : ["AVURLAssetHTTPHeaderFieldsKey": httpHeaders]
        let asset = AVURLAsset(url: assetURL, options: options)

        var title: String?
        var artist: String?
        var album: String?
        var trackNumber: Int?
        var artworkData: Data?
        var duration: TimeInterval?

        if let cmDuration = try? await asset.load(.duration) {
            let seconds = CMTimeGetSeconds(cmDuration)
            if seconds.isFinite && seconds > 0 {
                duration = seconds
            }
        }

        if let commonMetadata = try? await asset.load(.commonMetadata) {
            for item in commonMetadata {
                guard let key = item.commonKey else { continue }
                switch key {
                case .commonKeyTitle:
                    if let val = try? await item.load(.stringValue), !val.isEmpty {
                        title = val
                    }
                case .commonKeyArtist:
                    if let val = try? await item.load(.stringValue), !val.isEmpty {
                        artist = val
                    }
                case .commonKeyAlbumName:
                    if let val = try? await item.load(.stringValue), !val.isEmpty {
                        album = val
                    }
                case .commonKeyArtwork:
                    if artworkData == nil, let data = try? await item.load(.dataValue), !data.isEmpty {
                        artworkData = data
                    }
                default:
                    break
                }
            }
        }

        // Also check format-specific metadata for track number (ID3 / iTunes / Vorbis)
        if let formats = try? await asset.load(.availableMetadataFormats) {
            for format in formats {
                guard let items = try? await asset.loadMetadata(for: format) else { continue }
                for item in items {
                    if trackNumber == nil,
                       let identifier = item.identifier,
                       identifier == .id3MetadataTrackNumber ||
                       identifier == .iTunesMetadataTrackNumber ||
                       identifier.rawValue.lowercased().contains("trck") ||
                       identifier.rawValue.lowercased().contains("tracknumber") {
                        if let num = try? await item.load(.numberValue) {
                            trackNumber = num.intValue
                        } else if let str = try? await item.load(.stringValue) {
                            let firstPart = str.split(separator: "/").first.map(String.init) ?? str
                            trackNumber = Int(firstPart.trimmingCharacters(in: .whitespaces))
                        }
                    }
                }
            }
        }

        // Fallback to folder artwork image for local files
        if artworkData == nil, let coverURL = track.folderArtworkURL, coverURL.isFileURL {
            artworkData = try? Data(contentsOf: coverURL)
        }

        let extracted = ExtractedMetadata(
            title: title,
            artist: artist,
            album: album,
            trackNumber: trackNumber,
            duration: duration,
            artworkData: artworkData
        )
        cache[track.id] = extracted
        return extracted
    }

    public func clearCache() {
        cache.removeAll()
    }
}
