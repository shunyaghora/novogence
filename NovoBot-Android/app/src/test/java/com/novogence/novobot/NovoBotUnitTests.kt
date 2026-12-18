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
import com.novogence.novobot.phoneuse.risk.RiskCategory
import com.novogence.novobot.phoneuse.risk.RiskGuard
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
}
