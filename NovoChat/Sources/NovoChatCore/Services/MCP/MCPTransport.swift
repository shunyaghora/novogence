import Foundation

public enum MCPTransportError: Error, LocalizedError, Sendable {
    case notStarted
    case processLaunchFailed(String)
    case processExited(Int32)
    case invalidEndpoint(String)
    case httpError(Int, String)
    case timeout(String)
    case invalidResponse(String)
    case rpcError(code: Int, message: String)

    public var errorDescription: String? {
        switch self {
        case .notStarted: return "MCP transport is not connected."
        case .processLaunchFailed(let msg): return "Failed to launch MCP server: \(msg)"
        case .processExited(let code): return "MCP server process exited with code \(code)."
        case .invalidEndpoint(let url): return "Invalid MCP server URL: \(url)"
        case .httpError(let code, let msg): return "MCP HTTP error \(code): \(msg)"
        case .timeout(let method): return "MCP request '\(method)' timed out."
        case .invalidResponse(let msg): return "Invalid MCP response: \(msg)"
        case .rpcError(let code, let msg): return "MCP error (\(code)): \(msg)"
        }
    }
}

public protocol MCPTransport: Sendable {
    func start() async throws
    func sendRequest(id: Int64, method: String, params: JSONValue?, timeoutSeconds: Double) async throws -> JSONValue
    func sendNotification(method: String, params: JSONValue?) async throws
    func stop() async
    func recentLogs() async -> [String]
}

// MARK: - Stdio Transport

public actor StdioMCPTransport: MCPTransport {
    private let config: MCPServerConfig
    private var process: Process?
    private var stdinHandle: FileHandle?
    private var stdoutHandle: FileHandle?
    private var stderrHandle: FileHandle?
    private var stdoutBuffer = Data()
    private var stderrBuffer = Data()
    private var pending: [Int64: CheckedContinuation<JSONValue, Error>] = [:]
    private var logs: [String] = []
    private let maxLogLines = 150

    public init(config: MCPServerConfig) {
        self.config = config
    }

    public func start() async throws {
        await stop()

        let trimmedCmd = config.command.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedCmd.isEmpty else {
            throw MCPTransportError.processLaunchFailed("Command cannot be empty.")
        }

        let proc = Process()
        if trimmedCmd.hasPrefix("/") {
            proc.executableURL = URL(fileURLWithPath: trimmedCmd)
            proc.arguments = config.args
        } else {
            proc.executableURL = URL(fileURLWithPath: "/usr/bin/env")
            proc.arguments = [trimmedCmd] + config.args
        }

        var environment = ProcessInfo.processInfo.environment
        let extraPaths = ["/opt/homebrew/bin", "/usr/local/bin", "/usr/bin", "/bin", "/usr/sbin", "/sbin"]
        let currentPath = environment["PATH"] ?? ""
        let combinedPath = (extraPaths + currentPath.split(separator: ":").map(String.init))
            .reduce(into: [String]()) { acc, item in
                if !item.isEmpty && !acc.contains(item) { acc.append(item) }
            }
            .joined(separator: ":")
        environment["PATH"] = combinedPath
        environment["PYTHONUNBUFFERED"] = "1"

        for pair in config.env where !pair.key.trimmingCharacters(in: .whitespaces).isEmpty {
            environment[pair.key] = pair.value
        }
        proc.environment = environment

        let cwd = config.workingDirectory.trimmingCharacters(in: .whitespacesAndNewlines)
        if !cwd.isEmpty {
            proc.currentDirectoryURL = URL(fileURLWithPath: cwd)
        }

        let stdinPipe = Pipe()
        let stdoutPipe = Pipe()
        let stderrPipe = Pipe()
        proc.standardInput = stdinPipe
        proc.standardOutput = stdoutPipe
        proc.standardError = stderrPipe

        let outReader = stdoutPipe.fileHandleForReading
        let errReader = stderrPipe.fileHandleForReading
        self.stdoutHandle = outReader
        self.stderrHandle = errReader
        self.stdoutBuffer = Data()
        self.stderrBuffer = Data()

        outReader.readabilityHandler = { [weak self] handle in
            let chunk = handle.availableData
            if chunk.isEmpty {
                handle.readabilityHandler = nil
                Task { await self?.handleProcessEOF() }
            } else {
                Task { await self?.consumeStdoutData(chunk) }
            }
        }

        errReader.readabilityHandler = { [weak self] handle in
            let chunk = handle.availableData
            if chunk.isEmpty {
                handle.readabilityHandler = nil
            } else {
                Task { await self?.consumeStderrData(chunk) }
            }
        }

        do {
            try proc.run()
        } catch {
            outReader.readabilityHandler = nil
            errReader.readabilityHandler = nil
            throw MCPTransportError.processLaunchFailed(error.localizedDescription)
        }

        self.process = proc
        self.stdinHandle = stdinPipe.fileHandleForWriting
        appendLog("[info] Started process: \(trimmedCmd) \(config.args.joined(separator: " ")) (pid \(proc.processIdentifier))")
    }

    public func sendRequest(
        id: Int64,
        method: String,
        params: JSONValue?,
        timeoutSeconds: Double = 30
    ) async throws -> JSONValue {
        guard let stdinHandle, let process, process.isRunning else {
            throw MCPTransportError.notStarted
        }

        var payload: [String: JSONValue] = [
            "jsonrpc": .string("2.0"),
            "id": .int(id),
            "method": .string(method)
        ]
        if let params {
            payload["params"] = params
        }

        let data = try JSONEncoder().encode(JSONValue.object(payload))
        var lineData = data
        lineData.append(0x0A) // newline

        return try await withCheckedThrowingContinuation { continuation in
            pending[id] = continuation

            do {
                try stdinHandle.write(contentsOf: lineData)
            } catch {
                if let cont = pending.removeValue(forKey: id) {
                    cont.resume(throwing: error)
                }
                return
            }

            Task { [weak self] in
                try? await Task.sleep(nanoseconds: UInt64(max(1, timeoutSeconds) * 1_000_000_000))
                await self?.timeoutRequest(id: id, method: method)
            }
        }
    }

    public func sendNotification(method: String, params: JSONValue?) async throws {
        guard let stdinHandle, let process, process.isRunning else {
            throw MCPTransportError.notStarted
        }
        var payload: [String: JSONValue] = [
            "jsonrpc": .string("2.0"),
            "method": .string(method)
        ]
        if let params {
            payload["params"] = params
        }
        var lineData = try JSONEncoder().encode(JSONValue.object(payload))
        lineData.append(0x0A)
        try stdinHandle.write(contentsOf: lineData)
    }

    public func stop() async {
        stdoutHandle?.readabilityHandler = nil
        stderrHandle?.readabilityHandler = nil
        stdoutHandle = nil
        stderrHandle = nil
        stdoutBuffer.removeAll()
        stderrBuffer.removeAll()

        if let stdinHandle {
            try? stdinHandle.close()
        }
        stdinHandle = nil

        if let process {
            if process.isRunning {
                process.terminate()
            }
        }
        process = nil

        let leftovers = pending
        pending.removeAll()
        for (_, cont) in leftovers {
            cont.resume(throwing: MCPTransportError.notStarted)
        }
    }

    private func consumeStdoutData(_ data: Data) {
        stdoutBuffer.append(data)
        while let newlineRange = stdoutBuffer.firstRange(of: Data([0x0A])) {
            let lineData = stdoutBuffer.subdata(in: stdoutBuffer.startIndex..<newlineRange.lowerBound)
            stdoutBuffer.removeSubrange(stdoutBuffer.startIndex..<newlineRange.upperBound)
            if let line = String(data: lineData, encoding: .utf8) {
                handleStdoutLine(line)
            }
        }
    }

    private func consumeStderrData(_ data: Data) {
        stderrBuffer.append(data)
        while let newlineRange = stderrBuffer.firstRange(of: Data([0x0A])) {
            let lineData = stderrBuffer.subdata(in: stderrBuffer.startIndex..<newlineRange.lowerBound)
            stderrBuffer.removeSubrange(stderrBuffer.startIndex..<newlineRange.upperBound)
            if let line = String(data: lineData, encoding: .utf8) {
                appendLog("[stderr] \(line)")
            }
        }
    }

    public func recentLogs() async -> [String] {
        logs
    }

    private func timeoutRequest(id: Int64, method: String) {
        if let cont = pending.removeValue(forKey: id) {
            cont.resume(throwing: MCPTransportError.timeout(method))
        }
    }

    private func handleStdoutLine(_ line: String) {
        let trimmed = line.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        guard let data = trimmed.data(using: .utf8),
              let json = try? JSONDecoder().decode(JSONValue.self, from: data) else {
            appendLog("[stdout] \(trimmed)")
            return
        }

        guard let idVal = json["id"] else {
            // Notification from server
            return
        }
        let id: Int64?
        switch idVal {
        case .int(let i): id = i
        case .double(let d): id = Int64(d)
        case .string(let s): id = Int64(s)
        default: id = nil
        }

        guard let requestID = id, let cont = pending.removeValue(forKey: requestID) else {
            return
        }

        if let errObj = json["error"] {
            let code = errObj["code"]?.intValue ?? -1
            let msg = errObj["message"]?.stringValue ?? errObj.compactString()
            cont.resume(throwing: MCPTransportError.rpcError(code: code, message: msg))
        } else {
            cont.resume(returning: json["result"] ?? .object([:]))
        }
    }

    private func handleProcessEOF() {
        let exitCode = process?.isRunning == false ? (process?.terminationStatus ?? -1) : -1
        appendLog("[info] Process stream closed (status \(exitCode))")
        let leftovers = pending
        pending.removeAll()
        for (_, cont) in leftovers {
            cont.resume(throwing: MCPTransportError.processExited(exitCode))
        }
    }

    private func appendLog(_ line: String) {
        logs.append(line)
        if logs.count > maxLogLines {
            logs.removeFirst(logs.count - maxLogLines)
        }
    }
}

// MARK: - Streamable HTTP / SSE Transport

public actor HTTPMCPTransport: MCPTransport {
    private let config: MCPServerConfig
    private var sessionID: String?
    private var logs: [String] = []
    private let maxLogLines = 150

    public init(config: MCPServerConfig) {
        self.config = config
    }

    public func start() async throws {
        let trimmed = config.url.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: trimmed),
              let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https" else {
            throw MCPTransportError.invalidEndpoint(config.url)
        }
        sessionID = nil
        appendLog("[info] Ready for HTTP MCP endpoint: \(url.absoluteString)")
    }

    public func sendRequest(
        id: Int64,
        method: String,
        params: JSONValue?,
        timeoutSeconds: Double = 30
    ) async throws -> JSONValue {
        guard let url = URL(string: config.url.trimmingCharacters(in: .whitespacesAndNewlines)) else {
            throw MCPTransportError.invalidEndpoint(config.url)
        }

        var payload: [String: JSONValue] = [
            "jsonrpc": .string("2.0"),
            "id": .int(id),
            "method": .string(method)
        ]
        if let params {
            payload["params"] = params
        }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = timeoutSeconds
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json, text/event-stream", forHTTPHeaderField: "Accept")
        if let sessionID {
            request.setValue(sessionID, forHTTPHeaderField: "Mcp-Session-Id")
        }
        for header in config.headers where !header.key.trimmingCharacters(in: .whitespaces).isEmpty {
            request.setValue(header.value, forHTTPHeaderField: header.key)
        }
        request.httpBody = try JSONEncoder().encode(JSONValue.object(payload))

        let (data, response) = try await URLSession.shared.data(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw MCPTransportError.invalidResponse("Missing HTTP response")
        }
        if let sid = http.value(forHTTPHeaderField: "Mcp-Session-Id"), !sid.isEmpty {
            sessionID = sid
        }
        guard (200...299).contains(http.statusCode) else {
            let msg = String(data: data, encoding: .utf8) ?? "HTTP \(http.statusCode)"
            appendLog("[error] HTTP \(http.statusCode): \(msg)")
            throw MCPTransportError.httpError(http.statusCode, msg)
        }

        let contentType = http.value(forHTTPHeaderField: "Content-Type")?.lowercased() ?? ""
        let json: JSONValue
        if contentType.contains("text/event-stream") {
            let text = String(data: data, encoding: .utf8) ?? ""
            guard let parsed = Self.extractRPCMessageFromSSE(text, expectedID: id) else {
                throw MCPTransportError.invalidResponse("No JSON-RPC payload found in SSE response")
            }
            json = parsed
        } else {
            json = try JSONDecoder().decode(JSONValue.self, from: data)
        }

        if let errObj = json["error"] {
            let code = errObj["code"]?.intValue ?? -1
            let msg = errObj["message"]?.stringValue ?? errObj.compactString()
            throw MCPTransportError.rpcError(code: code, message: msg)
        }
        return json["result"] ?? .object([:])
    }

    public func sendNotification(method: String, params: JSONValue?) async throws {
        guard let url = URL(string: config.url.trimmingCharacters(in: .whitespacesAndNewlines)) else {
            return
        }
        var payload: [String: JSONValue] = [
            "jsonrpc": .string("2.0"),
            "method": .string(method)
        ]
        if let params {
            payload["params"] = params
        }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = 15
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("application/json, text/event-stream", forHTTPHeaderField: "Accept")
        if let sessionID {
            request.setValue(sessionID, forHTTPHeaderField: "Mcp-Session-Id")
        }
        for header in config.headers where !header.key.trimmingCharacters(in: .whitespaces).isEmpty {
            request.setValue(header.value, forHTTPHeaderField: header.key)
        }
        request.httpBody = try JSONEncoder().encode(JSONValue.object(payload))
        _ = try? await URLSession.shared.data(for: request)
    }

    public func stop() async {
        sessionID = nil
    }

    public func recentLogs() async -> [String] {
        logs
    }

    private func appendLog(_ line: String) {
        logs.append(line)
        if logs.count > maxLogLines {
            logs.removeFirst(logs.count - maxLogLines)
        }
    }

    public static func extractRPCMessageFromSSE(_ sseText: String, expectedID: Int64) -> JSONValue? {
        var lastCandidate: JSONValue?
        for line in sseText.components(separatedBy: .newlines) {
            let trimmed = line.trimmingCharacters(in: .whitespaces)
            guard trimmed.hasPrefix("data:") else { continue }
            let payload = String(trimmed.dropFirst(5)).trimmingCharacters(in: .whitespaces)
            guard let data = payload.data(using: .utf8),
                  let json = try? JSONDecoder().decode(JSONValue.self, from: data) else {
                continue
            }
            if json["id"]?.intValue == Int(expectedID) {
                return json
            }
            if json["result"] != nil || json["error"] != nil {
                lastCandidate = json
            }
        }
        return lastCandidate
    }
}
