import Foundation

public struct KeyValuePair: Identifiable, Codable, Sendable, Equatable, Hashable {
    public var id: UUID
    public var key: String
    public var value: String

    public init(id: UUID = UUID(), key: String = "", value: String = "") {
        self.id = id
        self.key = key
        self.value = value
    }
}

public struct APIProviderConfig: Identifiable, Codable, Sendable, Equatable, Hashable {
    public var id: UUID
    public var name: String
    public var baseURL: String
    public var customHeaders: [KeyValuePair]
    public var allowSelfSignedTLS: Bool
    public var manualModelIDs: [String]

    public init(
        id: UUID = UUID(),
        name: String,
        baseURL: String,
        customHeaders: [KeyValuePair] = [],
        allowSelfSignedTLS: Bool = false,
        manualModelIDs: [String] = []
    ) {
        self.id = id
        self.name = name
        self.baseURL = baseURL
        self.customHeaders = customHeaders
        self.allowSelfSignedTLS = allowSelfSignedTLS
        self.manualModelIDs = manualModelIDs
    }

    public var normalizedBaseURL: String {
        var trimmed = baseURL.trimmingCharacters(in: .whitespacesAndNewlines)
        while trimmed.hasSuffix("/") {
            trimmed.removeLast()
        }
        guard let url = URL(string: trimmed), url.scheme != nil, url.host != nil else {
            return trimmed
        }
        if url.path.isEmpty || url.path == "/" {
            return trimmed + "/v1"
        }
        return trimmed
    }

    public func endpointURL(path: String) -> URL? {
        let base = normalizedBaseURL
        let cleanPath = path.hasPrefix("/") ? path : "/" + path
        return URL(string: base + cleanPath)
    }

    public static func defaultLMStudio() -> APIProviderConfig {
        APIProviderConfig(
            name: "LM Studio",
            baseURL: "http://127.0.0.1:1234/v1",
            customHeaders: [],
            allowSelfSignedTLS: false
        )
    }
}

public struct ModelInfo: Identifiable, Codable, Sendable, Equatable, Hashable {
    public var id: String
    public var ownedBy: String?

    public init(id: String, ownedBy: String? = nil) {
        self.id = id
        self.ownedBy = ownedBy
    }
}

public struct GenerationSettings: Codable, Sendable, Equatable {
    public var systemPrompt: String
    public var temperature: Double
    public var topP: Double
    public var maxTokens: Int?
    public var timeoutSeconds: Double
    public var maxToolIterations: Int
    public var maxDocumentCharacters: Int
    public var enableImageOCR: Bool
    public var enableScannedPDFOCR: Bool
    public var preFetchWebSearchFallback: Bool

    public init(
        systemPrompt: String = "You are NovoChat, a helpful, concise, and accurate AI assistant.",
        temperature: Double = 0.7,
        topP: Double = 0.95,
        maxTokens: Int? = nil,
        timeoutSeconds: Double = 120,
        maxToolIterations: Int = 10,
        maxDocumentCharacters: Int = 60_000,
        enableImageOCR: Bool = false,
        enableScannedPDFOCR: Bool = true,
        preFetchWebSearchFallback: Bool = true
    ) {
        self.systemPrompt = systemPrompt
        self.temperature = temperature
        self.topP = topP
        self.maxTokens = maxTokens
        self.timeoutSeconds = timeoutSeconds
        self.maxToolIterations = maxToolIterations
        self.maxDocumentCharacters = maxDocumentCharacters
        self.enableImageOCR = enableImageOCR
        self.enableScannedPDFOCR = enableScannedPDFOCR
        self.preFetchWebSearchFallback = preFetchWebSearchFallback
    }
}

public struct AppConfig: Codable, Sendable, Equatable {
    public var providers: [APIProviderConfig]
    public var defaultProviderID: UUID?
    public var defaultModelID: String?
    public var generation: GenerationSettings
    public var mcpServers: [MCPServerConfig]
    public var webSearchEnabledByDefault: Bool
    public var useKeychainForSecrets: Bool
    public var additionalSkillDirectories: [String]
    public var defaultEnabledSkillIDs: Set<String>

    public init(
        providers: [APIProviderConfig] = [APIProviderConfig.defaultLMStudio()],
        defaultProviderID: UUID? = nil,
        defaultModelID: String? = nil,
        generation: GenerationSettings = GenerationSettings(),
        mcpServers: [MCPServerConfig] = [],
        webSearchEnabledByDefault: Bool = false,
        useKeychainForSecrets: Bool = false,
        additionalSkillDirectories: [String] = [],
        defaultEnabledSkillIDs: Set<String> = []
    ) {
        self.providers = providers
        self.defaultProviderID = defaultProviderID ?? providers.first?.id
        self.defaultModelID = defaultModelID
        self.generation = generation
        self.mcpServers = mcpServers
        self.webSearchEnabledByDefault = webSearchEnabledByDefault
        self.useKeychainForSecrets = useKeychainForSecrets
        self.additionalSkillDirectories = additionalSkillDirectories
        self.defaultEnabledSkillIDs = defaultEnabledSkillIDs
    }

    enum CodingKeys: String, CodingKey {
        case providers
        case defaultProviderID
        case defaultModelID
        case generation
        case mcpServers
        case webSearchEnabledByDefault
        case useKeychainForSecrets
        case additionalSkillDirectories
        case defaultEnabledSkillIDs
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let decodedProviders = try c.decodeIfPresent([APIProviderConfig].self, forKey: .providers) ?? [APIProviderConfig.defaultLMStudio()]
        self.providers = decodedProviders.isEmpty ? [APIProviderConfig.defaultLMStudio()] : decodedProviders
        self.defaultProviderID = try c.decodeIfPresent(UUID.self, forKey: .defaultProviderID) ?? self.providers.first?.id
        self.defaultModelID = try c.decodeIfPresent(String.self, forKey: .defaultModelID)
        self.generation = try c.decodeIfPresent(GenerationSettings.self, forKey: .generation) ?? GenerationSettings()
        self.mcpServers = try c.decodeIfPresent([MCPServerConfig].self, forKey: .mcpServers) ?? []
        self.webSearchEnabledByDefault = try c.decodeIfPresent(Bool.self, forKey: .webSearchEnabledByDefault) ?? false
        self.useKeychainForSecrets = try c.decodeIfPresent(Bool.self, forKey: .useKeychainForSecrets) ?? false
        self.additionalSkillDirectories = try c.decodeIfPresent([String].self, forKey: .additionalSkillDirectories) ?? []
        self.defaultEnabledSkillIDs = try c.decodeIfPresent(Set<String>.self, forKey: .defaultEnabledSkillIDs) ?? []
    }
}
