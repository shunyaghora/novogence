import Foundation

public actor ConfigStore {
    private let fileURL: URL

    public init(directoryURL: URL = AppPaths.applicationSupportDirectory) {
        self.fileURL = directoryURL.appendingPathComponent("config.json")
    }

    public func load() -> AppConfig {
        guard let data = try? Data(contentsOf: fileURL) else {
            return AppConfig()
        }
        let decoder = JSONDecoder()
        if let decoded = try? decoder.decode(AppConfig.self, from: data) {
            if decoded.providers.isEmpty {
                var patched = decoded
                let fallback = APIProviderConfig.defaultLMStudio()
                patched.providers = [fallback]
                patched.defaultProviderID = fallback.id
                return patched
            }
            return decoded
        }
        return AppConfig()
    }

    public func save(_ config: AppConfig) throws {
        let dir = fileURL.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        let data = try encoder.encode(config)
        try data.write(to: fileURL, options: .atomic)
    }
}
