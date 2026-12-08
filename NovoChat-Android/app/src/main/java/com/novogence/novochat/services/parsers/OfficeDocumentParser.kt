package com.novogence.novochat.services.parsers

import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory

object OfficeDocumentParser {
    // MARK: - DOCX (Pure Local ZIP + XML)

    fun parseDOCX(inputStream: InputStream): String {
        val entries = readZipEntries(inputStream, setOf("word/document.xml"))
        val docBytes = entries["word/document.xml"]
            ?: throw IllegalArgumentException("Missing word/document.xml inside DOCX archive.")
        return extractDocxXmlText(docBytes)
    }

    fun extractDocxXmlText(xmlBytes: ByteArray): String {
        val out = StringBuilder()
        var inText = false
        var inTableCell = false

        parseXml(xmlBytes, object : DefaultHandler() {
            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                when (cleanLocalName(localName, qName)) {
                    "t" -> inText = true
                    "tab" -> out.append('\t')
                    "br", "cr" -> out.append('\n')
                    "tc" -> inTableCell = true
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inText) out.append(ch, start, length)
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                when (cleanLocalName(localName, qName)) {
                    "t" -> inText = false
                    "p" -> out.append(if (inTableCell) " " else "\n")
                    "tc" -> {
                        inTableCell = false
                        out.append(" | ")
                    }

                    "tr" -> out.append('\n')
                }
            }
        })
        return out.toString().trim()
    }

    // MARK: - XLSX (Pure Local ZIP + XML -> Markdown Tables)

    fun parseXLSX(inputStream: InputStream): String {
        val entries = readZipEntriesMatching(inputStream) { name ->
            name == "xl/sharedStrings.xml" || (name.startsWith("xl/worksheets/") && name.endsWith(".xml"))
        }

        val sharedStrings = entries["xl/sharedStrings.xml"]?.let(::extractSharedStrings) ?: emptyList()
        val sheetNames = entries.keys
            .filter { it.startsWith("xl/worksheets/") && it.endsWith(".xml") }
            .sortedWith(compareBy({ naturalOrderKey(it) }, { it }))

        val sections = mutableListOf<String>()
        for (sheetPath in sheetNames) {
            val bytes = entries[sheetPath] ?: continue
            val rows = extractSheetRows(bytes, sharedStrings).filter { row ->
                row.any { it.isNotBlank() }
            }
            if (rows.isNotEmpty()) {
                val sheetTitle = sheetPath.substringAfterLast('/').removeSuffix(".xml")
                sections.add("### $sheetTitle\n${formatMarkdownTable(rows)}")
            }
        }
        return sections.joinToString("\n\n")
    }

    private fun extractSharedStrings(xmlBytes: ByteArray): List<String> {
        val strings = mutableListOf<String>()
        var inSi = false
        var inT = false
        val current = StringBuilder()

        parseXml(xmlBytes, object : DefaultHandler() {
            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                val local = cleanLocalName(localName, qName)
                if (local == "si") {
                    inSi = true
                    current.clear()
                } else if (local == "t" && inSi) {
                    inT = true
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inT) current.append(ch, start, length)
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                val local = cleanLocalName(localName, qName)
                if (local == "t") {
                    inT = false
                } else if (local == "si") {
                    inSi = false
                    strings.add(current.toString())
                }
            }
        })
        return strings
    }

    private fun extractSheetRows(xmlBytes: ByteArray, sharedStrings: List<String>): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var currentRow = mutableListOf<String>()
        var cellType = ""
        var cellColIndex: Int? = null
        val cellValue = StringBuilder()
        var capturing = false

        parseXml(xmlBytes, object : DefaultHandler() {
            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                when (cleanLocalName(localName, qName)) {
                    "row" -> currentRow = mutableListOf()
                    "c" -> {
                        cellType = attributes?.getValue("t").orEmpty()
                        cellColIndex = attributes?.getValue("r")?.let(::columnIndexFromRef)
                        cellValue.clear()
                    }

                    "v", "t" -> capturing = true
                }
            }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (capturing) cellValue.append(ch, start, length)
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                when (cleanLocalName(localName, qName)) {
                    "v", "t" -> capturing = false
                    "c" -> {
                        val rawVal = cellValue.toString()
                        val resolved = if (cellType == "s") {
                            val idx = rawVal.trim().toIntOrNull()
                            if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else rawVal
                        } else {
                            rawVal
                        }
                        val col = cellColIndex
                        if (col != null) {
                            while (currentRow.size < col) currentRow.add("")
                            if (currentRow.size == col) {
                                currentRow.add(resolved)
                            } else {
                                currentRow[col] = resolved
                            }
                        } else {
                            currentRow.add(resolved)
                        }
                        cellValue.clear()
                    }

                    "row" -> rows.add(currentRow)
                }
            }
        })
        return rows
    }

    // MARK: - PPTX (Pure Local ZIP + XML)

    fun parsePPTX(inputStream: InputStream): String {
        val entries = readZipEntriesMatching(inputStream) { name ->
            name.startsWith("ppt/slides/slide") && name.endsWith(".xml")
        }
        val slides = entries.keys.sortedWith(compareBy({ naturalOrderKey(it) }, { it }))
        val sections = mutableListOf<String>()
        slides.forEachIndexed { idx, path ->
            val bytes = entries[path] ?: return@forEachIndexed
            val sb = StringBuilder()
            var inT = false
            parseXml(bytes, object : DefaultHandler() {
                override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
                    if (cleanLocalName(localName, qName) == "t") inT = true
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    if (inT) sb.append(ch, start, length)
                }

                override fun endElement(uri: String?, localName: String?, qName: String?) {
                    val local = cleanLocalName(localName, qName)
                    if (local == "t") inT = false
                    else if (local == "p") sb.append('\n')
                }
            })
            val text = sb.toString().trim()
            if (text.isNotEmpty()) {
                sections.add("### Slide ${idx + 1}\n$text")
            }
        }
        return sections.joinToString("\n\n")
    }

    // MARK: - ODT (Pure Local ZIP + XML)

    fun parseODT(inputStream: InputStream): String {
        val entries = readZipEntries(inputStream, setOf("content.xml"))
        val bytes = entries["content.xml"] ?: return ""
        val out = StringBuilder()
        parseXml(bytes, object : DefaultHandler() {
            override fun characters(ch: CharArray, start: Int, length: Int) {
                out.append(ch, start, length)
            }

            override fun endElement(uri: String?, localName: String?, qName: String?) {
                val local = cleanLocalName(localName, qName)
                if (local == "p" || local == "h") out.append('\n')
            }
        })
        return out.toString().trim()
    }

    // MARK: - RTF (Local Plain-Text Stripper)

    fun parseRTF(raw: String): String {
        val sb = StringBuilder()
        var i = 0
        var skipGroupDepth = 0
        var depth = 0
        val skippedDestinations = setOf("fonttbl", "colortbl", "stylesheet", "info", "pict", "header", "footer")

        while (i < raw.length) {
            val ch = raw[i]
            when (ch) {
                '{' -> {
                    depth++
                    i++
                }

                '}' -> {
                    if (skipGroupDepth == depth) skipGroupDepth = 0
                    depth = (depth - 1).coerceAtLeast(0)
                    i++
                }

                '\\' -> {
                    if (i + 1 >= raw.length) break
                    val next = raw[i + 1]
                    if (next == '\\' || next == '{' || next == '}') {
                        if (skipGroupDepth == 0) sb.append(next)
                        i += 2
                    } else if (next == '\'') {
                        val hex = raw.substring((i + 2).coerceAtMost(raw.length), (i + 4).coerceAtMost(raw.length))
                        val code = hex.toIntOrNull(16)
                        if (code != null && skipGroupDepth == 0) sb.append(code.toChar())
                        i += 4
                    } else if (next == '*' || next == '~') {
                        if (next == '~' && skipGroupDepth == 0) sb.append(' ')
                        i += 2
                    } else {
                        var j = i + 1
                        while (j < raw.length && raw[j].isLetter()) j++
                        val word = raw.substring(i + 1, j)
                        while (j < raw.length && (raw[j].isDigit() || raw[j] == '-')) j++
                        if (j < raw.length && raw[j] == ' ') j++
                        if (word in skippedDestinations && skipGroupDepth == 0) {
                            skipGroupDepth = depth
                        } else if (skipGroupDepth == 0) {
                            when (word) {
                                "par", "line" -> sb.append('\n')
                                "tab" -> sb.append('\t')
                            }
                        }
                        i = j
                    }
                }

                '\r', '\n' -> i++
                else -> {
                    if (skipGroupDepth == 0) sb.append(ch)
                    i++
                }
            }
        }
        return sb.toString().trim()
    }

    // MARK: - CSV / TSV

    fun parseDelimitedText(text: String, delimiter: Char): String {
        val rows = mutableListOf<List<String>>()
        var currentRow = mutableListOf<String>()
        val currentField = StringBuilder()
        var inQuotes = false
        var i = 0

        while (i < text.length) {
            val ch = text[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length && text[i + 1] == '"') {
                        currentField.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    currentField.append(ch)
                }
            } else {
                when (ch) {
                    '"' -> inQuotes = true
                    delimiter -> {
                        currentRow.add(currentField.toString())
                        currentField.clear()
                    }

                    '\r', '\n' -> {
                        if (ch == '\r' && i + 1 < text.length && text[i + 1] == '\n') i++
                        currentRow.add(currentField.toString())
                        rows.add(currentRow)
                        currentRow = mutableListOf()
                        currentField.clear()
                    }

                    else -> currentField.append(ch)
                }
            }
            i++
        }
        if (currentField.isNotEmpty() || currentRow.isNotEmpty()) {
            currentRow.add(currentField.toString())
            rows.add(currentRow)
        }
        val nonEmpty = rows.filter { row -> row.any { it.isNotEmpty() } }
        return formatMarkdownTable(nonEmpty)
    }

    // MARK: - HTML to Clean Plain Text

    private val removableHtmlPatterns = listOf(
        Regex("""<script[^>]*>.*?</script>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
        Regex("""<style[^>]*>.*?</style>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
        Regex("""<noscript[^>]*>.*?</noscript>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
        Regex("""<svg[^>]*>.*?</svg>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)),
        Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
    )
    private val blockTagRegex = Regex(
        """</?(p|div|br|li|tr|h[1-6]|section|article|blockquote|hr)[^>]*>""",
        RegexOption.IGNORE_CASE
    )
    private val anyTagRegex = Regex("""<[^>]+>""", RegexOption.DOT_MATCHES_ALL)
    private val decEntityRegex = Regex("""&#(\d+);""")
    private val hexEntityRegex = Regex("""&#x([0-9a-fA-F]+);""")

    fun stripHTMLToText(html: String): String {
        var text = html
        for (regex in removableHtmlPatterns) {
            text = regex.replace(text, " ")
        }
        text = blockTagRegex.replace(text, "\n")
        text = anyTagRegex.replace(text, "")
        text = decodeHTMLEntities(text)
        return text.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    fun decodeHTMLEntities(input: String): String {
        var result = input
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&hellip;", "...")

        result = decEntityRegex.replace(result) { match ->
            val code = match.groupValues[1].toIntOrNull()
            if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else match.value
        }
        result = hexEntityRegex.replace(result) { match ->
            val code = match.groupValues[1].toIntOrNull(16)
            if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else match.value
        }
        return result
    }

    // MARK: - Helpers

    fun formatMarkdownTable(rows: List<List<String>>): String {
        if (rows.isEmpty()) return ""
        val colCount = rows.maxOfOrNull { it.size } ?: 0
        if (colCount <= 0) return ""

        fun cleanCell(s: String): String = s
            .replace("|", "\\|")
            .replace("\n", " ")
            .trim()

        val lines = mutableListOf<String>()
        rows.forEachIndexed { idx, row ->
            val padded = MutableList(colCount) { c ->
                if (c < row.size) cleanCell(row[c]) else ""
            }
            lines.add("| " + padded.joinToString(" | ") + " |")
            if (idx == 0) {
                lines.add("| " + List(colCount) { "---" }.joinToString(" | ") + " |")
            }
        }
        return lines.joinToString("\n")
    }

    private fun readZipEntries(inputStream: InputStream, targetNames: Set<String>): Map<String, ByteArray> {
        return readZipEntriesMatching(inputStream) { it in targetNames }
    }

    private fun readZipEntriesMatching(
        inputStream: InputStream,
        predicate: (String) -> Boolean
    ): Map<String, ByteArray> {
        val result = mutableMapOf<String, ByteArray>()
        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && predicate(entry.name)) {
                    result[entry.name] = zis.readBytes()
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return result
    }

    private fun parseXml(bytes: ByteArray, handler: DefaultHandler) {
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = false
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        factory.newSAXParser().parse(ByteArrayInputStream(bytes), handler)
    }

    private fun cleanLocalName(localName: String?, qName: String?): String {
        val raw = if (!qName.isNullOrEmpty()) qName else localName.orEmpty()
        return raw.substringAfterLast(':')
    }

    private fun columnIndexFromRef(ref: String): Int? {
        val letters = ref.takeWhile { it.isLetter() }.uppercase()
        if (letters.isEmpty()) return null
        var index = 0
        for (ch in letters) {
            index = index * 26 + (ch.code - 'A'.code + 1)
        }
        return (index - 1).coerceAtLeast(0)
    }

    private fun naturalOrderKey(path: String): Int {
        val digits = Regex("""(\d+)""").find(path.substringAfterLast('/'))?.groupValues?.get(1)
        return digits?.toIntOrNull() ?: Int.MAX_VALUE
    }
}
