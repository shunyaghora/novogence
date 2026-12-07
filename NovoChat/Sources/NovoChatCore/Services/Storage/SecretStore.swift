import Foundation
import Security

public actor SecretStore {
    private let serviceName: String
    private let fallbackFileURL: URL
    private var useKeychain: Bool

    public init(
        serviceName: String = "com.novochat.macos.apikeys",
        directoryURL: URL = AppPaths.applicationSupportDirectory,
        useKeychain: Bool = false
    ) {
        self.serviceName = serviceName
        self.fallbackFileURL = directoryURL.appendingPathComponent("secrets.json")
        self.useKeychain = useKeychain
    }

    public func setUseKeychain(_ enabled: Bool) {
        self.useKeychain = enabled
    }

    public func saveAPIKey(_ key: String, for providerID: UUID) throws {
        let trimmed = key.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty {
            try deleteAPIKey(for: providerID)
            return
        }

        if useKeychain {
            if saveToKeychain(trimmed, account: providerID.uuidString) {
                return
            }
        }
        var secrets = loadFallbackSecrets()
        secrets[providerID.uuidString] = trimmed
        try writeFallbackSecrets(secrets)
    }

    public func loadAPIKey(for providerID: UUID) -> String? {
        if useKeychain, let kc = readFromKeychain(account: providerID.uuidString) {
            return kc
        }
        return loadFallbackSecrets()[providerID.uuidString]
    }

    public func deleteAPIKey(for providerID: UUID) throws {
        deleteFromKeychain(account: providerID.uuidString)
        var secrets = loadFallbackSecrets()
        if secrets.removeValue(forKey: providerID.uuidString) != nil {
            try writeFallbackSecrets(secrets)
        }
    }

    private func loadFallbackSecrets() -> [String: String] {
        guard let data = try? Data(contentsOf: fallbackFileURL),
              let dict = try? JSONDecoder().decode([String: String].self, from: data) else {
            return [:]
        }
        return dict
    }

    private func writeFallbackSecrets(_ dict: [String: String]) throws {
        let dir = fallbackFileURL.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let data = try JSONEncoder().encode(dict)
        try data.write(to: fallbackFileURL, options: .atomic)
        try FileManager.default.setAttributes(
            [.posixPermissions: NSNumber(value: 0o600)],
            ofItemAtPath: fallbackFileURL.path
        )
    }

    private func saveToKeychain(_ value: String, account: String) -> Bool {
        guard let data = value.data(using: .utf8) else { return false }
        deleteFromKeychain(account: account)
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: serviceName,
            kSecAttrAccount as String: account,
            kSecValueData as String: data
        ]
        return SecItemAdd(query as CFDictionary, nil) == errSecSuccess
    }

    private func readFromKeychain(account: String) -> String? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: serviceName,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var result: AnyObject?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        guard status == errSecSuccess, let data = result as? Data else { return nil }
        return String(data: data, encoding: .utf8)
    }

    private func deleteFromKeychain(account: String) {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: serviceName,
            kSecAttrAccount as String: account
        ]
        SecItemDelete(query as CFDictionary)
    }
}

public enum AppPaths {
    public static var applicationSupportDirectory: URL {
        let fm = FileManager.default
        let base = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? URL(fileURLWithPath: NSHomeDirectory()).appendingPathComponent("Library/Application Support")
        let dir = base.appendingPathComponent("NovoChat", isDirectory: true)
        try? fm.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }
}
