import AppKit
import Foundation
@testable import NovoChatCore
import PDFKit
import Testing

@Suite("NovoChat Core Tests")
struct NovoChatTests {

    // MARK: - Provider URL Normalization

    @Test("Provider Base URL Normalization")
    func providerBaseURLNormalization() {
        let p1 = APIProviderConfig(name: "LM", baseURL: "http://192.168.1.10:1234")
        #expect(p1.normalizedBaseURL == "http://192.168.1.10:1234/v1")

        let p2 = APIProviderConfig(name: "LM", baseURL: "http://192.168.1.10:1234/v1/")
        #expect(p2.normalizedBaseURL == "http://192.168.1.10:1234/v1")

        let p3 = APIProviderConfig(name: "Proxy", baseURL: "https://api.example.com/custom/v1/")
        #expect(p3.normalizedBaseURL == "https://api.example.com/custom/v1")
    }

    // MARK: - SSE Stream & Think Tag Parsing

    @Test("SSE Parser handles content, reasoning_content, tool_calls, and DONE")
    func sseParserContentReasoningAndToolCalls() {
        let parser = OpenAISSEParser()

        let d1 = parser.parseLine(#"data: {"choices":[{"delta":{"reasoning_content":"Let me check","content":"Hello"}}]}"#)
        #expect(d1?.reasoning == "Let me check")
        #expect(d1?.content == "Hello")

        let d2 = parser.parseLine(#"data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","function":{"name":"web_search","arguments":"{\"query\":"}}]}}]}"#)
        #expect(d2?.toolCalls.count == 1)
        #expect(d2?.toolCalls.first?.id == "call_1")
        #expect(d2?.toolCalls.first?.name == "web_search")
        #expect(d2?.toolCalls.first?.argumentsChunk == #"{"query":"#)

        let done = parser.parseLine("data: [DONE]")
        #expect(done?.isDone == true)
    }

    @Test("ThinkTagStreamSplitter splits reasoning across chunk boundaries")
    func thinkTagStreamSplitterAcrossChunks() {
        var splitter = ThinkTagStreamSplitter()
        let chunks = ["<thi", "nk>step 1 ", "step 2</th", "ink>Final answer!"]
        var content = ""
        var reasoning = ""
        for c in chunks {
            let res = splitter.append(c)
            content += res.content
            reasoning += res.reasoning
        }
        let tail = splitter.flush()
        content += tail.content
        reasoning += tail.reasoning

        #expect(reasoning == "step 1 step 2")
        #expect(content == "Final answer!")
    }

    // MARK: - SQLite Persistence & Temporary Mode Isolation

    @Test("Database ignores temporary chats and persists explicitly saved chats")
    func databaseIgnoresTemporaryAndPersistsSavedChats() async throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("novochat-db-test-\(UUID().uuidString)", isDirectory: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let db = try DatabaseManager(directoryURL: tempDir)

        // Temporary chat should NOT be saved
        let tempChat = Conversation(
            title: "Temporary Chat",
            isTemporary: true,
            messages: [ChatMessage(role: .user, content: "ephemeral secret")]
        )
        try await db.saveConversation(tempChat)
        let afterTemp = try await db.listConversationSummaries()
        #expect(afterTemp.isEmpty)

        // Saving with a title persists conversation + messages
        var savedChat = tempChat
        savedChat.isTemporary = false
        savedChat.title = "LM Studio Setup Notes"
        savedChat.messages.append(
            ChatMessage(
                role: .assistant,
                content: "Here is your answer about SwiftUI.",
                reasoning: "Thinking...",
                modelID: "qwen3-32b"
            )
        )
        try await db.saveConversation(savedChat)

        let summaries = try await db.listConversationSummaries()
        #expect(summaries.count == 1)
        #expect(summaries[0].title == "LM Studio Setup Notes")
        #expect(summaries[0].messageCount == 2)

        // Search by message content
        let searchHits = try await db.listConversationSummaries(searchQuery: "SwiftUI")
        #expect(searchHits.count == 1)

        // Load full conversation
        let loaded = try await db.loadConversation(id: savedChat.id)
        #expect(loaded?.isTemporary == false)
        #expect(loaded?.messages.count == 2)
        #expect(loaded?.messages[1].reasoning == "Thinking...")
        #expect(loaded?.messages[1].modelID == "qwen3-32b")

        // Rename, pin, delete
        try await db.renameConversation(id: savedChat.id, newTitle: "Renamed Chat")
        try await db.setPinned(id: savedChat.id, pinned: true)
        let updated = try await db.listConversationSummaries()
        #expect(updated.first?.title == "Renamed Chat")
        #expect(updated.first?.isPinned == true)

        try await db.deleteConversation(id: savedChat.id)
        let empty = try await db.listConversationSummaries()
        #expect(empty.isEmpty)
    }

    // MARK: - Local Document & Image Parsers

    @Test("CSV and HTML local parsers extract clean Markdown and text")
    func csvAndHTMLParsers() {
        let csv = "Name,Role,Notes\n\"Alice, M.\",Engineer,\"Likes \"\"Swift\"\"\"\nBob,Designer,macOS\n"
        let table = OfficeDocumentParser.parseDelimitedText(csv, delimiter: ",")
        #expect(table.contains("| Name | Role | Notes |"))
        #expect(table.contains("| Alice, M. | Engineer | Likes \"Swift\" |"))

        let html = "<html><head><style>body{color:red;}</style><script>alert(1)</script></head><body><h1>Hello &amp; Welcome</h1><p>Local parser works.</p></body></html>"
        let stripped = OfficeDocumentParser.stripHTMLToText(html)
        #expect(stripped.contains("Hello & Welcome"))
        #expect(stripped.contains("Local parser works."))
        #expect(!stripped.contains("alert(1)"))
    }

    @Test("Local PDFKit and ImageProcessor parse generated PDF and PNG files")
    func localPDFAndImageAttachmentProcessing() throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("novochat-parse-test-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        // 1. Create a real local PDF using CoreGraphics
        let pdfURL = tempDir.appendingPathComponent("sample.pdf")
        var mediaBox = CGRect(x: 0, y: 0, width: 400, height: 200)
        if let consumer = CGDataConsumer(url: pdfURL as CFURL),
           let ctx = CGContext(consumer: consumer, mediaBox: &mediaBox, nil) {
            ctx.beginPDFPage(nil)
            NSGraphicsContext.saveGraphicsState()
            NSGraphicsContext.current = NSGraphicsContext(cgContext: ctx, flipped: false)
            let attrs: [NSAttributedString.Key: Any] = [
                .font: NSFont.systemFont(ofSize: 18),
                .foregroundColor: NSColor.black
            ]
            NSString(string: "NovoChat Local PDF Test 2026").draw(at: NSPoint(x: 20, y: 100), withAttributes: attrs)
            NSGraphicsContext.restoreGraphicsState()
            ctx.endPDFPage()
            ctx.closePDF()
        }

        let pdfAttachment = try AttachmentProcessor.processFile(at: pdfURL)
        #expect(pdfAttachment.kind == .document)
        #expect(pdfAttachment.pageCount == 1)
        #expect(pdfAttachment.extractedText?.contains("NovoChat Local PDF Test") == true)

        // 2. Create a real local PNG image
        let imgURL = tempDir.appendingPathComponent("sample.png")
        let rep = NSBitmapImageRep(
            bitmapDataPlanes: nil,
            pixelsWide: 64,
            pixelsHigh: 64,
            bitsPerSample: 8,
            samplesPerPixel: 4,
            hasAlpha: true,
            isPlanar: false,
            colorSpaceName: .deviceRGB,
            bytesPerRow: 0,
            bitsPerPixel: 0
        )!
        let pngData = rep.representation(using: .png, properties: [:])!
        try pngData.write(to: imgURL)

        let imgAttachment = try AttachmentProcessor.processFile(at: imgURL)
        #expect(imgAttachment.kind == .image)
        #expect(imgAttachment.imageBase64 != nil)
        #expect(imgAttachment.thumbnailData != nil)
    }

    // MARK: - DuckDuckGo HTML & Lite Parser

    @Test("DuckDuckGo HTML parser extracts results, skips ads, and unwraps uddg redirects")
    func duckDuckGoHTMLParsingAndRedirectUnwrapping() {
        let sampleHTML = """
        <div class="result">
          <a class="result__a" href="//duckduckgo.com/l/?uddg=https%3A%2F%2Flmstudio.ai%2Fdocs&amp;rut=abc">LM Studio <b>Documentation</b></a>
          <a class="result__snippet">Run local LLMs with OpenAI-compatible APIs &amp; tool calling.</a>
        </div>
        <div class="result">
          <a class="result__a" href="https://duckduckgo.com/y.js?ad=1">Sponsored Ad</a>
          <a class="result__snippet">Skip me</a>
        </div>
        """

        let results = DuckDuckGoSearchService.parseHTMLResults(sampleHTML, maxResults: 5)
        #expect(results.count == 1)
        #expect(results[0].title == "LM Studio Documentation")
        #expect(results[0].url == "https://lmstudio.ai/docs")
        #expect(results[0].snippet == "Run local LLMs with OpenAI-compatible APIs & tool calling.")
    }

    // MARK: - MCP JSON Import/Export & Live Local Stdio MCP Server

    @Test("MCP standard mcpServers JSON import and export round-trip")
    func mcpStandardJSONImportExport() throws {
        let json = """
        {
          "mcpServers": {
            "filesystem": {
              "command": "npx",
              "args": ["-y", "@modelcontextprotocol/server-filesystem", "/tmp"],
              "env": { "NODE_ENV": "production" }
            },
            "remote_docs": {
              "url": "https://mcp.example.com/mcp",
              "headers": { "Authorization": "Bearer secret123" }
            }
          }
        }
        """
        let configs = try MCPServerConfig.importFromStandardJSON(json)
        #expect(configs.count == 2)
        let fs = configs.first(where: { $0.name == "filesystem" })
        #expect(fs?.transport == .stdio)
        #expect(fs?.command == "npx")
        #expect(fs?.args.count == 3)

        let remote = configs.first(where: { $0.name == "remote_docs" })
        #expect(remote?.transport == .http)
        #expect(remote?.url == "https://mcp.example.com/mcp")

        let exported = MCPServerConfig.exportToStandardJSON(configs)
        #expect(exported.contains("mcpServers"))
        #expect(exported.contains("filesystem"))
    }

    @Test("Stdio MCP client connects, discovers tools, and executes tools/call against local Python server")
    func stdioMCPClientEndToEndWithLocalPythonMockServer() async throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("novochat-mcp-test-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let mockScript = tempDir.appendingPathComponent("mock_mcp.py")
        let pythonSource = """
        import json, sys

        for line in sys.stdin:
            line = line.strip()
            if not line:
                continue
            req = json.loads(line)
            method = req.get("method")
            req_id = req.get("id")
            if req_id is None:
                continue
            if method == "initialize":
                resp = {
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "result": {
                        "protocolVersion": "2024-11-05",
                        "capabilities": {"tools": {}},
                        "serverInfo": {"name": "mock", "version": "1.0"}
                    }
                }
            elif method == "tools/list":
                resp = {
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "result": {
                        "tools": [{
                            "name": "add_numbers",
                            "description": "Adds two numbers",
                            "inputSchema": {
                                "type": "object",
                                "properties": {
                                    "a": {"type": "integer"},
                                    "b": {"type": "integer"}
                                },
                                "required": ["a", "b"]
                            }
                        }]
                    }
                }
            elif method == "tools/call":
                args = req["params"]["arguments"]
                total = args["a"] + args["b"]
                resp = {
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "result": {
                        "content": [{"type": "text", "text": f"sum={total}"}],
                        "isError": False
                    }
                }
            else:
                resp = {"jsonrpc": "2.0", "id": req_id, "error": {"code": -32601, "message": "Not found"}}
            sys.stdout.write(json.dumps(resp) + "\\n")
            sys.stdout.flush()
        """
        try pythonSource.write(to: mockScript, atomically: true, encoding: .utf8)

        let config = MCPServerConfig(
            name: "MockMath",
            enabled: true,
            transport: .stdio,
            command: "/usr/bin/python3",
            args: [mockScript.path]
        )
        let manager = MCPManager()
        let snapshot = await manager.connectServer(config)
        #expect(snapshot.state.isConnected, "State was \(snapshot.state.label), logs: \(snapshot.logs)")
        let firstTool = try #require(snapshot.tools.first)
        #expect(firstTool.name == "add_numbers")

        let callResult = await manager.executeTool(
            qualifiedName: firstTool.qualifiedName,
            argumentsJSON: #"{"a": 17, "b": 25}"#
        )
        #expect(!callResult.isError)
        #expect(callResult.output == "sum=42")

        await manager.disconnectAll()
    }

    // MARK: - Markdown Skills (.md) Support

    @Test("Markdown skills parse YAML frontmatter, plain .md files, SKILL.md subdirectories, and slash invocations")
    func markdownSkillsParsingDiscoveryAndSlashInvocation() throws {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("novochat-skills-test-\(UUID().uuidString)", isDirectory: true)
        let managedDir = tempDir.appendingPathComponent("managed", isDirectory: true)
        let externalDir = tempDir.appendingPathComponent("external", isDirectory: true)
        let subSkillDir = externalDir.appendingPathComponent("swift-reviewer", isDirectory: true)
        try FileManager.default.createDirectory(at: managedDir, withIntermediateDirectories: true)
        try FileManager.default.createDirectory(at: subSkillDir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        // 1. Save a managed skill via SkillManager
        let saved = try SkillManager.saveManagedSkill(
            name: "Concise Writer",
            description: "Writes crisp, bulleted technical summaries.",
            instructions: "Always respond with short, clear bullet points.",
            managedDirectory: managedDir
        )
        #expect(saved.slug == "concise-writer")
        #expect(saved.isManaged == true)

        // 2. Write a SKILL.md inside a subdirectory in an external skills folder
        let externalSkillMD = """
        ---
        name: Swift Reviewer
        description: Audits Swift 6 concurrency and memory safety
        ---
        Check for Sendable conformance, retain cycles, and actor isolation issues.
        """
        try externalSkillMD.write(
            to: subSkillDir.appendingPathComponent("SKILL.md"),
            atomically: true,
            encoding: .utf8
        )

        // 3. Write a plain .md skill without frontmatter
        let plainMD = "# SQL Optimizer\nFocus on index usage and query plans.\nExplain EXPLAIN output."
        try plainMD.write(
            to: externalDir.appendingPathComponent("sql-opt.md"),
            atomically: true,
            encoding: .utf8
        )

        let discovered = SkillManager.loadSkills(
            managedDirectory: managedDir,
            additionalDirectories: [externalDir.path]
        )
        #expect(discovered.count == 3)
        #expect(discovered.contains(where: { $0.name == "Concise Writer" && $0.isManaged }))
        #expect(discovered.contains(where: { $0.name == "Swift Reviewer" && !$0.isManaged }))
        #expect(discovered.contains(where: { $0.name == "SQL Optimizer" && $0.description.contains("index usage") }))

        // 4. Slash-command extraction & system prompt formatting
        let slash = SkillManager.extractSlashInvokedSkill(
            from: "/swift-reviewer please inspect this actor",
            availableSkills: discovered
        )
        #expect(slash?.skill.name == "Swift Reviewer")
        #expect(slash?.remainder == "please inspect this actor")

        let formatted = SkillManager.formatSkillsForSystemPrompt(discovered)
        #expect(formatted?.contains("<skill name=\"Swift Reviewer\"") == true)
        #expect(formatted?.contains("Always respond with short, clear bullet points.") == true)

        // 5. Backwards-compatible AppConfig decoding without skill fields
        let legacyConfigJSON = """
        {
          "providers": [{"id": "\(UUID().uuidString)", "name": "LM Studio", "baseURL": "http://127.0.0.1:1234/v1", "customHeaders": [], "allowSelfSignedTLS": false, "manualModelIDs": []}],
          "generation": {"systemPrompt": "Hi", "temperature": 0.7, "topP": 0.95, "timeoutSeconds": 120, "maxToolIterations": 10, "maxDocumentCharacters": 60000, "enableImageOCR": false, "enableScannedPDFOCR": true, "preFetchWebSearchFallback": true},
          "mcpServers": [],
          "webSearchEnabledByDefault": false,
          "useKeychainForSecrets": false
        }
        """
        let decodedLegacy = try JSONDecoder().decode(AppConfig.self, from: Data(legacyConfigJSON.utf8))
        #expect(decodedLegacy.additionalSkillDirectories.isEmpty)
        #expect(decodedLegacy.defaultEnabledSkillIDs.isEmpty)
    }

    @Test("AI title extraction strips think blocks, prefixes, quotes, and rejects empty/truncated thinking")
    func aiTitleExtractionHandlesReasoningModels() {
        let withThink = "<think>\nLet me summarize this chat...\n</think>\n\nTitle: \"SwiftUI Window Layout Fixes.\"\n"
        #expect(OpenAIClient.extractCleanTitle(from: withThink) == "SwiftUI Window Layout Fixes")

        let withMarkdown = "**LM Studio MCP Setup**"
        #expect(OpenAIClient.extractCleanTitle(from: withMarkdown) == "LM Studio MCP Setup")

        let truncatedThink = "<think>Thinking about what title to choose..."
        #expect(OpenAIClient.extractCleanTitle(from: truncatedThink) == nil)

        #expect(OpenAIClient.extractCleanTitle(from: "   \n  ") == nil)
    }
}
