package com.novogence.novobot

import com.novogence.novobot.data.models.APIProviderConfig
import com.novogence.novobot.data.models.AttachmentKind
import com.novogence.novobot.data.models.ChatAttachment
import com.novogence.novobot.data.models.ChatMessage
import com.novogence.novobot.data.models.MCPServerConfig
import com.novogence.novobot.data.models.MCPTransportType
import com.novogence.novobot.data.models.MessageRole
import com.novogence.novobot.data.models.SkillDefinition
import com.novogence.novobot.automation.AutomationScheduler
import com.novogence.novobot.data.models.GenerationSettings
import com.novogence.novobot.data.models.ReasoningLevel
import com.novogence.novobot.data.models.SavedAutomation
import com.novogence.novobot.data.models.SavedAutomationStep
import com.novogence.novobot.phoneuse.agent.CachedControlPath
import com.novogence.novobot.phoneuse.agent.ControlDiscovery
import com.novogence.novobot.phoneuse.agent.DiscoveryStrategy
import com.novogence.novobot.phoneuse.agent.ExtractedItem
import com.novogence.novobot.phoneuse.agent.TaskMemory
import com.novogence.novobot.phoneuse.risk.RiskCategory
import com.novogence.novobot.phoneuse.risk.RiskGuard
import com.novogence.novobot.phoneuse.screen.Bounds
import com.novogence.novobot.phoneuse.screen.ScreenSnapshot
import com.novogence.novobot.phoneuse.screen.ScrollContainerDetector
import com.novogence.novobot.phoneuse.screen.TreeCompressor
import com.novogence.novobot.phoneuse.screen.UiNode
import com.novogence.novobot.phoneuse.service.OpenUriPolicy
import com.novogence.novobot.phoneuse.service.ScrollConfig
import com.novogence.novobot.services.ApiErrorFormatter
import com.novogence.novobot.services.ChatOrchestrator
import com.novogence.novobot.services.DuckDuckGoSearchService
import com.novogence.novobot.services.OpenAIClient
import com.novogence.novobot.services.OpenAISSEParser
import com.novogence.novobot.services.SkillManager
import com.novogence.novobot.services.ThinkTagStreamSplitter
import com.novogence.novobot.services.mcp.HTTPMCPTransport
import com.novogence.novobot.services.parsers.OfficeDocumentParser
import com.novogence.novobot.ui.components.MarkdownBlock
import com.novogence.novobot.ui.components.MarkdownParser
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class NovoBotUnitTests {

    @Test
    fun providerBaseUrlNormalization() {
        val p1 = APIProviderConfig(name = "LM", baseURL = "http://192.168.1.50:1234/")
        assertEquals("http://192.168.1.50:1234/v1", p1.normalizedBaseURL)
        assertEquals("http://192.168.1.50:1234/v1/models", p1.endpointURL("/models"))

        val p2 = APIProviderConfig(name = "OpenAI", baseURL = "https://api.openai.com/v1/")
        assertEquals("https://api.openai.com/v1", p2.normalizedBaseURL)
    }

    @Test
    fun openAISSEParserHandlesContentReasoningAndToolCalls() {
        val contentDelta = OpenAISSEParser.parseLine(
            """data: {"choices":[{"delta":{"content":"Hello ","reasoning_content":"Let me think"}}]}"""
        )
        assertNotNull(contentDelta)
        assertEquals("Hello ", contentDelta?.content)
        assertEquals("Let me think", contentDelta?.reasoning)

        val tcDelta = OpenAISSEParser.parseLine(
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","function":{"name":"web_search","arguments":"{\"query\":\"kotlin\"}"}}]}}]}"""
        )
        assertNotNull(tcDelta)
        assertEquals(1, tcDelta?.toolCalls?.size)
        assertEquals("web_search", tcDelta?.toolCalls?.first()?.name)

        val done = OpenAISSEParser.parseLine("data: [DONE]")
        assertTrue(done?.isDone == true)
    }

    @Test
    fun thinkTagStreamSplitterSplitsAcrossChunkBoundaries() {
        val splitter = ThinkTagStreamSplitter()
        val (c1, r1) = splitter.append("Hi <thi")
        val (c2, r2) = splitter.append("nk>step 1")
        val (c3, r3) = splitter.append(" step 2</thi")
        val (c4, r4) = splitter.append("nk>Final answer!")
        val (c5, r5) = splitter.flush()

        assertEquals("Hi Final answer!", c1 + c2 + c3 + c4 + c5)
        assertEquals("step 1 step 2", r1 + r2 + r3 + r4 + r5)
    }

    @Test
    fun buildApiMessagesSupportsDocumentsAndMultimodalImages() {
        val doc = ChatAttachment(
            filename = "report.pdf",
            kind = AttachmentKind.document,
            mimeType = "application/pdf",
            fileSizeBytes = 1024,
            extractedText = "Quarterly revenue increased by 20%.",
            pageCount = 2
        )
        val img = ChatAttachment(
            filename = "chart.jpg",
            kind = AttachmentKind.image,
            mimeType = "image/jpeg",
            fileSizeBytes = 2048,
            imageBase64 = "ZmFrZQ==",
            ocrText = "Q4 Sales"
        )
        val msgs = OpenAIClient.buildAPIMessages(
            messages = listOf(ChatMessage(role = MessageRole.user, content = "Summarize", attachments = listOf(doc, img))),
            systemPrompt = "You are NovoBot.",
            extraSystemContext = "<skill name=\"Analyst\">Be precise.</skill>"
        )
        assertEquals(2, msgs.size)
        assertTrue(msgs[0]["content"]!!.jsonPrimitive.content.contains("<skill name=\"Analyst\">"))
        val contentArr = msgs[1]["content"] as JsonArray
        assertEquals(2, contentArr.size)
        assertTrue(contentArr[0].jsonObject["text"]!!.jsonPrimitive.content.contains("<attached_document name=\"report.pdf\""))
        assertTrue(contentArr[0].jsonObject["text"]!!.jsonPrimitive.content.contains("<image_ocr name=\"chart.jpg\">"))
        assertEquals("image_url", contentArr[1].jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun phoneUseRiskGuardUriPolicyAndReasoningLevel() {
        val pay = RiskGuard.classify("Pay $19.99", "com.android.vending")
        assertNotNull(pay)
        assertEquals(RiskCategory.MONEY, pay!!.category)
        assertTrue(pay.strong)

        val del = RiskGuard.classify("Delete all messages", "com.google.android.apps.messaging")
        assertNotNull(del)
        assertEquals(RiskCategory.DELETE, del!!.category)
        assertTrue(RiskGuard.irreversible("Delete all messages"))

        val safe = RiskGuard.classify("Order history", "com.amazon.mShop.android.shopping")
        assertNull(safe)

        assertNotNull(OpenUriPolicy.refusal("content://com.novogence.novobot.fileprovider/exports/chat.json", "com.novogence.novobot"))
        assertNull(OpenUriPolicy.refusal("android.settings.WIFI_SETTINGS", "com.novogence.novobot"))
        assertEquals("none", ReasoningLevel.OFF.apiValue)
        assertEquals(40, GenerationSettings().maxToolIterations)

        val verboseTree = "app: com.android.settings | screen 1080x2400\n" +
            (1..20).joinToString("\n") { "[$it] TextView \"Item $it\" clickable (540,${it * 100})" }
        val apiMsgs = mutableListOf(
            kotlinx.serialization.json.buildJsonObject {
                put("role", kotlinx.serialization.json.JsonPrimitive("tool"))
                put("tool_call_id", kotlinx.serialization.json.JsonPrimitive("c1"))
                put("name", kotlinx.serialization.json.JsonPrimitive("get_screen"))
                put("content", kotlinx.serialization.json.JsonPrimitive(verboseTree))
            }
        )
        ChatOrchestrator.compactOlderScreenToolMessages(apiMsgs)
        val compacted = apiMsgs[0]["content"]!!.jsonPrimitive.content
        assertTrue(compacted.contains("Earlier screen tree omitted"))
        assertTrue(compacted.length < verboseTree.length)

        // Scroll distance clamping
        ScrollConfig.setFraction(0.05f)
        assertEquals(ScrollConfig.MIN_FRACTION, ScrollConfig.distanceFraction, 0.001f)
        ScrollConfig.setFraction(1.5f)
        assertEquals(ScrollConfig.MAX_FRACTION, ScrollConfig.distanceFraction, 0.001f)
        ScrollConfig.setFraction(ScrollConfig.DEFAULT_FRACTION)

        // SavedAutomation serialization
        val auto = SavedAutomation(
            name = "Open Settings",
            prompt = "Open settings",
            steps = listOf(SavedAutomationStep("open_uri", "Open URI", """{"uri":"android.settings.SETTINGS"}"""))
        )
        val jsonCodec = kotlinx.serialization.json.Json { encodeDefaults = true }
        val encoded = jsonCodec.encodeToString(SavedAutomation.serializer(), auto)
        val decoded = jsonCodec.decodeFromString(SavedAutomation.serializer(), encoded)
        assertEquals("Open Settings", decoded.name)
        assertEquals(1, decoded.steps.size)
        assertEquals("open_uri", decoded.steps[0].toolName)

        // AutomationScheduler next trigger is always strictly in the future
        val now = System.currentTimeMillis()
        val nextTrigger = AutomationScheduler.computeNextTriggerEpochMs(hour = 9, minute = 30, nowEpochMs = now)
        assertTrue(nextTrigger > now)

        // DuckDuckGo URL unwrap
        val unwrapped = DuckDuckGoSearchService.unwrapDuckDuckGoURL("//duckduckgo.com/l/?uddg=https%3A%2F%2Fnovogence.com&rut=abc")
        assertEquals("https://novogence.com", unwrapped)
    }

    @Test
    fun officeDocumentParserHandlesCsvHtmlRtfAndDocx() {
        val mdTable = OfficeDocumentParser.parseDelimitedText("Name,Score\nAlice,95\n\"Bob, Jr\",88", ',')
        assertTrue(mdTable.contains("| Name | Score |"))
        assertTrue(mdTable.contains("| Bob, Jr | 88 |"))

        val stripped = OfficeDocumentParser.stripHTMLToText("<html><head><style>p{}</style></head><body><h1>Hello</h1><p>World &amp; Friends</p></body></html>")
        assertEquals("Hello\nWorld & Friends", stripped)

        val rtfText = OfficeDocumentParser.parseRTF("""{\rtf1\ansi Hello \par World}""")
        assertTrue(rtfText.contains("Hello") && rtfText.contains("World"))

        // Synthetic DOCX zip in-memory
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("word/document.xml"))
            zos.write("""<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>Hello DOCX</w:t></w:r></w:p></w:body></w:document>""".toByteArray())
            zos.closeEntry()
        }
        val docxOut = OfficeDocumentParser.parseDOCX(ByteArrayInputStream(baos.toByteArray()))
        assertEquals("Hello DOCX", docxOut)
    }

    @Test
    fun skillManagerParsesYamlFrontmatterAndSlashInvocation() {
        val md = """
            ---
            name: "Code Reviewer"
            description: "Reviews code for bugs and security issues"
            ---
            Always check edge cases and null safety.
        """.trimIndent()
        val skill = SkillManager.parseSkillMarkdown(md, "/skills/code-reviewer.md", "code-reviewer", true)
        assertEquals("Code Reviewer", skill.name)
        assertEquals("code-reviewer", skill.slug)
        assertEquals("Reviews code for bugs and security issues", skill.description)
        assertEquals("Always check edge cases and null safety.", skill.instructions)

        val match = SkillManager.extractSlashInvokedSkill("/code-reviewer Check this Kotlin function", listOf(skill))
        assertNotNull(match)
        assertEquals("code-reviewer", match?.first?.slug)
        assertEquals("Check this Kotlin function", match?.second)
    }

    @Test
    fun mcpStandardJsonImportExportAndSseParsing() {
        val raw = """
            {
              "mcpServers": {
                "remote-tools": {
                  "url": "http://192.168.1.50:8080/mcp",
                  "headers": { "Authorization": "Bearer secret" }
                }
              }
            }
        """.trimIndent()
        val servers = MCPServerConfig.importFromStandardJSON(raw)
        assertEquals(1, servers.size)
        assertEquals(MCPTransportType.http, servers[0].transport)
        assertEquals("http://192.168.1.50:8080/mcp", servers[0].url)
        assertEquals("Authorization", servers[0].headers[0].key)

        val exported = MCPServerConfig.exportToStandardJSON(servers)
        assertTrue(exported.contains("remote-tools"))

        val withBearer = MCPServerConfig(
            name = "auth-mcp",
            url = "https://mcp.example.com",
            bearerToken = "Bearer mcp-secret-123",
            headers = listOf(
                com.novogence.novobot.data.models.KeyValuePair(key = "X-Org", value = "novogence"),
                com.novogence.novobot.data.models.KeyValuePair(key = "authorization", value = "Basic stale")
            )
        )
        assertEquals("mcp-secret-123", withBearer.normalizedBearerToken)
        val effectiveHeaders = withBearer.buildRequestHeaders()
        assertEquals("novogence", effectiveHeaders["X-Org"])
        assertEquals("Bearer mcp-secret-123", effectiveHeaders["Authorization"])
        assertEquals(1, effectiveHeaders.keys.count { it.equals("Authorization", ignoreCase = true) })

        val bearerExported = MCPServerConfig.exportToStandardJSON(listOf(withBearer))
        assertTrue(bearerExported.contains("mcp-secret-123"))
        val bearerImported = MCPServerConfig.importFromStandardJSON(bearerExported)
        assertEquals(1, bearerImported.size)
        assertEquals("mcp-secret-123", bearerImported[0].normalizedBearerToken)

        val sse = "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":42,\"result\":{\"tools\":[]}}\n"
        val rpc = HTTPMCPTransport.extractRPCMessageFromSSE(sse, 42L)
        assertNotNull(rpc)
        assertTrue(rpc!!.containsKey("result"))
    }

    @Test
    fun markdownBlockParserParsesHeadingsCodeTablesAndQuotes() {
        val md = """
            # Title

            > Quoted text

            ```kotlin
            fun main() = println("Hi")
            ```

            | Col A | Col B |
            | --- | --- |
            | 1 | 2 |
        """.trimIndent()
        val blocks = MarkdownParser.parseBlocks(md)
        assertEquals(4, blocks.size)
        assertTrue(blocks[0] is MarkdownBlock.Heading)
        assertTrue(blocks[1] is MarkdownBlock.Blockquote)
        assertTrue(blocks[2] is MarkdownBlock.Code)
        assertTrue(blocks[3] is MarkdownBlock.Table)
    }

    @Test
    fun cleanGeneratedTitleHandlesReasoningModelsAndFormatting() {
        assertEquals(
            "Tracy California Weather Forecast",
            OpenAIClient.cleanGeneratedTitle("<think>Let me summarize the weather query.</think>\n\"Tracy California Weather Forecast.\"")
        )
        assertEquals(
            "Kotlin Coroutines Guide",
            OpenAIClient.cleanGeneratedTitle("Title: **Kotlin Coroutines Guide**")
        )
        assertEquals(null, OpenAIClient.cleanGeneratedTitle("<think>truncated reasoning without closing tag"))
        assertEquals(null, OpenAIClient.cleanGeneratedTitle("   "))
    }

    @Test
    fun apiErrorFormatterHandlesCloudflareHtmlJsonAndNetworkErrors() {
        val cf530Html = """
            <!DOCTYPE html>
            <html lang="en-US">
            <head><title>Origin DNS error | lm.example.com | Cloudflare</title></head>
            <body><div class="cf-error-details">Error 1033 Argo Tunnel error</div></body>
            </html>
        """.trimIndent()
        val msg530 = ApiErrorFormatter.formatHttpError(530, cf530Html, "text/html; charset=UTF-8")
        assertTrue(msg530.contains("530"))
        assertTrue(msg530.contains("Cloudflare"))
        assertTrue(!msg530.contains("<html") && !msg530.contains("<!DOCTYPE"))

        val cf502Html = "<!DOCTYPE html><html><head><title>502 Bad Gateway</title></head><body>Cloudflare Ray ID</body></html>"
        val msg502 = ApiErrorFormatter.formatHttpError(502, cf502Html, "text/html")
        assertTrue(msg502.contains("502") && msg502.contains("offline"))
        assertTrue(!msg502.contains("<"))

        val jsonErr = """{"error":{"message":"No models loaded in LM Studio","type":"invalid_request_error"}}"""
        val msgJson = ApiErrorFormatter.formatHttpError(400, jsonErr, "application/json")
        assertEquals("No models loaded in LM Studio (HTTP 400)", msgJson)

        val connectMsg = ApiErrorFormatter.formatThrowable(java.net.ConnectException("Failed to connect"))
        assertTrue(connectMsg.contains("Could not connect"))
    }

    @Test
    fun scrollContainerDetectorPicksVerticalListOverChipBarAndDetectsFooter() {
        val chipBar = UiNode(
            windowId = 1, path = listOf(0), className = "androidx.recyclerview.widget.RecyclerView",
            text = null, contentDescription = "Filter chips", hint = null, viewId = "chips",
            bounds = Bounds(0, 220, 1080, 340), scrollable = true, horizontal = true, moreAfter = true
        )
        val mainList = UiNode(
            windowId = 1, path = listOf(1), className = "androidx.recyclerview.widget.RecyclerView",
            text = null, contentDescription = null, hint = null, viewId = "results_list",
            bounds = Bounds(0, 350, 1080, 2200), scrollable = true, horizontal = false, moreAfter = true,
            children = listOf(
                UiNode(
                    windowId = 1, path = listOf(1, 0), className = "android.widget.TextView",
                    text = "Wireless Earbuds $29.99", contentDescription = null, hint = null, viewId = "item_0",
                    bounds = Bounds(20, 400, 1060, 560), clickable = true
                ),
                UiNode(
                    windowId = 1, path = listOf(1, 1), className = "android.widget.TextView",
                    text = "No more results", contentDescription = null, hint = null, viewId = "footer",
                    bounds = Bounds(20, 2050, 1060, 2140)
                )
            )
        )
        val screen = TreeCompressor.compress(
            ScreenSnapshot(
                packageName = "com.example.shop",
                displayWidth = 1080,
                displayHeight = 2400,
                roots = listOf(
                    UiNode(
                        windowId = 1, path = emptyList(), className = "android.widget.FrameLayout",
                        text = null, contentDescription = null, hint = null, viewId = null,
                        bounds = Bounds(0, 0, 1080, 2400),
                        children = listOf(chipBar, mainList)
                    )
                )
            )
        )

        val primary = ScrollContainerDetector.findPrimaryVerticalContainer(screen)
        assertNotNull(primary)
        assertEquals("results_list", primary!!.second.viewId)

        val horiz = ScrollContainerDetector.findTopHorizontalBars(screen)
        assertEquals(1, horiz.size)
        assertEquals("chips", horiz[0].second.viewId)
        assertTrue(ScrollContainerDetector.hasEndOfListFooter(screen))
    }

    @Test
    fun taskMemoryDeduplicatesCanonicalizesAndTracksBackStack() {
        val memory = TaskMemory()
        val added1 = memory.recordItems(
            listOf(
                ExtractedItem("", "Sponsored  Wireless   Earbuds", "", price = null, sourceScreen = "com.shop"),
                ExtractedItem("", "Wireless Earbuds $29.99", "", price = "$29.99", subtitle = "4.5 stars", sourceScreen = "com.shop")
            )
        )
        assertEquals(1, added1)
        assertEquals(1, memory.itemCount)
        assertEquals("$29.99", memory.items.first().price)
        assertTrue(memory.items.first().isSponsored)

        val screen = TreeCompressor.compress(
            ScreenSnapshot(
                packageName = "com.shop", displayWidth = 1080, displayHeight = 2400,
                roots = listOf(
                    UiNode(
                        windowId = 1, path = listOf(0), className = "android.widget.TextView",
                        text = "Search Results", contentDescription = null, hint = null, viewId = null,
                        bounds = Bounds(20, 200, 600, 300)
                    )
                )
            )
        )
        memory.noteScrollStep("down")
        memory.noteScrollStep("down")
        memory.pushBackStack(screen)
        memory.noteScrollStep("down")
        val popped = memory.popBackStack()
        assertNotNull(popped)
        assertEquals(2, popped!!.scrollOffsetSteps)
        assertEquals(2, memory.currentScrollOffset)

        val summary = memory.compactLedgerSummary()
        assertTrue(summary.contains("TaskMemory Ledger: 1 unique item"))
        assertTrue(summary.contains("Wireless Earbuds"))
    }

    @Test
    fun controlDiscoveryRanksTooltipOverflowAmbiguousHeaderAndCachesPath() {
        ControlDiscovery.clearCache()
        val screen = TreeCompressor.compress(
            ScreenSnapshot(
                packageName = "com.shop", displayWidth = 1080, displayHeight = 2400,
                roots = listOf(
                    UiNode(
                        windowId = 1, path = emptyList(), className = "android.widget.FrameLayout",
                        text = null, contentDescription = null, hint = null, viewId = null,
                        bounds = Bounds(0, 0, 1080, 2400),
                        children = listOf(
                            UiNode(
                                windowId = 1, path = listOf(0), className = "android.widget.ImageButton",
                                text = null, contentDescription = null, hint = null, viewId = "btn_sort",
                                tooltipText = "Sort by price", bounds = Bounds(700, 120, 860, 240), clickable = true
                            ),
                            UiNode(
                                windowId = 1, path = listOf(1), className = "android.widget.ImageButton",
                                text = null, contentDescription = "More options", hint = null, viewId = "btn_more",
                                bounds = Bounds(920, 120, 1060, 240), clickable = true
                            )
                        )
                    )
                )
            )
        )

        val ranked = ControlDiscovery.rankSortFilterCandidates(screen, "sort")
        assertTrue(ranked.isNotEmpty())
        assertEquals("btn_sort", ranked.first().node.viewId)

        val overflow = ControlDiscovery.findOverflowCandidate(screen)
        assertNotNull(overflow)
        assertEquals("btn_more", overflow!!.node.viewId)

        ControlDiscovery.cachePath(
            CachedControlPath("com.shop", "sort", DiscoveryStrategy.DIRECT_NODE, "Sort by price", "btn_sort", "android.widget.ImageButton")
        )
        val cached = ControlDiscovery.getCachedPath("com.shop", "sort")
        assertNotNull(cached)
        assertEquals(DiscoveryStrategy.DIRECT_NODE, cached!!.strategy)

        // Icon-only header detection
        val iconOnly = TreeCompressor.compress(
            ScreenSnapshot(
                packageName = "com.canvas", displayWidth = 1080, displayHeight = 2400,
                roots = listOf(
                    UiNode(
                        windowId = 1, path = listOf(0), className = "android.view.View",
                        text = null, contentDescription = null, hint = null, viewId = null,
                        bounds = Bounds(900, 100, 1040, 200), clickable = true
                    )
                )
            )
        )
        assertTrue(ControlDiscovery.hasAmbiguousHeader(iconOnly))
    }

    @Test
    fun treeCompressorPrunesEmptyAndDuplicateWrappers() {
        val dupChild = UiNode(
            windowId = 1, path = listOf(0, 0), className = "android.widget.TextView",
            text = "Buy Now", contentDescription = null, hint = null, viewId = "buy_text",
            bounds = Bounds(100, 500, 400, 620), clickable = true
        )
        val dupParent = UiNode(
            windowId = 1, path = listOf(0), className = "android.widget.FrameLayout",
            text = "Buy Now", contentDescription = null, hint = null, viewId = "buy_wrap",
            bounds = Bounds(100, 500, 400, 620), clickable = true, children = listOf(dupChild)
        )
        val emptyWrap = UiNode(
            windowId = 1, path = listOf(1), className = "android.widget.LinearLayout",
            text = null, contentDescription = null, hint = null, viewId = "empty_wrap",
            bounds = Bounds(0, 700, 1080, 900), clickable = true,
            children = listOf(
                UiNode(
                    windowId = 1, path = listOf(1, 0), className = "android.view.View",
                    text = null, contentDescription = null, hint = null, viewId = null,
                    bounds = Bounds(10, 710, 100, 780)
                )
            )
        )
        val screen = TreeCompressor.compress(
            ScreenSnapshot(
                packageName = "com.shop", displayWidth = 1080, displayHeight = 2400,
                roots = listOf(dupParent, emptyWrap)
            )
        )
        assertEquals(1, screen.elements.size)
        assertEquals("Buy Now", screen.fullLabels.values.first())
    }

    @Test
    fun chatOrchestratorPreservesLedgerOnCompactionAndRecoversXmlToolCalls() {
        val ledgerMsg = "scroll_and_collect finished: total_unique=2\nTaskMemory Ledger: 2 unique items\n  1. Item A\n  2. Item B\n--- CURRENT VISIBLE SCREEN ---\n" +
            (1..20).joinToString("\n") { "[$it] TextView \"Row $it\" clickable (500,${it * 80})" }
        val apiMsgs = mutableListOf(
            kotlinx.serialization.json.buildJsonObject {
                put("role", kotlinx.serialization.json.JsonPrimitive("tool"))
                put("tool_call_id", kotlinx.serialization.json.JsonPrimitive("c1"))
                put("name", kotlinx.serialization.json.JsonPrimitive("scroll_and_collect"))
                put("content", kotlinx.serialization.json.JsonPrimitive(ledgerMsg))
            }
        )
        ChatOrchestrator.compactOlderScreenToolMessages(apiMsgs)
        val compacted = apiMsgs[0]["content"]!!.jsonPrimitive.content
        assertTrue(compacted.contains("TaskMemory Ledger: 2 unique items"))
        assertTrue(compacted.contains("1. Item A"))
        assertTrue(compacted.contains("Earlier screen tree omitted"))

        val leaked = "Checking below\n<tool_call>\n<function=scroll\n</parameter>\n<parameter=direction>\ndown\n</parameter>\n</function>\n</tool_call>"
        val recovered = ChatOrchestrator.extractXmlToolCalls(leaked)
        assertEquals(1, recovered.size)
        assertEquals("scroll", recovered[0].name)
        assertTrue(recovered[0].arguments.contains("down"))
        assertEquals("Checking below", ChatOrchestrator.stripToolCallTags(leaked))
    }

    @Test
    fun savedAutomationPersistsRunContextAndSupportsLegacyJson() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val original = SavedAutomation(
            id = "auto-1",
            name = "Price Check",
            prompt = "List all prices on screen",
            steps = listOf(SavedAutomationStep("open_app", "Open App", """{"package":"com.example"}""")),
            skillIDs = listOf("skill-shopping", "skill-summary"),
            webSearchEnabled = true,
            activeMCPServerIDs = listOf("mcp-1"),
            hasSavedRunContext = true
        )
        val encoded = json.encodeToString(SavedAutomation.serializer(), original)
        val decoded = json.decodeFromString(SavedAutomation.serializer(), encoded)
        assertEquals(listOf("skill-shopping", "skill-summary"), decoded.skillIDs)
        assertEquals(true, decoded.webSearchEnabled)
        assertEquals(listOf("mcp-1"), decoded.activeMCPServerIDs)
        assertEquals(true, decoded.hasSavedRunContext)

        val legacyJson = """{"id":"legacy-1","name":"Old Auto","prompt":"Check orders","steps":[]}"""
        val legacy = json.decodeFromString(SavedAutomation.serializer(), legacyJson)
        assertEquals(emptyList<String>(), legacy.skillIDs)
        assertEquals(false, legacy.webSearchEnabled)
        assertEquals(emptyList<String>(), legacy.activeMCPServerIDs)
        assertEquals(false, legacy.hasSavedRunContext)

        assertTrue(
            com.novogence.novobot.phoneuse.agent.PhoneUsePrompt.INSTRUCTIONS.contains(
                "do NOT stop at the initial screen just because one or more items are already visible"
            )
        )
    }

    @Test
    fun scrollCollectDirectionDefaultsToDownAndClarifiesViewportSemantics() {
        val exec = com.novogence.novobot.phoneuse.agent.PhoneUseToolExecutor.Companion
        assertEquals("down", exec.resolveScrollCollectDirection(null))
        assertEquals("down", exec.resolveScrollCollectDirection(""))
        assertEquals("down", exec.resolveScrollCollectDirection("   "))
        assertEquals("down", exec.resolveScrollCollectDirection("swipe_up"))
        assertEquals("down", exec.resolveScrollCollectDirection("DOWN"))
        assertEquals("up", exec.resolveScrollCollectDirection("up"))
        assertEquals("right", exec.resolveScrollCollectDirection(" right "))
        assertEquals("left", exec.resolveScrollCollectDirection("left"))

        val scrollCollectSchema = exec.toolSchemas.first { it.name == "scroll_and_collect" }
        val dirDesc = scrollCollectSchema.parameters.jsonObject["properties"]!!.jsonObject["direction"]!!.jsonObject["description"]!!.jsonPrimitive.content
        assertTrue(dirDesc.contains("BELOW"))
        assertTrue(dirDesc.contains("NOT finger swipe direction"))
    }

    @Test
    fun skillsUsedFooterAndManualFocusRetryConstants() {
        assertEquals(3, com.novogence.novobot.phoneuse.agent.PhoneUseToolExecutor.MANUAL_FOCUS_RETRY_LIMIT)
        assertEquals(15, com.novogence.novobot.phoneuse.agent.PhoneUseToolExecutor.MANUAL_FOCUS_AUTO_RESUME_SECONDS)

        assertEquals(
            "Skills used: None",
            com.novogence.novobot.viewmodel.AppViewModel.formatSkillsUsedLine(emptyList())
        )
        val s1 = SkillDefinition(id = "1", slug = "shop", name = "Shopping", description = "Shop", instructions = "Compare prices", filePath = "/shop.md", isManaged = true)
        val s2 = SkillDefinition(id = "2", slug = "sum", name = "Summarizer", description = "Sum", instructions = "Be brief", filePath = "/sum.md", isManaged = true)
        assertEquals(
            "Skills used: Shopping, Summarizer",
            com.novogence.novobot.viewmodel.AppViewModel.formatSkillsUsedLine(listOf(s1, s2))
        )

        val footer = "_Skills used: Shopping_"
        assertEquals(footer, com.novogence.novobot.viewmodel.AppViewModel.appendFooterOnce("", footer))
        assertEquals("Done.\n\n$footer", com.novogence.novobot.viewmodel.AppViewModel.appendFooterOnce("Done.", footer))
        assertEquals("Done.\n\n$footer", com.novogence.novobot.viewmodel.AppViewModel.appendFooterOnce("Done.\n\n$footer", footer))
    }

    @Test
    fun appConfigDoubleTapNewChatSettingRoundTripsAndDefaultsTrue() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val legacy = json.decodeFromString(com.novogence.novobot.data.models.AppConfig.serializer(), "{}")
        assertEquals(true, legacy.doubleTapNewChatEnabled)

        val disabled = legacy.copy(doubleTapNewChatEnabled = false)
        val encoded = json.encodeToString(com.novogence.novobot.data.models.AppConfig.serializer(), disabled)
        val decoded = json.decodeFromString(com.novogence.novobot.data.models.AppConfig.serializer(), encoded)
        assertEquals(false, decoded.doubleTapNewChatEnabled)
    }

    @Test
    fun scrollContainerDetectorRecognizesTopAndBottomBoundaries() {
        val atBottom = UiNode(
            windowId = 1, path = listOf(0), className = "androidx.recyclerview.widget.RecyclerView",
            text = null, contentDescription = null, hint = null, viewId = null,
            bounds = Bounds(0, 200, 1080, 2200), scrollable = true, moreBefore = true, moreAfter = false
        )
        val atTop = atBottom.copy(moreBefore = false, moreAfter = true)
        val middle = atBottom.copy(moreBefore = true, moreAfter = true)
        val unknownFlags = atBottom.copy(moreBefore = false, moreAfter = false)

        assertTrue(ScrollContainerDetector.isAtScrollBoundary(atBottom, "down"))
        assertEquals(false, ScrollContainerDetector.isAtScrollBoundary(atBottom, "up"))
        assertTrue(ScrollContainerDetector.isAtScrollBoundary(atTop, "up"))
        assertEquals(false, ScrollContainerDetector.isAtScrollBoundary(atTop, "down"))
        assertEquals(false, ScrollContainerDetector.isAtScrollBoundary(middle, "down"))
        assertEquals(false, ScrollContainerDetector.isAtScrollBoundary(middle, "up"))
        assertEquals(false, ScrollContainerDetector.isAtScrollBoundary(unknownFlags, "down"))
        assertEquals("bottom", ScrollContainerDetector.boundaryLabel("down"))
        assertEquals("top", ScrollContainerDetector.boundaryLabel("up"))
    }

    @Test
    fun appConfigManualFocusDialogDefaultsFalseAndRoundTrips() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val legacy = json.decodeFromString(com.novogence.novobot.data.models.AppConfig.serializer(), "{}")
        assertEquals(false, legacy.manualFocusDialogEnabled)

        val enabled = legacy.copy(manualFocusDialogEnabled = true)
        val encoded = json.encodeToString(com.novogence.novobot.data.models.AppConfig.serializer(), enabled)
        val decoded = json.decodeFromString(com.novogence.novobot.data.models.AppConfig.serializer(), encoded)
        assertEquals(true, decoded.manualFocusDialogEnabled)
    }

    @Test
    fun linkUtilsExtractsPlainAndJsonEscapedOAuthUrls() {
        val linkUtils = com.novogence.novobot.ui.components.LinkUtils
        val payload = """
            {"auth_url":"https:\/\/accounts.example.com\/oauth\/authorize?client_id=novobot\u0026scope=mcp",
             "reason":"Visit https://mcp.example.com/auth\u002fstart\nThen approve",
             "docs":"See https://novogence.com/docs.",
             "bad":"javascript:alert(1)"}
        """.trimIndent()
        val urls = linkUtils.extractHttpUrls(payload)
        assertEquals(
            listOf(
                "https://accounts.example.com/oauth/authorize?client_id=novobot&scope=mcp",
                "https://mcp.example.com/auth/start",
                "https://novogence.com/docs"
            ),
            urls
        )
        assertTrue(linkUtils.isOAuthOrAuthUrl(urls[0]))
        assertTrue(linkUtils.isOAuthOrAuthUrl(urls[1]))
        assertEquals(false, linkUtils.isOAuthOrAuthUrl(urls[2]))

        val merged = com.novogence.novobot.phoneuse.agent.PhoneUseToolExecutor.resolveLoginAuthUrls(
            reason = "Google authentication is required to access Google Drive.",
            explicitUrl = "https://developers.google.com/identity/sign-in/web",
            observedAuthUrls = listOf("https://accounts.google.com/o/oauth2/v2/auth?client_id=123&amp;scope=drive")
        )
        assertEquals(listOf("https://accounts.google.com/o/oauth2/v2/auth?client_id=123&scope=drive"), merged)
        assertTrue(linkUtils.isOAuthOrAuthUrl(merged[0]))

        val docsOnly = com.novogence.novobot.phoneuse.agent.PhoneUseToolExecutor.resolveLoginAuthUrls(
            reason = "Sign in (https://developers.google.com/identity/scopes).",
            explicitUrl = "https://developers.google.com/identity/sign-in",
            observedAuthUrls = emptyList()
        )
        assertEquals(emptyList<String>(), docsOnly)

        val formatted = """{"url":"https://auth.example.com/oauth?a=1\u0026b=2\u0022} **https://example.com/login**""".trimIndent()
        val extracted = linkUtils.extractHttpUrls(formatted)
        assertEquals(listOf("https://auth.example.com/oauth?a=1&b=2", "https://example.com/login"), extracted)

        val rpcErr = """{"code":-32001,"message":"Authentication required","data":{"auth_url":"https://accounts.google.com/o/oauth2/v2/auth?client_id=abc&scope=drive"}}"""
        val preserved = HTTPMCPTransport.appendPreservedAuthUrls("Authentication required", listOf(rpcErr))
        assertTrue(preserved.contains("Auth URL: https://accounts.google.com/o/oauth2/v2/auth?client_id=abc&scope=drive"))
    }

    @Test
    fun appConfigCompletionSoundDefaultsNullAndRoundTrips() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val legacy = json.decodeFromString(com.novogence.novobot.data.models.AppConfig.serializer(), "{}")
        assertEquals(null, legacy.completionSoundUri)
        assertEquals(null, legacy.completionSoundTitle)

        val custom = legacy.copy(
            completionSoundUri = "content://media/internal/audio/media/42",
            completionSoundTitle = "Chime"
        )
        val encoded = json.encodeToString(com.novogence.novobot.data.models.AppConfig.serializer(), custom)
        val decoded = json.decodeFromString(com.novogence.novobot.data.models.AppConfig.serializer(), encoded)
        assertEquals("content://media/internal/audio/media/42", decoded.completionSoundUri)
        assertEquals("Chime", decoded.completionSoundTitle)
    }

    @Test
    fun sseParserAndStatsLineParseUsageTimingsAndSeparatedTokens() {
        val usageLine = """data: {"id":"1","choices":[],"usage":{"prompt_tokens":120,"completion_tokens":200,"completion_tokens_details":{"reasoning_tokens":130}}}"""
        val usageDelta = OpenAISSEParser.parseLine(usageLine)
        assertNotNull(usageDelta)
        assertEquals(120, usageDelta!!.usageStats?.promptTokens)
        assertEquals(200, usageDelta.usageStats?.completionTokens)
        assertEquals(130, usageDelta.usageStats?.reasoningTokens)

        val timingLine = """data: {"id":"2","choices":[{"index":0,"delta":{},"finish_reason":"stop"}],"timings":{"prompt_n":120,"prompt_per_second":512.4,"predicted_n":200,"predicted_per_second":48.6}}"""
        val timingDelta = OpenAISSEParser.parseLine(timingLine)
        assertNotNull(timingDelta)
        assertEquals(512.4, timingDelta!!.usageStats!!.prefillTokensPerSec!!, 0.01)
        assertEquals(48.6, timingDelta.usageStats!!.decodeTokensPerSec!!, 0.01)

        val stats = com.novogence.novobot.data.models.MessageStats(
            promptTokens = 120,
            reasoningTokens = 130,
            outputTokens = 70,
            completionTokens = 200,
            prefillTokensPerSec = 512.4,
            decodeTokensPerSec = 48.6,
            tokensEstimated = false
        )
        val line = com.novogence.novobot.ui.chat.formatMessageStatsLine(stats)
        assertEquals("Reasoning: 130 tok · Output: 70 tok · Prefill: 512.4 tok/s · Decode: 48.6 tok/s", line)
    }

    @Test
    fun appConfigDefaultSourceAndDestinationDirsDefaultAndRoundTrip() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val legacy = json.decodeFromString(com.novogence.novobot.data.models.AppConfig.serializer(), "{}")
        assertEquals("/storage/emulated/0/Download", legacy.defaultSourceDir)
        assertEquals("/storage/emulated/0/Download", legacy.defaultDestinationDir)

        val custom = legacy.copy(
            defaultSourceDir = "/storage/emulated/0/Documents/Work/",
            defaultDestinationDir = "/storage/emulated/0/Documents/Exports/"
        ).normalized()
        assertEquals("/storage/emulated/0/Documents/Work", custom.defaultSourceDir)
        assertEquals("/storage/emulated/0/Documents/Exports", custom.defaultDestinationDir)
        val encoded = json.encodeToString(com.novogence.novobot.data.models.AppConfig.serializer(), custom)
        val decoded = json.decodeFromString(com.novogence.novobot.data.models.AppConfig.serializer(), encoded)
        assertEquals("/storage/emulated/0/Documents/Work", decoded.defaultSourceDir)
        assertEquals("/storage/emulated/0/Documents/Exports", decoded.defaultDestinationDir)
    }

    @Test
    fun localFilePathResolutionListingAndSecurityBoundaries() {
        val utils = com.novogence.novobot.services.LocalFileUtils
        val tempRoot = java.nio.file.Files.createTempDirectory("novobot_local_test_").toFile()
        try {
            val subDir = java.io.File(tempRoot, "reports")
            subDir.mkdirs()
            val alpha = java.io.File(tempRoot, "alpha.txt").apply { writeText("hello") }
            java.io.File(subDir, "q4.md").apply { writeText("# Q4") }

            // Relative filename and subpath
            assertEquals(alpha.canonicalFile, utils.resolveTargetFile(tempRoot.path, null, "alpha.txt").getOrThrow())
            assertEquals(
                java.io.File(subDir, "q4.md").canonicalFile,
                utils.resolveTargetFile(tempRoot.path, "reports/q4.md", null).getOrThrow()
            )
            // Direct absolute path inside defaultSourceDir
            assertEquals(alpha.canonicalFile, utils.resolveTargetFile(tempRoot.path, alpha.absolutePath, null).getOrThrow())
            // Traversal & outside paths rejected
            assertTrue(utils.resolveTargetFile(tempRoot.path, "../outside.txt", null).isFailure)
            assertTrue(utils.resolveTargetFile(tempRoot.path, "/etc/passwd", null).isFailure)

            // Directory listing orders dirs first, then files case-insensitively
            val listing = utils.listDirectory(tempRoot, tempRoot).getOrThrow()
            assertEquals(2, listing.entries.size)
            assertTrue(listing.entries[0].isDirectory)
            assertEquals("reports", listing.entries[0].relativePath)
            assertEquals("alpha.txt", listing.entries[1].relativePath)
            val formatted = utils.formatDirectoryListing(listing)
            assertTrue(formatted.contains("[DIR]  reports/"))
            assertTrue(formatted.contains("[FILE] alpha.txt"))

            // Subfolder & download filename sanitization
            assertEquals("NovoBot/2026", utils.sanitizeSubfolder("/NovoBot/2026/"))
            assertEquals("report.pdf", utils.sanitizeDownloadFilename("dir/report", "pdf"))
            assertEquals("notes.md", utils.sanitizeDownloadFilename("notes", "markdown"))
            assertTrue(
                runCatching { utils.sanitizeSubfolder("../escape") }.exceptionOrNull() is SecurityException
            )
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun localFileTextAndPdfExtractionAndRoutingHelpers() {
        val utils = com.novogence.novobot.services.LocalFileUtils
        val dummyPdf: (ByteArray) -> com.novogence.novobot.services.PdfReadResult = {
            com.novogence.novobot.services.PdfReadResult("Unused", 1)
        }

        // .txt (with UTF-8 BOM), .md, .csv, .json
        val txtRes = utils.extractContent("notes.txt", "\uFEFFHello local world".toByteArray(), pdfExtractor = dummyPdf)
        assertEquals("Hello local world", txtRes.text)
        assertEquals("text/plain", txtRes.mimeType)

        val mdRes = utils.extractContent("readme.md", "# Title\n- item".toByteArray(), maxChars = 600, pdfExtractor = dummyPdf)
        assertEquals("text/markdown", mdRes.mimeType)
        assertTrue(mdRes.text.contains("# Title"))

        val csvRes = utils.extractContent("data.csv", "a,b\n1,2".toByteArray(), pdfExtractor = dummyPdf)
        assertEquals("text/csv", csvRes.mimeType)
        assertTrue(csvRes.text.contains("1"))

        val jsonRes = utils.extractContent("meta.json", """{"ok":true}""".toByteArray(), pdfExtractor = dummyPdf)
        assertEquals("application/json", jsonRes.mimeType)
        assertEquals("""{"ok":true}""", jsonRes.text)

        // Truncation cap enforcement
        val longText = "A".repeat(1200)
        val truncRes = utils.extractContent("long.txt", longText.toByteArray(), maxChars = 500, pdfExtractor = dummyPdf)
        assertTrue(truncRes.truncated)
        assertEquals(1200, truncRes.originalCharCount)
        assertTrue(truncRes.text.contains("Truncated at 500 of 1200"))

        // Text PDF vs scanned/image-only PDF status reporting
        val textPdf = utils.extractContent("digital.pdf", byteArrayOf(1, 2, 3)) {
            com.novogence.novobot.services.PdfReadResult(
                text = "Quarterly revenue grew by 18% year over year across all segments.",
                pageCount = 2,
                rawTextLength = 65,
                scannedPageCount = 0,
                ocrApplied = false
            )
        }
        assertEquals(false, textPdf.isScannedOrImageOnly)
        assertEquals(2, textPdf.pageCount)
        assertTrue(textPdf.pdfStatus!!.startsWith("text_pdf"))

        val scannedEmpty = utils.extractContent("scan_empty.pdf", byteArrayOf(1, 2, 3)) {
            com.novogence.novobot.services.PdfReadResult(
                text = "",
                pageCount = 3,
                rawTextLength = 0,
                scannedPageCount = 3,
                ocrApplied = false
            )
        }
        assertTrue(scannedEmpty.isScannedOrImageOnly)
        assertEquals(false, scannedEmpty.supportedText)
        assertTrue(scannedEmpty.pdfStatus!!.contains("scanned_or_image_only"))

        val scannedOcr = utils.extractContent("scan_ocr.pdf", byteArrayOf(1, 2, 3)) {
            com.novogence.novobot.services.PdfReadResult(
                text = "Invoice #4821 Total $199.00",
                pageCount = 1,
                rawTextLength = 0,
                scannedPageCount = 1,
                ocrApplied = true
            )
        }
        assertTrue(scannedOcr.isScannedOrImageOnly)
        assertTrue(scannedOcr.supportedText)
        assertTrue(scannedOcr.pdfStatus!!.contains("on-device OCR applied"))

        // Loopback URL guard + base64 round-trip + Markdown PDF line styling
        assertTrue(utils.isLoopbackOrUnreachableUrl("http://localhost:8000/export/123"))
        assertTrue(utils.isLoopbackOrUnreachableUrl("http://127.0.0.1:8080/file.pdf"))
        assertTrue(utils.isLoopbackOrUnreachableUrl("http://[::1]:3000/doc"))
        assertEquals(false, utils.isLoopbackOrUnreachableUrl("https://novogence.com/docs"))

        val encoded = utils.encodeBase64Payload("NovoBot".toByteArray())
        assertEquals("NovoBot", String(utils.decodeBase64Payload("data:text/plain;base64,$encoded")))

        val styled = utils.buildPdfStyledLines("# Heading\n- bullet\n```\ncode\n```", isMarkdown = true)
        assertEquals(com.novogence.novobot.services.PdfLineStyle.H1, styled[0].style)
        assertEquals(com.novogence.novobot.services.PdfLineStyle.BULLET, styled[1].style)
        assertEquals(com.novogence.novobot.services.PdfLineStyle.CODE, styled[2].style)

        // SAF OpenDocumentTree URI -> filesystem path & relative path helpers
        assertEquals(
            "/storage/emulated/0/Download",
            utils.resolveTreeUriToPath("content://com.android.externalstorage.documents/tree/primary%3ADownload")
        )
        assertEquals(
            "/storage/emulated/0/Documents/Work Files",
            utils.resolveTreeUriToPath("content://com.android.externalstorage.documents/tree/primary%3ADocuments%2FWork%20Files")
        )
        assertEquals(
            "/storage/emulated/0/Documents/Notes",
            utils.resolveTreeUriToPath("content://com.android.externalstorage.documents/tree/home%3ANotes")
        )
        assertEquals(
            "/storage/1234-5678/Backups",
            utils.resolveTreeUriToPath("content://com.android.externalstorage.documents/tree/1234-5678%3ABackups")
        )
        assertEquals(
            "/storage/emulated/0/Download",
            utils.resolveTreeUriToPath("content://com.android.providers.downloads.documents/tree/downloads")
        )
        assertEquals(
            null,
            utils.resolveTreeUriToPath("content://com.android.externalstorage.documents/tree/primary%3A..%2Fsecret")
        )
        assertEquals("", utils.relativePathUnder("/storage/emulated/0/Download", "/storage/emulated/0/Download/"))
        assertEquals("NovoBot", utils.relativePathUnder("/storage/emulated/0/Download", "/storage/emulated/0/Download/NovoBot"))
        assertEquals(null, utils.relativePathUnder("/storage/emulated/0/Download", "/storage/emulated/0/Documents"))

        // Schema checks
        val names = utils.toolSchemas.map { it.name }.toSet()
        assertEquals(
            setOf("read_local_file", "save_to_destination", "upload_local_file_to_drive", "download_drive_file_to_local"),
            names
        )
        assertTrue(utils.isLocalFileTool("save_to_destination"))
        assertTrue(utils.isLocalFileTool("save_to_downloads"))
        assertTrue(utils.isLocalFileTool("upload_local_file_to_drive"))
        assertTrue(utils.isLocalFileTool("download_drive_file_to_local"))
        val readProps = utils.toolSchemas.first { it.name == "read_local_file" }.parameters.jsonObject["properties"]!!.jsonObject
        assertTrue(readProps.containsKey("path"))
        assertTrue(readProps.containsKey("filename"))
        assertTrue(readProps.containsKey("listDir"))
        assertTrue(readProps.containsKey("uri"))
        assertTrue(readProps.containsKey("maxChars"))
        assertTrue(readProps.containsKey("returnBase64"))
        val saveProps = utils.toolSchemas.first { it.name == "save_to_destination" }.parameters.jsonObject["properties"]!!.jsonObject
        assertTrue(saveProps.containsKey("filename"))
        assertTrue(saveProps.containsKey("content"))
        assertTrue(saveProps.containsKey("base64"))
        val uploadProps = utils.toolSchemas.first { it.name == "upload_local_file_to_drive" }.parameters.jsonObject["properties"]!!.jsonObject
        assertTrue(uploadProps.containsKey("path"))
        assertTrue(uploadProps.containsKey("filename"))
        assertTrue(uploadProps.containsKey("uri"))
        assertTrue(uploadProps.containsKey("driveFileName"))
        assertTrue(uploadProps.containsKey("mimeType"))
    }

    @Test
    fun remoteMcpUploadGuardBlocksAndroidPathsAndGuidesBinaryUploads() {
        val utils = com.novogence.novobot.services.LocalFileUtils

        // Block Android local paths / URIs in remote MCP tool arguments
        assertEquals(
            "/storage/emulated/0/Download/report.pdf",
            utils.detectAndroidLocalPathInJson("""{"file_name":"report.pdf","file_path":"/storage/emulated/0/Download/report.pdf"}""")
        )
        assertEquals(
            "file:///storage/emulated/0/Download/report.pdf",
            utils.detectAndroidLocalPathInJson("""{"fileUrl":"file:///storage/emulated/0/Download/report.pdf"}""")
        )
        assertEquals(
            "content://media/external/downloads/42",
            utils.detectAndroidLocalPathInJson("""{"uri":"content://media/external/downloads/42"}""")
        )
        assertEquals(
            "/sdcard/Download/notes.txt",
            utils.detectAndroidLocalPathInJson("""{"source":"/sdcard/Download/notes.txt"}""")
        )

        // Allow normal remote URLs and multi-line prose mentioning a path
        assertEquals(
            null,
            utils.detectAndroidLocalPathInJson("""{"file_name":"notes.txt","content":"File summary:\nSaved locally at /storage/emulated/0/Download/notes.txt"}""")
        )
        assertEquals(
            null,
            utils.detectAndroidLocalPathInJson("""{"fileUrl":"https://drive.google.com/file/d/abc/view"}""")
        )

        // Schema inline base64 detection + actionable guidance
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val textOnlySchema = json.parseToJsonElement(
            """{"type":"object","properties":{"file_name":{"type":"string"},"content":{"type":"string","description":"Plain text content"}}}"""
        ) as kotlinx.serialization.json.JsonObject
        val binarySchema = json.parseToJsonElement(
            """{"type":"object","properties":{"file_name":{"type":"string"},"content_base64":{"type":"string","description":"Base64 encoded file bytes"}}}"""
        ) as kotlinx.serialization.json.JsonObject
        assertEquals(false, utils.schemaAcceptsInlineBinary(textOnlySchema))
        assertTrue(utils.schemaAcceptsInlineBinary(binarySchema))

        val textErr = utils.buildRemotePathBlockedMessage("create_drive_file", "/storage/emulated/0/Download/a.pdf", acceptsInlineBinary = false)
        assertTrue(textErr.contains("upload_local_file_to_drive"))
        assertTrue(textErr.contains("create_drive_file"))
        assertTrue(textErr.contains("broken `.pdf`"))

        val binErr = utils.buildRemotePathBlockedMessage("create_drive_file", "/storage/emulated/0/Download/a.pdf", acceptsInlineBinary = true)
        assertTrue(binErr.contains("upload_local_file_to_drive"))
        assertTrue(binErr.contains("without passing `base64_content` through the LLM"))

        val instructions = utils.buildRoutingInstructions("/storage/emulated/0/Download", "/storage/emulated/0/Download", true, "/NovoBot/")
        assertTrue(instructions.contains("NEVER pass Android local file paths"))
        assertTrue(instructions.contains("upload_local_file_to_drive"))
        assertTrue(instructions.contains("NEVER call `read_local_file(returnBase64 = true)` to upload files"))
        assertTrue(instructions.contains("NEVER call `create_drive_file` directly for local Android files"))
        assertTrue(instructions.contains("user_google_email"))
        assertTrue(instructions.contains("file_name"))
        assertTrue(instructions.contains("content_mime_type"))
        assertTrue(instructions.contains("base64_content"))
        assertTrue(instructions.contains("Configured Default Google Drive Folder: `NovoBot`"))
        assertTrue(instructions.contains("injects this folder's Drive `folder_id`"))
        assertTrue(instructions.contains("download_drive_file_to_local"))
        assertTrue(instructions.contains("NEVER claim upload success"))
    }

    @Test
    fun createDriveFileValidatorEnforcesMimeTypeStripsDataPrefixAndFlagsPartialErrors() {
        val utils = com.novogence.novobot.services.LocalFileUtils
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

        // Tool name matching
        assertTrue(utils.isCreateDriveFileTool("create_drive_file"))
        assertTrue(utils.isCreateDriveFileTool("workspace_mcp__create_drive_file"))
        assertEquals(false, utils.isCreateDriveFileTool("read_local_file"))

        // Block missing or blank file_name (even without base64_content)
        val missingFileName = utils.validateAndSanitizeCreateDriveFileArgs(
            """{"content":"Hello world"}"""
        )
        assertNotNull(missingFileName.blockedError)
        val missingFnJson = json.parseToJsonElement(missingFileName.blockedError!!).jsonObject
        assertEquals("blocked", missingFnJson["status"]!!.jsonPrimitive.content)
        assertEquals("validation_failed", missingFnJson["error"]!!.jsonPrimitive.content)
        assertTrue(missingFnJson["missing_fields"]!!.toString().contains("file_name"))
        assertTrue(missingFnJson["required_fields"]!!.toString().contains("user_google_email"))

        // Block both missing file_name and missing content_mime_type together
        val missingBoth = utils.validateAndSanitizeCreateDriveFileArgs(
            """{"file_name":"   ","base64_content":"data:application/pdf;base64,JVBERi0xLjQ="}"""
        )
        assertNotNull(missingBoth.blockedError)
        val missingBothJson = json.parseToJsonElement(missingBoth.blockedError!!).jsonObject
        assertTrue(missingBothJson["missing_fields"]!!.toString().contains("file_name"))
        assertTrue(missingBothJson["missing_fields"]!!.toString().contains("content_mime_type"))
        assertEquals("application/pdf", missingBothJson["suggested_content_mime_type"]!!.jsonPrimitive.content)

        // Block malformed JSON args
        val badJson = utils.validateAndSanitizeCreateDriveFileArgs("{not-json")
        assertNotNull(badJson.blockedError)
        assertTrue(badJson.blockedError!!.contains("validation_failed"))

        // Block base64_content when content_mime_type is missing or empty
        val missingMime = utils.validateAndSanitizeCreateDriveFileArgs(
            """{"file_name":"report.pdf","base64_content":"data:application/pdf;base64,JVBERi0xLjQ="}"""
        )
        assertNotNull(missingMime.blockedError)
        assertTrue(missingMime.blockedError!!.contains("application/pdf"))

        val blankMime = utils.validateAndSanitizeCreateDriveFileArgs(
            """{"file_name":"notes.md","base64_content":"IyBUaXRsZQ==","content_mime_type":"   "}"""
        )
        assertNotNull(blankMime.blockedError)
        assertTrue(blankMime.blockedError!!.contains("text/markdown"))

        // Allow when file_name and content_mime_type are non-empty and strip data:*;base64, prefix
        val validWithPrefix = utils.validateAndSanitizeCreateDriveFileArgs(
            """{"user_google_email":"me@example.com","file_name":"report.pdf","base64_content":"data:application/pdf;base64,JVBERi0xLjQ=","content_mime_type":"application/pdf"}"""
        )
        assertEquals(null, validWithPrefix.blockedError)
        assertTrue(validWithPrefix.strippedDataUriPrefix)
        val sanitizedObj = json.parseToJsonElement(validWithPrefix.sanitizedArgumentsJSON).jsonObject
        assertEquals("JVBERi0xLjQ=", sanitizedObj["base64_content"]!!.jsonPrimitive.content)
        assertEquals("application/pdf", sanitizedObj["content_mime_type"]!!.jsonPrimitive.content)

        // Plain text calls with file_name pass through untouched
        val textCall = utils.validateAndSanitizeCreateDriveFileArgs(
            """{"file_name":"notes.txt","content":"Hello"}"""
        )
        assertEquals(null, textCall.blockedError)

        // Partial/error responses clearly flagged as failed
        val (partialFailed, partialMsg) = utils.evaluateCreateDriveFileResponse(
            output = "Created file ID 1abc123 but failed to upload content: Error: invalid base64",
            isError = false
        )
        assertTrue(partialFailed)
        assertTrue(partialMsg.contains("UPLOAD FAILED"))
        assertTrue(partialMsg.contains("partial"))

        val (explicitErr, explicitMsg) = utils.evaluateCreateDriveFileResponse(
            output = "HTTP 500 writing file contents",
            isError = true
        )
        assertTrue(explicitErr)
        assertTrue(explicitMsg.contains("do NOT claim upload success"))

        val (ok, okMsg) = utils.evaluateCreateDriveFileResponse(
            output = "Successfully created file 'report.pdf' (id: 1abc123).",
            isError = false
        )
        assertEquals(false, ok)
        assertEquals("Successfully created file 'report.pdf' (id: 1abc123).", okMsg)
    }

    @Test
    fun uploadLocalFileToDriveBridgeEncodesCleanlyAndReturnsCompactJson() {
        val utils = com.novogence.novobot.services.LocalFileUtils
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

        // Build MCP payload directly in Kotlin: raw RFC 4648 base64, no data: prefix, no newlines
        val sampleBytes = ByteArray(120) { (it * 7).toByte() }
        val payloadJson = utils.buildDriveUploadBridgeArgs(
            userGoogleEmail = "user@novogence.com",
            driveFileName = "Report.pdf",
            mimeType = "application/pdf",
            rawBytes = sampleBytes
        )
        val obj = json.parseToJsonElement(payloadJson).jsonObject
        assertEquals("user@novogence.com", obj["user_google_email"]!!.jsonPrimitive.content)
        assertEquals("Report.pdf", obj["file_name"]!!.jsonPrimitive.content)
        assertEquals("application/pdf", obj["content_mime_type"]!!.jsonPrimitive.content)
        val b64 = obj["base64_content"]!!.jsonPrimitive.content
        assertEquals(false, b64.startsWith("data:"))
        assertEquals(false, b64.contains("\n"))
        assertEquals(false, b64.contains("\r"))
        assertTrue(sampleBytes.contentEquals(utils.decodeBase64Payload(b64)))

        // Bridge args pass the create_drive_file pre-dispatch validator with zero errors
        assertEquals(null, utils.validateAndSanitizeCreateDriveFileArgs(payloadJson).blockedError)

        // Email inference & schema requirement helpers
        assertEquals(
            "user@novogence.com",
            utils.extractUserGoogleEmailFromJson("""{"user_google_email":"user@novogence.com","query":"hi"}""")
        )
        val schema = json.parseToJsonElement(
            """{"type":"object","required":["user_google_email","file_name"],"properties":{"user_google_email":{"type":"string","default":"default@novogence.com"}}}"""
        ).jsonObject
        assertTrue(utils.schemaRequiresField(schema, "user_google_email"))
        assertEquals("default@novogence.com", utils.schemaDefaultString(schema, "user_google_email"))

        // Compact JSON response on success (extracts id + webViewLink, never includes base64)
        val (failedOk, compactOk) = utils.buildDriveUploadBridgeResult(
            rawMcpOutput = """{"id":"1AbCdEfGhIjKlMnOp","name":"Report.pdf","webViewLink":"https://drive.google.com/file/d/1AbCdEfGhIjKlMnOp/view"}""",
            rawIsError = false,
            fileName = "Report.pdf",
            mimeType = "application/pdf",
            bytesUploaded = sampleBytes.size
        )
        assertEquals(false, failedOk)
        val okObj = json.parseToJsonElement(compactOk).jsonObject
        assertEquals("success", okObj["status"]!!.jsonPrimitive.content)
        assertEquals("Report.pdf", okObj["file_name"]!!.jsonPrimitive.content)
        assertEquals("application/pdf", okObj["mime_type"]!!.jsonPrimitive.content)
        assertEquals("120", okObj["bytes_uploaded"]!!.jsonPrimitive.content)
        assertEquals("1AbCdEfGhIjKlMnOp", okObj["id"]!!.jsonPrimitive.content)
        assertEquals("https://drive.google.com/file/d/1AbCdEfGhIjKlMnOp/view", okObj["webViewLink"]!!.jsonPrimitive.content)
        assertEquals(false, compactOk.contains(b64))

        // Compact JSON response on partial error
        val (failedErr, compactErr) = utils.buildDriveUploadBridgeResult(
            rawMcpOutput = "Created file ID 1PartialFileId123 but failed to upload content: HTTP 500",
            rawIsError = false,
            fileName = "Report.pdf",
            mimeType = "application/pdf",
            bytesUploaded = sampleBytes.size
        )
        assertTrue(failedErr)
        val errObj = json.parseToJsonElement(compactErr).jsonObject
        assertEquals("error", errObj["status"]!!.jsonPrimitive.content)
        assertEquals("0", errObj["bytes_uploaded"]!!.jsonPrimitive.content)
        assertEquals("1PartialFileId123", errObj["id"]!!.jsonPrimitive.content)
        assertEquals("true", errObj["partial_file_warning"]!!.jsonPrimitive.content)
    }

    @Test
    fun defaultDriveFolderSettingResolverParsingCacheAndSchemaInjection() {
        val driveUtils = com.novogence.novobot.services.DriveFolderUtils
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }

        // AppConfig defaultDriveFolder defaults to "NovoBot", strips leading/trailing slashes, and round-trips
        val legacy = json.decodeFromString(com.novogence.novobot.data.models.AppConfig.serializer(), "{}")
        assertEquals("NovoBot", legacy.defaultDriveFolder)
        val normalized = legacy.copy(defaultDriveFolder = " /NovoBot/ ").normalized()
        assertEquals("NovoBot", normalized.defaultDriveFolder)
        val custom = legacy.copy(defaultDriveFolder = " \\WorkDocs/ ").normalized()
        assertEquals("WorkDocs", custom.defaultDriveFolder)
        val encoded = json.encodeToString(com.novogence.novobot.data.models.AppConfig.serializer(), custom)
        val decoded = json.decodeFromString(com.novogence.novobot.data.models.AppConfig.serializer(), encoded)
        assertEquals("WorkDocs", decoded.defaultDriveFolder)

        // Drive query + JSON and plain-text search parsing (ignores trashed / non-folder entries)
        val q = driveUtils.buildDriveFolderSearchQuery("/NovoBot/")
        assertEquals("name = 'NovoBot' and mimeType = 'application/vnd.google-apps.folder' and trashed = false", q)

        val jsonSearch = """
            {"files":[
                {"id":"trashedId12345","name":"NovoBot","mimeType":"application/vnd.google-apps.folder","trashed":true},
                {"id":"wrongMime12345","name":"NovoBot","mimeType":"application/pdf","trashed":false},
                {"id":"realFolderId999","name":"NovoBot","mimeType":"application/vnd.google-apps.folder","trashed":false}
            ]}
        """.trimIndent()
        assertEquals("realFolderId999", driveUtils.parseDriveFolderIdFromSearchOutput(jsonSearch, "NovoBot"))

        val textSearch = """
            Found 2 files:
            - Name: Other (ID: 1OtherFolderId00, Type: application/vnd.google-apps.folder)
            - Name: NovoBot (ID: 1NovoBotFolderId, Type: application/vnd.google-apps.folder)
        """.trimIndent()
        assertEquals("1NovoBotFolderId", driveUtils.parseDriveFolderIdFromSearchOutput(textSearch, "NovoBot"))

        // Create output parsing + create_doc tool matching
        assertEquals("1CreatedFolderId", driveUtils.parseDriveFolderIdFromCreateOutput("""{"id":"1CreatedFolderId","name":"NovoBot"}"""))
        assertTrue(driveUtils.isCreateDocTool("create_doc"))
        assertTrue(driveUtils.isCreateDocTool("workspace_mcp__create_doc"))
        assertEquals(false, driveUtils.isCreateDocTool("get_doc_content"))

        // Schema-aware folder ID injection: replaces raw "/NovoBot", preserves real explicit Drive IDs
        val folderIdSchema = json.parseToJsonElement(
            """{"type":"object","properties":{"file_name":{"type":"string"},"folder_id":{"type":"string"}}}"""
        ).jsonObject
        val (rawPathReplaced, didReplace) = driveUtils.injectFolderIdIntoArgs(
            argumentsJSON = """{"file_name":"a.pdf","folder_id":"/NovoBot"}""",
            inputSchema = folderIdSchema,
            resolvedFolderId = "1RealFolderIdABC",
            defaultFolderName = "NovoBot"
        )
        assertTrue(didReplace)
        assertEquals("1RealFolderIdABC", json.parseToJsonElement(rawPathReplaced).jsonObject["folder_id"]!!.jsonPrimitive.content)

        val (keptExplicit, didInjectExplicit) = driveUtils.injectFolderIdIntoArgs(
            argumentsJSON = """{"file_name":"a.pdf","folder_id":"1UserChosenFolderXYZ"}""",
            inputSchema = folderIdSchema,
            resolvedFolderId = "1RealFolderIdABC",
            defaultFolderName = "NovoBot"
        )
        assertEquals(false, didInjectExplicit)
        assertEquals("1UserChosenFolderXYZ", json.parseToJsonElement(keptExplicit).jsonObject["folder_id"]!!.jsonPrimitive.content)

        val parentArraySchema = json.parseToJsonElement(
            """{"type":"object","properties":{"name":{"type":"string"},"parents":{"type":"array","items":{"type":"string"}}}}"""
        ).jsonObject
        val (arrayInjected, didInjectArray) = driveUtils.injectFolderIdIntoArgs(
            argumentsJSON = """{"name":"a.pdf"}""",
            inputSchema = parentArraySchema,
            resolvedFolderId = "1RealFolderIdABC",
            defaultFolderName = "NovoBot"
        )
        assertTrue(didInjectArray)
        assertEquals("[\"1RealFolderIdABC\"]", json.parseToJsonElement(arrayInjected).jsonObject["parents"]!!.toString())

        // No unknown param injected when schema lacks a folder ID parameter (e.g. basic create_doc)
        val noFolderSchema = json.parseToJsonElement(
            """{"type":"object","properties":{"title":{"type":"string"},"content":{"type":"string"}}}"""
        ).jsonObject
        val (unchanged, didInjectNone) = driveUtils.injectFolderIdIntoArgs(
            argumentsJSON = """{"title":"Notes"}""",
            inputSchema = noFolderSchema,
            resolvedFolderId = "1RealFolderIdABC",
            defaultFolderName = "NovoBot"
        )
        assertEquals(false, didInjectNone)
        assertEquals("""{"title":"Notes"}""", unchanged)

        // Persistent file-backed cache scoped by email + folderName with invalidation
        val tempFile = java.nio.file.Files.createTempFile("novobot_drive_cache_", ".json").toFile()
        try {
            val cache1 = com.novogence.novobot.services.DriveFolderCache(tempFile)
            cache1.put("me@novogence.com", "/NovoBot/", "1CachedFolder123")
            val cache2 = com.novogence.novobot.services.DriveFolderCache(tempFile)
            assertEquals("1CachedFolder123", cache2.get("me@novogence.com", "NovoBot"))
            assertEquals(null, cache2.get("other@novogence.com", "NovoBot"))
            cache2.invalidate("me@novogence.com", "NovoBot")
            assertEquals(null, cache2.get("me@novogence.com", "NovoBot"))
        } finally {
            tempFile.delete()
        }

        assertTrue(driveUtils.looksLikeFolderNotFoundError("HTTP 404: File not found: 1CachedFolder123"))
    }

    @Test
    fun driveDownloadBridgeRewritesLoopbackUrlsParsesMetadataAndFiltersHtml() {
        val dlUtils = com.novogence.novobot.services.DriveDownloadUtils

        // Intercepted remote download tool names
        assertTrue(dlUtils.isRemoteDriveDownloadTool("download_drive_file"))
        assertTrue(dlUtils.isRemoteDriveDownloadTool("workspace_mcp__download_drive_file"))
        assertEquals(false, dlUtils.isRemoteDriveDownloadTool("download_drive_file_to_local"))
        assertTrue(dlUtils.isGetDriveDownloadUrlTool("workspace_mcp__get_drive_file_download_url"))

        // Loopback URL rewriting strictly bounded to configured MCP server host
        assertEquals(
            listOf("http://shiva:8000/download/abc123?raw=1"),
            dlUtils.buildCandidateFetchUrls(
                "http://localhost:8000/download/abc123?raw=1",
                "http://shiva:8000/mcp"
            )
        )
        assertEquals(
            listOf(
                "https://mcp.novogence.com/download/abc123",
                "https://mcp.novogence.com:8000/download/abc123"
            ),
            dlUtils.buildCandidateFetchUrls(
                "http://127.0.0.1:8000/download/abc123",
                "https://mcp.novogence.com/mcp"
            )
        )
        assertEquals(
            listOf(
                "https://shiva.novogence.com/workspace/download/abc123",
                "https://shiva.novogence.com/download/abc123"
            ),
            dlUtils.buildCandidateFetchUrls(
                "http://localhost/download/abc123",
                "https://shiva.novogence.com/workspace/mcp"
            )
        )
        // Reject external non-MCP hosts for data containment
        assertEquals(
            emptyList<String>(),
            dlUtils.buildCandidateFetchUrls(
                "https://evil.example.com/steal.pdf",
                "https://mcp.novogence.com/mcp"
            )
        )

        // Drive search & URL extraction + HTML guard + content preamble stripping
        val fileMatch = dlUtils.parseDriveFileMatchFromSearchOutput(
            """{"files":[{"id":"1FilePdfId1234","name":"Report.pdf","mimeType":"application/pdf","trashed":false}]}""",
            "Report.pdf"
        )
        assertEquals("1FilePdfId1234", fileMatch?.id)
        assertEquals("application/pdf", fileMatch?.mimeType)

        assertEquals(
            "http://localhost:8000/download/tok999",
            dlUtils.extractDownloadUrl("Download link: http://localhost:8000/download/tok999 (expires in 5m)")
        )
        assertTrue(dlUtils.isHtmlErrorOrLoginPage("text/html; charset=utf-8", "hello".toByteArray()))
        assertTrue(dlUtils.isHtmlErrorOrLoginPage(null, "<!DOCTYPE html><html>Sign in</html>".toByteArray()))
        assertEquals(false, dlUtils.isHtmlErrorOrLoginPage("application/pdf", "%PDF-1.4".toByteArray()))

        assertEquals(
            "Quarterly metrics",
            dlUtils.extractDriveContentBody("File: Notes.txt (ID: 123)\n---\nQuarterly metrics")
        )
        assertEquals(
            "Report.pdf",
            dlUtils.resolveDownloadFilename(
                explicitLocalName = null,
                contentDispositionFilename = "attachment; filename*=UTF-8''Report%20Token.pdf; filename=\"tok123.bin\"".let { dlUtils.parseFilenameFromContentDisposition(it) },
                searchMatchedName = "Report.pdf",
                exportFormat = null,
                responseMimeType = "application/pdf",
                fallbackId = "123"
            )
        )

        // Preserve metadata filename instead of letting server download token/UUID rename it
        assertEquals(
            "Quarterly Report.pdf",
            dlUtils.resolveDownloadFilename(
                explicitLocalName = null,
                contentDispositionFilename = "a1b2c3d4e5f60718293a4b5c6d7e8f90",
                searchMatchedName = "Quarterly Report.pdf",
                exportFormat = null,
                responseMimeType = "application/pdf",
                fallbackId = "1FileId123"
            )
        )
        assertEquals(
            "My Notes.pdf",
            dlUtils.parseFilenameFromContentDisposition("attachment; filename*=UTF-8''My%20Notes.pdf; filename=\"My_Notes.pdf\"")
        )
        assertTrue(dlUtils.isGenericOrTokenFilename("download"))
        assertTrue(dlUtils.isGenericOrTokenFilename("a1b2c3d4-e5f6-7890-abcd-ef1234567890.pdf"))
        assertEquals(false, dlUtils.isGenericOrTokenFilename("Report.pdf"))

        // Parse Drive metadata from workspace-mcp text & JSON responses
        val (metaName, metaMime) = dlUtils.parseDriveMetadataFromOutput(
            "File: Annual Budget.pdf (ID: 1XyZ999)\nMIME Type: application/pdf\nDownload URL: http://localhost:8000/download/abc"
        )
        assertEquals("Annual Budget.pdf", metaName)
        assertEquals("application/pdf", metaMime)

        // Binary magic-byte validation rejects fake/corrupted PDFs, DOCXs, PNGs, and JSON error payloads
        assertEquals(null, dlUtils.validateDownloadedBinaryBytes("%PDF-1.7\n...".toByteArray(), "application/pdf", "Report.pdf"))
        assertNotNull(dlUtils.validateDownloadedBinaryBytes("Plain text pretending to be PDF".toByteArray(), "application/pdf", "Report.pdf"))
        assertNotNull(dlUtils.validateDownloadedBinaryBytes("""{"error":"not found"}""".toByteArray(), "application/pdf", "Report.pdf"))
        assertEquals(null, dlUtils.validateDownloadedBinaryBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04), null, "Proposal.docx"))
        assertNotNull(dlUtils.validateDownloadedBinaryBytes("Plain text".toByteArray(), null, "Proposal.docx"))
        assertTrue(dlUtils.isBinaryNonPdfFormat("Proposal.docx", null))
        assertEquals(false, dlUtils.isBinaryNonPdfFormat("Report.pdf", "application/pdf"))

        // Relative download paths and Docker/private internal URLs rewrite onto MCP server origin
        assertEquals(
            "http://shiva:8000/download/rel123",
            dlUtils.buildCandidateFetchUrls(
                "/download/rel123",
                "http://shiva:8000/mcp"
            ).single()
        )
        assertEquals(
            listOf("https://mcp.novogence.com/download/dock123"),
            dlUtils.buildCandidateFetchUrls(
                "http://172.17.0.2:8000/download/dock123",
                "https://mcp.novogence.com/mcp"
            ).take(1)
        )
        assertEquals("/download/tok1", dlUtils.extractDownloadUrl("Download URL: /download/tok1"))

        // No subfolder parameter in download_drive_file_to_local schema
        val downloadProps = com.novogence.novobot.services.LocalFileUtils.toolSchemas
            .first { it.name == "download_drive_file_to_local" }
            .parameters.jsonObject["properties"]!!.jsonObject
        assertEquals(false, downloadProps.containsKey("subfolder"))

        // Lossless plain-text target vs formatted binary document guard
        assertTrue(dlUtils.isLosslessPlainTextTarget("notes.md", "text/markdown", null))
        assertTrue(dlUtils.isLosslessPlainTextTarget("Doc", "application/vnd.google-apps.document", "text"))
        assertEquals(false, dlUtils.isLosslessPlainTextTarget("Annual Report.pdf", "application/pdf", null))

        // Pydantic anyOf/union boolean detection for return_base64
        val anyOfSchema = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"type":"object","properties":{"return_base64":{"anyOf":[{"type":"boolean"},{"type":"null"}]}}}"""
        ).jsonObject
        val builtArgs = kotlinx.serialization.json.buildJsonObject {
            dlUtils.applyBase64ParamIfSupported(anyOfSchema, this)
        }
        assertEquals(true, kotlinx.serialization.json.JsonPrimitive::class.java.let { builtArgs["return_base64"]?.jsonPrimitive?.content == "true" })

        // Nested JSON, data URI, and plain-text labeled base64 extraction
        assertEquals(
            "JVBERi0xLjcKAAA=",
            dlUtils.extractInlineBase64FromOutput("""{"result":{"file":{"base64_content":"JVBERi0xLjcKAAA="}}}""")
        )
        assertEquals(
            "JVBERi0xLjcKAAA=",
            dlUtils.extractInlineBase64FromOutput("File ready.\nBase64 Content:\nJVBERi0xLjcKAAA=\nDone.")
        )

        // Prioritize /attachments over Google Drive view links & try reachable MCP origin before port fallback
        assertEquals(
            "http://localhost:8000/attachments/att99",
            dlUtils.extractDownloadUrls(
                "View: https://drive.google.com/file/d/abc123/view\nDownload: http://localhost:8000/attachments/att99"
            ).first()
        )
        assertEquals(
            "/attachments/att42",
            dlUtils.extractDownloadUrl("Ready at /attachments/att42")
        )
        assertEquals(
            listOf(
                "https://mcp.novogence.com/attachments/att1",
                "http://mcp.novogence.com:8000/attachments/att1"
            ),
            dlUtils.buildCandidateFetchUrls(
                "http://mcp.novogence.com:8000/attachments/att1",
                "https://mcp.novogence.com/mcp"
            )
        )
        assertTrue(dlUtils.isLoopbackAttachmentOrDownloadUrl("http://localhost:8000/attachments/ed562d37-46d5-4bf2-9ea2-f3f1de6be8fc"))
        assertTrue(dlUtils.isLoopbackAttachmentOrDownloadUrl("/attachments/abc"))
        assertEquals(false, dlUtils.isLoopbackAttachmentOrDownloadUrl("https://example.com/attachments/abc"))

        // JSON-escaped structuredContent URLs do not leak trailing \n\nThe; quoted filenames unquote cleanly
        assertEquals(
            listOf("http://localhost:8000/attachments/c96a5b92-ae24-4d39-aadf-38824a4db793"),
            dlUtils.extractDownloadUrls(
                """{"result":"File: \"Hindu.pdf\"\nDownload URL: http://localhost:8000/attachments/c96a5b92-ae24-4d39-aadf-38824a4db793\n\nThe file will expire."}"""
            )
        )
        assertEquals(
            "http://localhost:8000/attachments/c96a5b92-ae24-4d39-aadf-38824a4db793",
            dlUtils.extractDownloadUrl(
                "Download URL: http://localhost:8000/attachments/c96a5b92-ae24-4d39-aadf-38824a4db793\\n\\nThe"
            )
        )
        val (unquotedName, unquotedMime) = dlUtils.parseDriveMetadataFromOutput(
            "- Name: \"Hindu.pdf\" (ID: 1IdMXekissMbHr4bRiMpdQ8xVzSxkSb1_, MIME Type: application/pdf)"
        )
        assertEquals("Hindu.pdf", unquotedName)
        assertEquals("application/pdf", unquotedMime)
    }

    @Test
    fun appUiStateEffectiveReasoningLevelPrefersSessionOverrideWithoutMutatingDefault() {
        val baseConfig = com.novogence.novobot.data.models.AppConfig(
            generation = GenerationSettings(reasoningLevel = ReasoningLevel.LOW)
        ).normalized()
        val defaultState = com.novogence.novobot.viewmodel.AppUiState(config = baseConfig)
        assertEquals(ReasoningLevel.LOW, defaultState.effectiveReasoningLevel)

        val tempState = defaultState.copy(sessionReasoningLevel = ReasoningLevel.HIGH)
        assertEquals(ReasoningLevel.HIGH, tempState.effectiveReasoningLevel)
        assertEquals(ReasoningLevel.LOW, tempState.config.generation.reasoningLevel)

        val resetState = tempState.copy(sessionReasoningLevel = null)
        assertEquals(ReasoningLevel.LOW, resetState.effectiveReasoningLevel)
    }

    @Test
    fun automationSchedulerEarlyFireProtectionAndStartupReconciliation() {
        // Simulate an alarm scheduled for 09:00:00 that Android delivers 3 seconds early (08:59:57).
        val cal = java.util.Calendar.getInstance().apply {
            set(2026, java.util.Calendar.MAY, 10, 9, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val scheduledFor = cal.timeInMillis
        val firedEarly = scheduledFor - 3_000L

        val nextAfterEarlyFire = AutomationScheduler.computeNextTriggerAfterFireEpochMs(
            hour = 9,
            minute = 0,
            firedAtEpochMs = firedEarly,
            scheduledForEpochMs = scheduledFor
        )
        // Must advance to the next day (not re-fire 3 seconds later on the same day).
        assertTrue(nextAfterEarlyFire >= scheduledFor + 23L * 60L * 60L * 1000L)

        // Startup reconciliation: daily task always re-arms in the future.
        val daily = SavedAutomation(
            id = "daily-1",
            name = "Morning Brief",
            prompt = "Summarize my day",
            scheduleEnabled = true,
            scheduleHour = 9,
            scheduleMinute = 0,
            scheduleRepeatDaily = true,
            nextRunEpochMs = scheduledFor - 86_400_000L
        )
        val reconciledDaily = AutomationScheduler.reconcileScheduleOnStartup(daily, nowEpochMs = scheduledFor + 60_000L)
        assertTrue(reconciledDaily.automation.scheduleEnabled)
        assertTrue((reconciledDaily.armAtEpochMs ?: 0L) > scheduledFor + 60_000L)

        // Startup reconciliation: future one-time task preserves its exact target timestamp.
        val futureTarget = scheduledFor + 3_600_000L
        val oneTimeFuture = SavedAutomation(
            id = "once-future",
            name = "One-Time Future",
            prompt = "Check status",
            scheduleEnabled = true,
            scheduleHour = 10,
            scheduleMinute = 0,
            scheduleRepeatDaily = false,
            nextRunEpochMs = futureTarget
        )
        val reconciledFuture = AutomationScheduler.reconcileScheduleOnStartup(oneTimeFuture, nowEpochMs = scheduledFor)
        assertTrue(reconciledFuture.automation.scheduleEnabled)
        assertEquals(futureTarget, reconciledFuture.armAtEpochMs)

        // Startup reconciliation: missed one-time task in the past is disabled with a clear status.
        val oneTimePast = oneTimeFuture.copy(id = "once-past", nextRunEpochMs = scheduledFor - 120_000L)
        val reconciledPast = AutomationScheduler.reconcileScheduleOnStartup(oneTimePast, nowEpochMs = scheduledFor)
        assertEquals(false, reconciledPast.automation.scheduleEnabled)
        assertEquals(null, reconciledPast.armAtEpochMs)
        assertEquals(null, reconciledPast.automation.nextRunEpochMs)
        assertTrue(reconciledPast.automation.lastRunStatus?.contains("Missed") == true)
    }

    @Test
    fun automationStoreAtomicUpdateAndCoordinatorForegroundTracking() = kotlinx.coroutines.runBlocking {
        val tempDir = java.nio.file.Files.createTempDirectory("novobot-auto-test").toFile()
        try {
            val store = com.novogence.novobot.data.storage.AutomationStore(tempDir)
            val initial = SavedAutomation(
                id = "auto-atomic",
                name = "Daily Digest",
                prompt = "Summarize unread mail",
                scheduleEnabled = true,
                scheduleHour = 8,
                scheduleMinute = 30
            )
            store.saveAll(listOf(initial))
            store.updateAll { list ->
                list.map {
                    if (it.id == "auto-atomic") {
                        it.copy(
                            lastRunEpochMs = 1700000000000L,
                            lastRunStatus = "Completed",
                            lastRunConversationId = "conv-123"
                        )
                    } else it
                }
            }
            val loaded = store.loadAll()
            assertEquals(1, loaded.size)
            assertEquals("Completed", loaded[0].lastRunStatus)
            assertEquals("conv-123", loaded[0].lastRunConversationId)
            assertEquals(1700000000000L, loaded[0].lastRunEpochMs)
        } finally {
            tempDir.deleteRecursively()
        }

        // Coordinator foreground reference counting stays non-negative and rejects dispatch while backgrounded.
        val coord = com.novogence.novobot.automation.AutomationRunCoordinator
        coord.onActivityStopped()
        assertEquals(false, coord.isActivityInForeground)
        assertEquals(false, coord.dispatchToForeground("auto-atomic"))
        coord.onActivityStarted()
        assertEquals(true, coord.isActivityInForeground)
        coord.onActivityStopped()
        assertEquals(false, coord.isActivityInForeground)
    }

    @Test
    fun savedAutomationMcpStepsAndEffectiveRunContextOverrideChatOffState() {
        val workspaceServer = com.novogence.novobot.data.models.MCPServerConfig(
            id = "srv-ws",
            name = "Google Workspace",
            enabled = false, // Disabled in settings
            url = "https://mcp.example.com",
            disabledTools = setOf("search_gmail_messages", "delete_file")
        )
        val otherServer = com.novogence.novobot.data.models.MCPServerConfig(
            id = "srv-other",
            name = "Weather",
            enabled = true,
            url = "https://weather.example.com"
        )
        val qualifiedGmail = com.novogence.novobot.services.mcp.MCPClient.qualifiedToolName(
            workspaceServer.sanitizedKey,
            "search_gmail_messages"
        )
        assertEquals("mcp_google_workspace__search_gmail_messages", qualifiedGmail)

        val mcpCall = com.novogence.novobot.data.models.ToolCallRecord(
            id = "tc-1",
            toolName = qualifiedGmail,
            displayName = "search_gmail_messages",
            source = "Google Workspace",
            argumentsJSON = """{"query":"is:unread"}"""
        )
        val phoneCall = com.novogence.novobot.data.models.ToolCallRecord(
            id = "tc-2",
            toolName = "open_app",
            displayName = "Open App",
            source = "Phone-Use",
            argumentsJSON = """{"package":"com.example"}"""
        )
        val helper = com.novogence.novobot.data.models.AutomationMcpHelper
        val isPhone = { name: String -> name == "open_app" }
        assertTrue(helper.isMcpToolCall(mcpCall, isPhone, listOf(workspaceServer, otherServer), emptyMap()))
        assertEquals(false, helper.isMcpToolCall(phoneCall, isPhone, listOf(workspaceServer, otherServer), emptyMap()))
        assertEquals("srv-ws", helper.resolveServerIdForToolCall(mcpCall, listOf(workspaceServer, otherServer), emptyMap()))
        assertEquals("search_gmail_messages", helper.extractRawMcpToolName(qualifiedGmail))

        val automation = SavedAutomation(
            id = "auto-mcp",
            name = "Unread Mail Check",
            prompt = "Summarize unread emails",
            steps = listOf(
                SavedAutomationStep(
                    toolName = qualifiedGmail,
                    displayName = "search_gmail_messages",
                    argumentsJSON = """{"query":"is:unread"}""",
                    source = "Google Workspace",
                    mcpServerID = "srv-ws"
                )
            ),
            activeMCPServerIDs = listOf("srv-ws"),
            mcpToolNames = listOf(qualifiedGmail),
            hasSavedRunContext = true
        )
        assertEquals(1, automation.mcpStepCount)
        assertEquals(0, automation.phoneStepCount)
        assertEquals(false, automation.hasPhoneUseSteps)

        // Even when ALL MCP servers are turned OFF in the current chat window (emptySet()),
        // resolveEffectiveMcpContext activates srv-ws and un-disables the saved tool without mutating original configs.
        val resolved = helper.resolveEffectiveMcpContext(
            automation = automation,
            configuredServers = listOf(workspaceServer, otherServer),
            currentChatActiveServerIDs = emptySet()
        )
        assertEquals(setOf("srv-ws"), resolved.activeServerIDs)
        val effectiveWs = resolved.effectiveServerConfigs.first { it.id == "srv-ws" }
        assertEquals(true, effectiveWs.enabled)
        assertEquals(false, "search_gmail_messages" in effectiveWs.disabledTools)
        assertEquals(true, "delete_file" in effectiveWs.disabledTools)
        // Original persisted config remains untouched!
        assertEquals(false, workspaceServer.enabled)
        assertEquals(true, "search_gmail_messages" in workspaceServer.disabledTools)

        // JSON round-trip preserves new step & automation MCP fields
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val decoded = json.decodeFromString(SavedAutomation.serializer(), json.encodeToString(SavedAutomation.serializer(), automation))
        assertEquals(listOf(qualifiedGmail), decoded.mcpToolNames)
        assertEquals("srv-ws", decoded.steps[0].mcpServerID)
        assertEquals("Google Workspace", decoded.steps[0].source)
        assertTrue(decoded.steps[0].isMcpTool)
    }

    @Test
    fun a2aAgentConfigHeadersBearerTokenAndJsonRoundTrip() {
        val cfg = com.novogence.novobot.data.models.A2AAgentConfig(
            id = "agent-1",
            name = "Research Assistant!",
            enabled = true,
            url = "https://agents.example.com/research",
            bearerToken = "Bearer my-secret-token-123",
            headers = listOf(
                com.novogence.novobot.data.models.KeyValuePair(key = "X-Tenant-Id", value = "acme"),
                com.novogence.novobot.data.models.KeyValuePair(key = "authorization", value = "Basic old")
            ),
            allowSelfSignedTLS = true,
            requireApproval = true
        )
        assertEquals("a2a_research_assistant", cfg.qualifiedToolName)
        assertEquals("my-secret-token-123", cfg.normalizedBearerToken)

        val headers = cfg.buildRequestHeaders()
        assertEquals("acme", headers["X-Tenant-Id"])
        assertEquals("Bearer my-secret-token-123", headers["Authorization"])
        // Should not duplicate case-variant Authorization header
        assertEquals(1, headers.keys.count { it.equals("Authorization", ignoreCase = true) })

        val exported = com.novogence.novobot.data.models.A2AAgentConfig.exportToStandardJSON(listOf(cfg))
        assertTrue(exported.contains("a2aAgents"))
        assertTrue(exported.contains("Research Assistant!"))
        assertTrue(exported.contains("my-secret-token-123"))

        val imported = com.novogence.novobot.data.models.A2AAgentConfig.importFromStandardJSON(exported)
        assertEquals(1, imported.size)
        assertEquals("Research Assistant!", imported[0].name)
        assertEquals("https://agents.example.com/research", imported[0].url)
        assertEquals("my-secret-token-123", imported[0].normalizedBearerToken)
        assertEquals(true, imported[0].allowSelfSignedTLS)
        assertEquals(true, imported[0].requireApproval)
        assertTrue(imported[0].headers.any { it.key == "X-Tenant-Id" && it.value == "acme" })

        // AppConfig backward compatibility: legacy JSON without a2aAgents defaults to emptyList()
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val legacyCfg = json.decodeFromString(com.novogence.novobot.data.models.AppConfig.serializer(), "{}")
        assertEquals(emptyList<com.novogence.novobot.data.models.A2AAgentConfig>(), legacyCfg.a2aAgents)
    }

    @Test
    fun a2aClientDiscoveryRpcResolutionCardAndResultParsing() {
        val client = com.novogence.novobot.services.a2a.A2AClient

        // Discovery URLs
        val baseDiscovery = client.buildCardDiscoveryUrls("https://agents.example.com/v1/")
        assertEquals("https://agents.example.com/v1/.well-known/agent-card.json", baseDiscovery[0])
        assertEquals("https://agents.example.com/v1/.well-known/agent.json", baseDiscovery[1])
        assertTrue(baseDiscovery.contains("https://agents.example.com/.well-known/agent-card.json"))

        val directCard = client.buildCardDiscoveryUrls("https://agents.example.com/.well-known/agent-card.json")
        assertEquals(listOf("https://agents.example.com/.well-known/agent-card.json"), directCard)

        // RPC URL resolution prevents container localhost hijack on remote LAN/cloud hosts
        assertEquals(
            "http://192.168.1.40:9000/a2a/rpc",
            client.resolveRpcUrl("http://192.168.1.40:9000", "http://127.0.0.1:8080/a2a/rpc")
        )
        assertEquals(
            "https://agents.example.com/rpc",
            client.resolveRpcUrl("https://agents.example.com/.well-known/agent-card.json", "/rpc")
        )

        // Parse A2A v0.3 Agent Card
        val v03CardJson = """
            {
              "name": "Travel Planner",
              "description": "Plans itineraries and flights",
              "url": "https://travel.example.com/a2a",
              "version": "1.2.0",
              "protocolVersion": "0.3.0",
              "capabilities": { "streaming": true },
              "skills": [
                { "id": "plan_trip", "name": "Plan Trip", "description": "Creates a day-by-day itinerary" }
              ]
            }
        """.trimIndent()
        val v03Card = client.parseAgentCardJson(v03CardJson)
        assertNotNull(v03Card)
        assertEquals("Travel Planner", v03Card!!.name)
        assertEquals(false, v03Card.isProtocolV1)
        assertEquals(true, v03Card.supportsStreaming)
        assertEquals(1, v03Card.skills.size)
        assertEquals("plan_trip", v03Card.skills[0].id)

        // Parse A2A v1.0 Agent Card with supportedInterfaces
        val v10CardJson = """
            {
              "name": "Code Auditor",
              "description": "Audits repositories",
              "supportedInterfaces": [
                { "url": "https://audit.example.com/rpc", "protocolBinding": "JSONRPC", "protocolVersion": "1.0" }
              ],
              "skills": [
                { "id": "sec_scan", "name": "Security Scan" }
              ]
            }
        """.trimIndent()
        val v10Card = client.parseAgentCardJson(v10CardJson)
        assertNotNull(v10Card)
        assertEquals(true, v10Card!!.isProtocolV1)
        assertEquals("https://audit.example.com/rpc", v10Card.url)

        // Parse Task with artifacts (v0.3) and v1.0 wrapped input-required task
        val jsonCodec = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        val taskRes = client.parseA2AResultElement(
            jsonCodec.parseToJsonElement(
                """
                {
                  "id": "task-42",
                  "contextId": "ctx-9",
                  "status": { "state": "completed" },
                  "artifacts": [
                    { "parts": [ { "kind": "text", "text": "Flight booked for Friday." } ] }
                  ]
                }
                """.trimIndent()
            )
        )
        assertEquals("task-42", taskRes.taskId)
        assertEquals("ctx-9", taskRes.contextId)
        assertEquals("completed", taskRes.state)
        assertEquals(listOf("Flight booked for Friday."), taskRes.texts)

        val wrappedInputReq = client.parseA2AResultElement(
            jsonCodec.parseToJsonElement(
                """
                {
                  "task": {
                    "id": "task-99",
                    "contextId": "ctx-99",
                    "status": {
                      "state": "TASK_STATE_INPUT_REQUIRED",
                      "message": { "role": "ROLE_AGENT", "parts": [ { "text": "Which airport?" } ] }
                    }
                  }
                }
                """.trimIndent()
            )
        )
        assertEquals("input-required", wrappedInputReq.state)
        val formatted = client.formatInvocationResult(wrappedInputReq, "Travel Planner")
        assertEquals(false, formatted.isError)
        assertTrue(formatted.output.contains("Which airport?"))
        assertTrue(formatted.output.contains("task_id=task-99"))
    }

    @Test
    fun savedAutomationA2AStepsAndEffectiveRunContextOverrideChatOffState() {
        val researchAgent = com.novogence.novobot.data.models.A2AAgentConfig(
            id = "a2a-research",
            name = "Research Agent",
            enabled = false, // Disabled in settings
            url = "https://research.example.com",
            bearerToken = "tok-abc"
        )
        val codingAgent = com.novogence.novobot.data.models.A2AAgentConfig(
            id = "a2a-coding",
            name = "Coding Agent",
            enabled = true,
            url = "https://code.example.com"
        )

        val a2aCall = com.novogence.novobot.data.models.ToolCallRecord(
            id = "tc-a2a-1",
            toolName = researchAgent.qualifiedToolName,
            displayName = researchAgent.name,
            source = "A2A",
            argumentsJSON = """{"message":"Find latest Android A2A updates"}"""
        )
        val phoneCall = com.novogence.novobot.data.models.ToolCallRecord(
            id = "tc-phone-1",
            toolName = "open_app",
            displayName = "Open App",
            source = "Phone-Use",
            argumentsJSON = """{"package":"com.example"}"""
        )
        val helper = com.novogence.novobot.data.models.AutomationA2AHelper
        val isPhone = { name: String -> name == "open_app" }
        assertTrue(helper.isA2aToolCall(a2aCall, isPhone, listOf(researchAgent, codingAgent)))
        assertEquals(false, helper.isA2aToolCall(phoneCall, isPhone, listOf(researchAgent, codingAgent)))
        assertEquals("a2a-research", helper.resolveAgentIdForToolCall(a2aCall, listOf(researchAgent, codingAgent)))

        val automation = SavedAutomation(
            id = "auto-a2a",
            name = "Daily Research Brief",
            prompt = "Ask Research Agent for today's updates",
            steps = listOf(
                SavedAutomationStep(
                    toolName = researchAgent.qualifiedToolName,
                    displayName = researchAgent.name,
                    argumentsJSON = """{"message":"Find latest Android A2A updates"}""",
                    source = "A2A",
                    a2aAgentID = "a2a-research"
                )
            ),
            activeA2AAgentIDs = listOf("a2a-research"),
            a2aToolNames = listOf(researchAgent.qualifiedToolName),
            hasSavedRunContext = true
        )
        assertEquals(1, automation.a2aStepCount)
        assertEquals(0, automation.mcpStepCount)
        assertEquals(0, automation.phoneStepCount)
        assertEquals(false, automation.hasPhoneUseSteps)

        // Even when ALL A2A agents are turned OFF in the current chat window (emptySet()),
        // resolveEffectiveA2AContext activates a2a-research without mutating original persisted config.
        val resolved = helper.resolveEffectiveA2AContext(
            automation = automation,
            configuredAgents = listOf(researchAgent, codingAgent),
            currentChatActiveAgentIDs = emptySet()
        )
        assertEquals(setOf("a2a-research"), resolved.activeAgentIDs)
        val effectiveResearch = resolved.effectiveAgentConfigs.first { it.id == "a2a-research" }
        assertEquals(true, effectiveResearch.enabled)
        assertEquals(false, researchAgent.enabled) // Original config untouched!

        // JSON round-trip preserves A2A step & automation fields
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val decoded = json.decodeFromString(SavedAutomation.serializer(), json.encodeToString(SavedAutomation.serializer(), automation))
        assertEquals(listOf("a2a-research"), decoded.activeA2AAgentIDs)
        assertEquals(listOf("a2a_research_agent"), decoded.a2aToolNames)
        assertEquals("a2a-research", decoded.steps[0].a2aAgentID)
        assertTrue(decoded.steps[0].isA2aTool)
        assertEquals(false, decoded.steps[0].isMcpTool)
    }

    @Test
    fun a2aDataPartOperatorApprovalExtractionAndRoundTrip() = kotlinx.coroutines.runBlocking {
        val clientClass = com.novogence.novobot.services.a2a.A2AClient
        val jsonCodec = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

        // 1. Standard A2A DataPart approval request is detected and structured fields are extracted
        val approvalTask = clientClass.parseA2AResultElement(
            jsonCodec.parseToJsonElement(
                """
                {
                  "id": "task-apr-1",
                  "contextId": "ctx-apr-1",
                  "status": {
                    "state": "input-required",
                    "message": {
                      "kind": "message",
                      "role": "agent",
                      "parts": [
                        { "kind": "text", "text": "Approval required to delete 5 staging rows." },
                        {
                          "kind": "data",
                          "data": {
                            "type": "approval_request",
                            "approval_id": "apr-77",
                            "action": "delete_rows",
                            "details": { "table": "staging", "count": 5 }
                          }
                        }
                      ]
                    }
                  }
                }
                """.trimIndent()
            )
        )
        val extracted = clientClass.extractApprovalRequest(approvalTask, "Ops Agent")
        assertNotNull(extracted)
        assertEquals("apr-77", extracted!!.approvalId)
        assertEquals("delete_rows", extracted.action)
        assertEquals("task-apr-1", extracted.taskId)
        assertEquals("ctx-apr-1", extracted.contextId)
        assertTrue(extracted.promptText.contains("delete 5 staging rows"))
        assertTrue(extracted.detailsJson.contains("\"table\": \"staging\""))

        val approveData = clientClass.buildApprovalResponseData(approved = true, request = extracted)
        assertEquals("approval_response", approveData["type"]?.jsonPrimitive?.content)
        assertEquals("true", approveData["approved"]?.jsonPrimitive?.content)
        assertEquals("approve", approveData["decision"]?.jsonPrimitive?.content)
        assertEquals("apr-77", approveData["approval_id"]?.jsonPrimitive?.content)
        assertEquals("delete_rows", approveData["action"]?.jsonPrimitive?.content)

        val denyData = clientClass.buildApprovalResponseData(approved = false, request = extracted)
        assertEquals("false", denyData["approved"]?.jsonPrimitive?.content)
        assertEquals("deny", denyData["decision"]?.jsonPrimitive?.content)

        // 2. Non-approval open-ended input-required question is NOT hijacked as an approval modal
        val openQuestion = clientClass.parseA2AResultElement(
            jsonCodec.parseToJsonElement(
                """
                {
                  "id": "task-q-1",
                  "contextId": "ctx-q-1",
                  "status": {
                    "state": "input-required",
                    "message": {
                      "role": "agent",
                      "parts": [ { "kind": "text", "text": "Which airport would you like to fly from?" } ]
                    }
                  }
                }
                """.trimIndent()
            )
        )
        assertNull(clientClass.extractApprovalRequest(openQuestion, "Travel Agent"))

        // 3. End-to-end HTTP JSON-RPC round-trip over local ServerSocket for both Approve and Deny
        val receivedRequests = java.util.Collections.synchronizedList(mutableListOf<String>())
        val serverSocket = java.net.ServerSocket(0, 10, java.net.InetAddress.getByName("127.0.0.1"))
        val port = serverSocket.localPort
        val serverThread = Thread {
            while (!serverSocket.isClosed) {
                val sock = try { serverSocket.accept() } catch (_: Exception) { break }
                try {
                    sock.use { s ->
                        val input = s.getInputStream()
                        val headerBuf = StringBuilder()
                        while (!headerBuf.endsWith("\r\n\r\n")) {
                            val b = input.read()
                            if (b == -1) break
                            headerBuf.append(b.toChar())
                        }
                        val headerLines = headerBuf.toString().split("\r\n")
                        val requestLine = headerLines.firstOrNull().orEmpty()
                        val contentLength = headerLines
                            .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                            ?.substringAfter(":")?.trim()?.toIntOrNull() ?: 0
                        val reqBody = if (contentLength > 0) {
                            val buf = ByteArray(contentLength)
                            var offset = 0
                            while (offset < contentLength) {
                                val r = input.read(buf, offset, contentLength - offset)
                                if (r <= 0) break
                                offset += r
                            }
                            String(buf, 0, offset, Charsets.UTF_8)
                        } else ""

                        val respJson = if (requestLine.contains("agent-card.json") || requestLine.contains("agent.json")) {
                            """{"name":"Ops Agent","url":"http://127.0.0.1:$port/rpc","protocolVersion":"0.3.0","skills":[]}"""
                        } else {
                            receivedRequests.add(reqBody)
                            val rpcObj = jsonCodec.parseToJsonElement(reqBody).jsonObject
                            val parts = rpcObj["params"]?.jsonObject?.get("message")?.jsonObject?.get("parts") as? JsonArray
                            val dataPart = parts?.firstOrNull { it.jsonObject["data"] != null }?.jsonObject?.get("data")?.jsonObject
                            if (dataPart == null) {
                                """
                                {
                                  "jsonrpc": "2.0",
                                  "id": 1,
                                  "result": {
                                    "id": "task-live-1",
                                    "contextId": "ctx-live-1",
                                    "status": {
                                      "state": "input-required",
                                      "message": {
                                        "kind": "message",
                                        "role": "agent",
                                        "parts": [
                                          { "kind": "text", "text": "Approve deployment to prod?" },
                                          { "kind": "data", "data": { "type": "approval_request", "approval_id": "apr-live", "action": "deploy_prod", "details": { "env": "prod" } } }
                                        ]
                                      }
                                    }
                                  }
                                }
                                """.trimIndent()
                            } else {
                                val approved = dataPart["approved"]?.jsonPrimitive?.content == "true"
                                val state = if (approved) "completed" else "rejected"
                                val msgText = if (approved) "Deployed to prod successfully." else "Deployment cancelled by operator."
                                """
                                {
                                  "jsonrpc": "2.0",
                                  "id": 2,
                                  "result": {
                                    "id": "task-live-1",
                                    "contextId": "ctx-live-1",
                                    "status": {
                                      "state": "$state",
                                      "message": {
                                        "kind": "message",
                                        "role": "agent",
                                        "parts": [ { "kind": "text", "text": "$msgText" } ]
                                      }
                                    }
                                  }
                                }
                                """.trimIndent()
                            }
                        }
                        val bodyBytes = respJson.toByteArray(Charsets.UTF_8)
                        val httpResp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bodyBytes.size}\r\nConnection: close\r\n\r\n"
                        val out = s.getOutputStream()
                        out.write(httpResp.toByteArray(Charsets.US_ASCII))
                        out.write(bodyBytes)
                        out.flush()
                    }
                } catch (_: Exception) {
                }
            }
        }.apply { isDaemon = true; start() }
        try {

            val cfg = com.novogence.novobot.data.models.A2AAgentConfig(
                id = "ops-1",
                name = "Ops Agent",
                url = "http://127.0.0.1:$port",
                bearerToken = "test-tok"
            )
            val a2aClient = com.novogence.novobot.services.a2a.A2AClient(cfg)

            // Approve flow
            var seenReq: com.novogence.novobot.services.a2a.A2AApprovalRequest? = null
            val approvedResult = a2aClient.invoke(
                message = "Deploy latest build",
                onRequestApproval = { req ->
                    seenReq = req
                    true
                }
            )
            assertNotNull(seenReq)
            assertEquals("apr-live", seenReq!!.approvalId)
            assertEquals("deploy_prod", seenReq!!.action)
            assertEquals(false, approvedResult.isError)
            assertTrue(approvedResult.output.contains("Deployed to prod successfully."))
            assertEquals(2, receivedRequests.size)
            assertTrue(receivedRequests[1].contains("\"taskId\":\"task-live-1\""))
            assertTrue(receivedRequests[1].contains("\"contextId\":\"ctx-live-1\""))
            assertTrue(receivedRequests[1].contains("\"approved\":true"))
            assertTrue(receivedRequests[1].contains("\"decision\":\"approve\""))
            assertTrue(receivedRequests[1].contains("\"approval_id\":\"apr-live\""))

            // Deny flow
            receivedRequests.clear()
            val deniedResult = a2aClient.invoke(
                message = "Deploy latest build",
                onRequestApproval = { false }
            )
            assertEquals(true, deniedResult.isError) // rejected state
            assertTrue(deniedResult.output.contains("Deployment cancelled by operator."))
            assertEquals(2, receivedRequests.size)
            assertTrue(receivedRequests[1].contains("\"approved\":false"))
            assertTrue(receivedRequests[1].contains("\"decision\":\"deny\""))
        } finally {
            runCatching { serverSocket.close() }
            serverThread.interrupt()
        }
    }
}



