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

public struct AppConfig: Codable, Equatable, Sendable {
    public var sources: [MusicSource]
    public var includeSubfoldersByDefault: Bool
    public var shuffleEnabled: Bool
    public var repeatMode: RepeatMode
    public var volume: Double
    public var remoteCacheMaxMB: Int

    public init(
        sources: [MusicSource] = [],
        includeSubfoldersByDefault: Bool = true,
        shuffleEnabled: Bool = false,
        repeatMode: RepeatMode = .off,
        volume: Double = 0.85,
        remoteCacheMaxMB: Int = 512
    ) {
        self.sources = sources
        self.includeSubfoldersByDefault = includeSubfoldersByDefault
        self.shuffleEnabled = shuffleEnabled
        self.repeatMode = repeatMode
        self.volume = volume
        self.remoteCacheMaxMB = remoteCacheMaxMB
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
