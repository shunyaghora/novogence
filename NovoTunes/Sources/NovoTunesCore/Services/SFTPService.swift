import Foundation

public struct SFTPEndpoint: Equatable, Sendable {
    public let host: String
    public let port: Int
    public let username: String?
    public let remotePath: String

    public init(host: String, port: Int = 22, username: String? = nil, remotePath: String) {
        self.host = host
        self.port = port
        self.username = username
        self.remotePath = remotePath
    }

    public var sshDestination: String {
        if let username, !username.isEmpty {
            return "\(username)@\(host)"
        }
        return host
    }

    /// Parses `sftp://[user@]host[:port]/path`, `ssh://[user@]host[:port]/path`, or `[user@]host:/path`.
    public static func parse(
        location: String,
        overrideUsername: String? = nil,
        overridePort: Int? = nil
    ) -> SFTPEndpoint? {
        let trimmed = location.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        if trimmed.contains("://") {
            guard let components = URLComponents(string: trimmed),
                  let host = components.host, !host.isEmpty else {
                return nil
            }
            let user = (overrideUsername?.isEmpty == false) ? overrideUsername : components.user
            let port = overridePort ?? components.port ?? 22
            let path = components.path.isEmpty ? "/" : components.path
            return SFTPEndpoint(host: host, port: port, username: user, remotePath: path)
        }

        // SCP style: [user@]host:/path/to/music
        guard let colonIdx = trimmed.firstIndex(of: ":") else { return nil }
        let hostPart = String(trimmed[..<colonIdx])
        let pathPart = String(trimmed[trimmed.index(after: colonIdx)...])
        guard !hostPart.isEmpty, !pathPart.isEmpty else { return nil }

        let parsedUser: String?
        let parsedHost: String
        if let atIdx = hostPart.firstIndex(of: "@") {
            parsedUser = String(hostPart[..<atIdx])
            parsedHost = String(hostPart[hostPart.index(after: atIdx)...])
        } else {
            parsedUser = nil
            parsedHost = hostPart
        }

        guard !parsedHost.isEmpty else { return nil }
        let finalUser = (overrideUsername?.isEmpty == false) ? overrideUsername : parsedUser
        return SFTPEndpoint(
            host: parsedHost,
            port: overridePort ?? 22,
            username: finalUser,
            remotePath: pathPart
        )
    }
}

public enum SFTPError: LocalizedError, Sendable {
    case invalidEndpoint(String)
    case commandFailed(String)
    case downloadFailed(String)

    public var errorDescription: String? {
        switch self {
        case .invalidEndpoint(let raw):
            return "Invalid SFTP address: \(raw). Use format sftp://user@host/path/to/music"
        case .commandFailed(let detail):
            return "SSH/SFTP scan failed: \(detail)"
        case .downloadFailed(let detail):
            return "Failed to fetch remote audio file: \(detail)"
        }
    }
}

public struct SFTPService: Sendable {
    private let cacheManager: RemoteCacheManager

    public init(cacheManager: RemoteCacheManager) {
        self.cacheManager = cacheManager
    }

    public func scan(source: MusicSource) async throws -> FolderNode {
        guard let endpoint = SFTPEndpoint.parse(
            location: source.location,
            overrideUsername: source.username,
            overridePort: source.sshPort
        ) else {
            throw SFTPError.invalidEndpoint(source.location)
        }

        let normalizedRoot = normalizeRemotePath(endpoint.remotePath)
        let quotedRoot = shellSingleQuote(normalizedRoot)
        let maxDepthFlag = source.recursive ? "" : "-maxdepth 1 "
        let remoteCommand = "find \(quotedRoot) \(maxDepthFlag)-type f 2>/dev/null"

        var sshArgs: [String] = [
            "-o", "BatchMode=yes",
            "-o", "ConnectTimeout=10",
            "-o", "StrictHostKeyChecking=accept-new",
            "-p", String(endpoint.port)
        ]
        if let identity = source.sshIdentityFile, !identity.isEmpty {
            let expanded = NSString(string: identity).expandingTildeInPath
            sshArgs.append(contentsOf: ["-i", expanded])
        }
        sshArgs.append(endpoint.sshDestination)
        sshArgs.append(remoteCommand)

        let output = try await runProcess(executable: "/usr/bin/ssh", arguments: sshArgs)
        let lines = output
            .components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }

        var tracks: [Track] = []
        let prefixWithSlash = normalizedRoot.hasSuffix("/") ? normalizedRoot : "\(normalizedRoot)/"

        for fullRemotePath in lines {
            let relativeFull: String
            if fullRemotePath.hasPrefix(prefixWithSlash) {
                relativeFull = String(fullRemotePath.dropFirst(prefixWithSlash.count))
            } else if fullRemotePath == normalizedRoot {
                continue
            } else {
                relativeFull = fullRemotePath.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            }

            let components = relativeFull.split(separator: "/").map(String.init)
            guard let fileName = components.last else { continue }
            if AudioFileSupport.shouldSkipFile(fileName) { continue }

            let folderSegments = components.dropLast()
            if folderSegments.contains(where: { AudioFileSupport.shouldSkipDirectory($0) }) {
                continue
            }

            guard AudioFileSupport.isSupportedAudioFile(fileName) else { continue }

            let relativeFolder = folderSegments.joined(separator: "/")
            let track = Track(
                sourceID: source.id,
                sourceName: source.name,
                relativeFolderPath: relativeFolder,
                fileName: fileName,
                location: .sftp(sourceID: source.id, remotePath: fullRemotePath)
            )
            tracks.append(track)
        }

        return FolderTreeBuilder.buildTree(source: source, tracks: tracks)
    }

    public func ensureLocalCachedFile(
        source: MusicSource,
        remotePath: String
    ) async throws -> URL {
        let ext = (remotePath as NSString).pathExtension
        if let existing = await cacheManager.existingCachedFile(
            sourceID: source.id,
            remoteKey: remotePath,
            fileExtension: ext
        ) {
            return existing
        }

        guard let endpoint = SFTPEndpoint.parse(
            location: source.location,
            overrideUsername: source.username,
            overridePort: source.sshPort
        ) else {
            throw SFTPError.invalidEndpoint(source.location)
        }

        let destinationURL = await cacheManager.cachedFileURL(
            sourceID: source.id,
            remoteKey: remotePath,
            fileExtension: ext
        )
        let tempURL = destinationURL.appendingPathExtension("part")
        try? FileManager.default.removeItem(at: tempURL)

        var scpArgs: [String] = [
            "-q",
            "-o", "BatchMode=yes",
            "-o", "ConnectTimeout=10",
            "-o", "StrictHostKeyChecking=accept-new",
            "-P", String(endpoint.port)
        ]
        if let identity = source.sshIdentityFile, !identity.isEmpty {
            let expanded = NSString(string: identity).expandingTildeInPath
            scpArgs.append(contentsOf: ["-i", expanded])
        }
        scpArgs.append("\(endpoint.sshDestination):\(shellSingleQuote(remotePath))")
        scpArgs.append(tempURL.path)

        do {
            _ = try await runProcess(executable: "/usr/bin/scp", arguments: scpArgs)
        } catch {
            try? FileManager.default.removeItem(at: tempURL)
            throw SFTPError.downloadFailed(error.localizedDescription)
        }

        if FileManager.default.fileExists(atPath: destinationURL.path) {
            try? FileManager.default.removeItem(at: destinationURL)
        }
        try FileManager.default.moveItem(at: tempURL, to: destinationURL)
        await cacheManager.pruneIfNeeded()
        return destinationURL
    }

    private func normalizeRemotePath(_ path: String) -> String {
        if path == "/" { return "/" }
        return path.hasSuffix("/") ? String(path.dropLast()) : path
    }

    private func shellSingleQuote(_ value: String) -> String {
        let escaped = value.replacingOccurrences(of: "'", with: "'\\''")
        return "'\(escaped)'"
    }

    private func runProcess(executable: String, arguments: [String]) async throws -> String {
        try await withCheckedThrowingContinuation { continuation in
            let process = Process()
            process.executableURL = URL(fileURLWithPath: executable)
            process.arguments = arguments

            let stdoutPipe = Pipe()
            let stderrPipe = Pipe()
            process.standardOutput = stdoutPipe
            process.standardError = stderrPipe

            process.terminationHandler = { proc in
                let outData = stdoutPipe.fileHandleForReading.readDataToEndOfFile()
                let errData = stderrPipe.fileHandleForReading.readDataToEndOfFile()
                let outText = String(data: outData, encoding: .utf8) ?? ""
                let errText = String(data: errData, encoding: .utf8) ?? ""

                if proc.terminationStatus == 0 {
                    continuation.resume(returning: outText)
                } else {
                    let message = errText.trimmingCharacters(in: .whitespacesAndNewlines)
                    continuation.resume(throwing: SFTPError.commandFailed(
                        message.isEmpty ? "Exit code \(proc.terminationStatus)" : message
                    ))
                }
            }

            do {
                try process.run()
            } catch {
                continuation.resume(throwing: SFTPError.commandFailed(error.localizedDescription))
            }
        }
    }
}
