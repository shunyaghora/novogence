import AppKit
import Foundation

public enum OfficeDocumentParser {
    // MARK: - DOCX (Pure Local ZIP + XML)

    public static func parseDOCX(at url: URL) throws -> String {
        let tempDir = try unzipToTemporaryDirectory(url: url)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        let docXML = tempDir.appendingPathComponent("word/document.xml")
        guard FileManager.default.fileExists(atPath: docXML.path) else {
            return try parseWithAttributedString(at: url)
        }
        let xmlData = try Data(contentsOf: docXML)
        let delegate = DOCXTextExtractor()
        let parser = XMLParser(data: xmlData)
        parser.delegate = delegate
        parser.parse()
        let extracted = delegate.output.trimmingCharacters(in: .whitespacesAndNewlines)
        if extracted.isEmpty {
            return try parseWithAttributedString(at: url)
        }
        return extracted
    }

    // MARK: - XLSX (Pure Local ZIP + XML -> Markdown Tables)

    public static func parseXLSX(at url: URL) throws -> String {
        let tempDir = try unzipToTemporaryDirectory(url: url)
        defer { try? FileManager.default.removeItem(at: tempDir) }

        // 1. Load shared strings if present
        var sharedStrings: [String] = []
        let sharedStringsURL = tempDir.appendingPathComponent("xl/sharedStrings.xml")
        if let ssData = try? Data(contentsOf: sharedStringsURL) {
            let ssDelegate = XLSXSharedStringsExtractor()
            let parser = XMLParser(data: ssData)
            parser.delegate = ssDelegate
            parser.parse()
            sharedStrings = ssDelegate.strings
        }

        // 2. Discover worksheets
        let sheetsDir = tempDir.appendingPathComponent("xl/worksheets")
        guard let sheetFiles = try? FileManager.default.contentsOfDirectory(
            at: sheetsDir,
            includingPropertiesForKeys: nil
        ) else {
            return ""
        }

        let sortedSheets = sheetFiles
            .filter { $0.pathExtension.lowercased() == "xml" }
            .sorted { $0.lastPathComponent.localizedStandardCompare($1.lastPathComponent) == .orderedAscending }

        var outputSections: [String] = []
        for sheetURL in sortedSheets {
            guard let data = try? Data(contentsOf: sheetURL) else { continue }
            let sheetDelegate = XLSXSheetExtractor(sharedStrings: sharedStrings)
            let parser = XMLParser(data: data)
            parser.delegate = sheetDelegate
            parser.parse()

            let rows = sheetDelegate.rows.filter { row in
                row.contains { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
            }
            if !rows.isEmpty {
                let sheetName = sheetURL.deletingPathExtension().lastPathComponent
                let table = formatMarkdownTable(rows: rows)
                outputSections.append("### \(sheetName)\n\(table)")
            }
        }
        return outputSections.joined(separator: "\n\n")
    }

    // MARK: - CSV / TSV

    public static func parseDelimitedText(_ text: String, delimiter: Character) -> String {
        var rows: [[String]] = []
        var currentRow: [String] = []
        var currentField = ""
        var inQuotes = false
        let chars = Array(text)
        var i = 0

        while i < chars.count {
            let ch = chars[i]
            if inQuotes {
                if ch == "\"" {
                    if i + 1 < chars.count && chars[i + 1] == "\"" {
                        currentField.append("\"")
                        i += 1
                    } else {
                        inQuotes = false
                    }
                } else {
                    currentField.append(ch)
                }
            } else {
                if ch == "\"" {
                    inQuotes = true
                } else if ch == delimiter {
                    currentRow.append(currentField)
                    currentField = ""
                } else if ch == "\r" || ch == "\n" {
                    if ch == "\r" && i + 1 < chars.count && chars[i + 1] == "\n" {
                        i += 1
                    }
                    currentRow.append(currentField)
                    rows.append(currentRow)
                    currentRow = []
                    currentField = ""
                } else {
                    currentField.append(ch)
                }
            }
            i += 1
        }
        if !currentField.isEmpty || !currentRow.isEmpty {
            currentRow.append(currentField)
            rows.append(currentRow)
        }
        let nonEmpty = rows.filter { $0.contains { !$0.isEmpty } }
        return formatMarkdownTable(rows: nonEmpty)
    }

    // MARK: - RTF / DOC / ODT via AppKit NSAttributedString

    public static func parseWithAttributedString(at url: URL) throws -> String {
        let attributed = try NSAttributedString(url: url, options: [:], documentAttributes: nil)
        return attributed.string
    }

    // MARK: - HTML to Clean Plain Text

    public static func stripHTMLToText(_ html: String) -> String {
        var text = html
        // Remove script, style, noscript, svg blocks
        let removablePatterns = [
            "(?is)<script[^>]*>.*?</script>",
            "(?is)<style[^>]*>.*?</style>",
            "(?is)<noscript[^>]*>.*?</noscript>",
            "(?is)<svg[^>]*>.*?</svg>",
            "(?is)<!--.*?-->"
        ]
        for pattern in removablePatterns {
            if let regex = try? NSRegularExpression(pattern: pattern) {
                text = regex.stringByReplacingMatches(
                    in: text,
                    range: NSRange(text.startIndex..., in: text),
                    withTemplate: " "
                )
            }
        }
        // Convert block breaks to newlines
        if let blockRegex = try? NSRegularExpression(pattern: "(?i)</?(p|div|br|li|tr|h[1-6]|section|article|blockquote|hr)[^>]*>") {
            text = blockRegex.stringByReplacingMatches(
                in: text,
                range: NSRange(text.startIndex..., in: text),
                withTemplate: "\n"
            )
        }
        // Strip remaining tags
        if let tagRegex = try? NSRegularExpression(pattern: "(?s)<[^>]+>") {
            text = tagRegex.stringByReplacingMatches(
                in: text,
                range: NSRange(text.startIndex..., in: text),
                withTemplate: ""
            )
        }
        text = decodeHTMLEntities(text)
        // Collapse excessive whitespace and blank lines
        let lines = text
            .components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
        return lines.joined(separator: "\n")
    }

    public static func decodeHTMLEntities(_ input: String) -> String {
        var result = input
        let named: [(String, String)] = [
            ("&nbsp;", " "),
            ("&amp;", "&"),
            ("&lt;", "<"),
            ("&gt;", ">"),
            ("&quot;", "\""),
            ("&#39;", "'"),
            ("&apos;", "'"),
            ("&mdash;", "—"),
            ("&ndash;", "–"),
            ("&hellip;", "...")
        ]
        for (entity, replacement) in named {
            result = result.replacingOccurrences(of: entity, with: replacement)
        }
        // Numeric entities &#123; and &#x1F;
        if let decRegex = try? NSRegularExpression(pattern: "&#(\\d+);") {
            let matches = decRegex.matches(in: result, range: NSRange(result.startIndex..., in: result)).reversed()
            for match in matches {
                if let range = Range(match.range, in: result),
                   let numRange = Range(match.range(at: 1), in: result),
                   let code = UInt32(result[numRange]),
                   let scalar = UnicodeScalar(code) {
                    result.replaceSubrange(range, with: String(scalar))
                }
            }
        }
        if let hexRegex = try? NSRegularExpression(pattern: "&#x([0-9a-fA-F]+);") {
            let matches = hexRegex.matches(in: result, range: NSRange(result.startIndex..., in: result)).reversed()
            for match in matches {
                if let range = Range(match.range, in: result),
                   let hexRange = Range(match.range(at: 1), in: result),
                   let code = UInt32(result[hexRange], radix: 16),
                   let scalar = UnicodeScalar(code) {
                    result.replaceSubrange(range, with: String(scalar))
                }
            }
        }
        return result
    }

    // MARK: - Helpers

    private static func formatMarkdownTable(rows: [[String]]) -> String {
        guard !rows.isEmpty else { return "" }
        let colCount = rows.map(\.count).max() ?? 0
        guard colCount > 0 else { return "" }

        func cleanCell(_ s: String) -> String {
            s.replacingOccurrences(of: "|", with: "\\|")
                .replacingOccurrences(of: "\n", with: " ")
                .trimmingCharacters(in: .whitespaces)
        }

        var lines: [String] = []
        for (idx, row) in rows.enumerated() {
            var padded = row.map(cleanCell)
            while padded.count < colCount { padded.append("") }
            lines.append("| " + padded.joined(separator: " | ") + " |")
            if idx == 0 {
                lines.append("| " + Array(repeating: "---", count: colCount).joined(separator: " | ") + " |")
            }
        }
        return lines.joined(separator: "\n")
    }

    private static func unzipToTemporaryDirectory(url: URL) throws -> URL {
        let tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("novochat-unzip-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)

        let process = Process()
        process.executableURL = URL(fileURLWithPath: "/usr/bin/unzip")
        process.arguments = ["-qq", "-o", url.path, "-d", tempDir.path]
        process.standardOutput = Pipe()
        process.standardError = Pipe()
        try process.run()
        process.waitUntilExit()
        return tempDir
    }
}

private final class DOCXTextExtractor: NSObject, XMLParserDelegate {
    var output = ""
    private var currentText = ""
    private var inTextElement = false
    private var inTableCell = false

    func parser(
        _ parser: XMLParser,
        didStartElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?,
        attributes attributeDict: [String: String] = [:]
    ) {
        let local = elementName.components(separatedBy: ":").last ?? elementName
        switch local {
        case "t":
            inTextElement = true
        case "tab":
            output += "\t"
        case "br", "cr":
            output += "\n"
        case "tc":
            inTableCell = true
        default:
            break
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        if inTextElement {
            currentText += string
        }
    }

    func parser(
        _ parser: XMLParser,
        didEndElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?
    ) {
        let local = elementName.components(separatedBy: ":").last ?? elementName
        switch local {
        case "t":
            output += currentText
            currentText = ""
            inTextElement = false
        case "p":
            output += inTableCell ? " " : "\n"
        case "tc":
            inTableCell = false
            output += " | "
        case "tr":
            output += "\n"
        default:
            break
        }
    }
}

private final class XLSXSharedStringsExtractor: NSObject, XMLParserDelegate {
    var strings: [String] = []
    private var currentItem = ""
    private var inSI = false
    private var inT = false

    func parser(
        _ parser: XMLParser,
        didStartElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?,
        attributes attributeDict: [String: String] = [:]
    ) {
        let local = elementName.components(separatedBy: ":").last ?? elementName
        if local == "si" {
            inSI = true
            currentItem = ""
        } else if local == "t" && inSI {
            inT = true
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        if inT { currentItem += string }
    }

    func parser(
        _ parser: XMLParser,
        didEndElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?
    ) {
        let local = elementName.components(separatedBy: ":").last ?? elementName
        if local == "t" {
            inT = false
        } else if local == "si" {
            inSI = false
            strings.append(currentItem)
        }
    }
}

private final class XLSXSheetExtractor: NSObject, XMLParserDelegate {
    let sharedStrings: [String]
    var rows: [[String]] = []

    private var currentRow: [String] = []
    private var currentCellType: String = ""
    private var currentCellColIndex: Int?
    private var currentValue = ""
    private var capturingValue = false

    init(sharedStrings: [String]) {
        self.sharedStrings = sharedStrings
    }

    func parser(
        _ parser: XMLParser,
        didStartElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?,
        attributes attributeDict: [String: String] = [:]
    ) {
        let local = elementName.components(separatedBy: ":").last ?? elementName
        switch local {
        case "row":
            currentRow = []
        case "c":
            currentCellType = attributeDict["t"] ?? ""
            currentCellColIndex = attributeDict["r"].flatMap(Self.columnIndex(fromCellRef:))
            currentValue = ""
        case "v", "t":
            capturingValue = true
        default:
            break
        }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        if capturingValue { currentValue += string }
    }

    func parser(
        _ parser: XMLParser,
        didEndElement elementName: String,
        namespaceURI: String?,
        qualifiedName qName: String?
    ) {
        let local = elementName.components(separatedBy: ":").last ?? elementName
        switch local {
        case "v", "t":
            capturingValue = false
        case "c":
            let resolved: String
            if currentCellType == "s", let idx = Int(currentValue.trimmingCharacters(in: .whitespaces)),
               sharedStrings.indices.contains(idx) {
                resolved = sharedStrings[idx]
            } else {
                resolved = currentValue
            }
            if let col = currentCellColIndex {
                while currentRow.count < col {
                    currentRow.append("")
                }
                if currentRow.count == col {
                    currentRow.append(resolved)
                } else {
                    currentRow[col] = resolved
                }
            } else {
                currentRow.append(resolved)
            }
            currentValue = ""
        case "row":
            rows.append(currentRow)
        default:
            break
        }
    }

    private static func columnIndex(fromCellRef ref: String) -> Int? {
        let letters = ref.prefix { $0.isLetter }.uppercased()
        guard !letters.isEmpty else { return nil }
        var index = 0
        for scalar in letters.unicodeScalars {
            index = index * 26 + Int(scalar.value - 64)
        }
        return max(0, index - 1)
    }
}
