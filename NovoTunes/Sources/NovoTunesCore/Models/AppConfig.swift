import Foundation

public enum RepeatMode: String, Codable, CaseIterable, Sendable {
    case off
    case all
    case one

    public var next: RepeatMode {
        switch self {
        case .off: return .all
        case .all: return .one
        case .one: return .off
        }
    }

    public var systemImage: String {
        switch self {
        case .off: return "repeat"
        case .all: return "repeat"
        case .one: return "repeat.1"
        }
    }

    public var label: String {
        switch self {
        case .off: return "Repeat Off"
        case .all: return "Repeat All"
        case .one: return "Repeat One"
        }
    }
}

public struct LastPlaybackState: Codable, Equatable, Sendable {
    public var trackID: String
    public var timestamp: TimeInterval
    public var selectedFolderNodeID: String?
    public var queueTrackIDs: [String]?

    public init(
        trackID: String,
        timestamp: TimeInterval,
        selectedFolderNodeID: String? = nil,
        queueTrackIDs: [String]? = nil
    ) {
        self.trackID = trackID
        self.timestamp = max(0, timestamp.isFinite ? timestamp : 0)
        self.selectedFolderNodeID = selectedFolderNodeID
        self.queueTrackIDs = queueTrackIDs
    }
}

public struct AppConfig: Codable, Equatable, Sendable {
    public var sources: [MusicSource]
    public var includeSubfoldersByDefault: Bool
    public var shuffleEnabled: Bool
    public var repeatMode: RepeatMode
    public var volume: Double
    public var remoteCacheMaxMB: Int
    public var lastPlaybackState: LastPlaybackState?

    public init(
        sources: [MusicSource] = [],
        includeSubfoldersByDefault: Bool = true,
        shuffleEnabled: Bool = false,
        repeatMode: RepeatMode = .off,
        volume: Double = 0.85,
        remoteCacheMaxMB: Int = 512,
        lastPlaybackState: LastPlaybackState? = nil
    ) {
        self.sources = sources
        self.includeSubfoldersByDefault = includeSubfoldersByDefault
        self.shuffleEnabled = shuffleEnabled
        self.repeatMode = repeatMode
        self.volume = volume
        self.remoteCacheMaxMB = remoteCacheMaxMB
        self.lastPlaybackState = lastPlaybackState
    }

    private enum CodingKeys: String, CodingKey {
        case sources
        case includeSubfoldersByDefault
        case shuffleEnabled
        case repeatMode
        case volume
        case remoteCacheMaxMB
        case lastPlaybackState
    }

    public init(from decoder: Decoder) throws {
        let container = try decoder.container(keyedBy: CodingKeys.self)
        self.sources = try container.decodeIfPresent([MusicSource].self, forKey: .sources) ?? []
        self.includeSubfoldersByDefault = try container.decodeIfPresent(Bool.self, forKey: .includeSubfoldersByDefault) ?? true
        self.shuffleEnabled = try container.decodeIfPresent(Bool.self, forKey: .shuffleEnabled) ?? false
        self.repeatMode = try container.decodeIfPresent(RepeatMode.self, forKey: .repeatMode) ?? .off
        self.volume = try container.decodeIfPresent(Double.self, forKey: .volume) ?? 0.85
        self.remoteCacheMaxMB = try container.decodeIfPresent(Int.self, forKey: .remoteCacheMaxMB) ?? 512
        self.lastPlaybackState = try container.decodeIfPresent(LastPlaybackState.self, forKey: .lastPlaybackState)
    }
}

public struct ConfigStore: Sendable {
    public let configURL: URL

    public init(configURL: URL? = nil) {
        if let configURL {
            self.configURL = configURL
        } else if let envPath = ProcessInfo.processInfo.environment["NOVOTUNES_CONFIG"], !envPath.isEmpty {
            self.configURL = URL(fileURLWithPath: NSString(string: envPath).expandingTildeInPath)
        } else if let argPath = Self.configPathFromArguments() {
            self.configURL = URL(fileURLWithPath: NSString(string: argPath).expandingTildeInPath)
        } else {
            let appSupport = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
                ?? URL(fileURLWithPath: NSHomeDirectory()).appendingPathComponent("Library/Application Support")
            self.configURL = appSupport
                .appendingPathComponent("NovoTunes", isDirectory: true)
                .appendingPathComponent("config.json")
        }
    }

    private static func configPathFromArguments() -> String? {
        let args = ProcessInfo.processInfo.arguments
        if let idx = args.firstIndex(of: "--config"), idx + 1 < args.count {
            return args[idx + 1]
        }
        return nil
    }

    public func load() -> AppConfig {
        guard FileManager.default.fileExists(atPath: configURL.path) else {
            return AppConfig()
        }
        do {
            let data = try Data(contentsOf: configURL)
            let decoder = JSONDecoder()
            return try decoder.decode(AppConfig.self, from: data)
        } catch {
            return AppConfig()
        }
    }

    public func save(_ config: AppConfig) throws {
        let dir = configURL.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        let data = try encoder.encode(config)
        try data.write(to: configURL, options: .atomic)
    }
}
