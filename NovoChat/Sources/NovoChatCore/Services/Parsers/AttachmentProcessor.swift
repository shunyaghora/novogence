import Foundation
import UniformTypeIdentifiers

public enum AttachmentProcessorError: Error, LocalizedError {
    case unreadableFile(String)
    case emptyDocument(String)

    public var errorDescription: String? {
        switch self {
        case .unreadableFile(let name):
            return "Could not read '\(name)'. Ensure the file exists and is accessible."
        case .emptyDocument(let name):
            return "No readable text could be extracted from '\(name)'."
        }
    }
}

public struct AttachmentProcessingOptions: Sendable {
    public var maxDocumentCharacters: Int
    public var enableImageOCR: Bool
    public var enableScannedPDFOCR: Bool
    public var maxImageDimension: CGFloat

    public init(
        maxDocumentCharacters: Int = 60_000,
        enableImageOCR: Bool = false,
        enableScannedPDFOCR: Bool = true,
        maxImageDimension: CGFloat = 2048
    ) {
        self.maxDocumentCharacters = maxDocumentCharacters
        self.enableImageOCR = enableImageOCR
        self.enableScannedPDFOCR = enableScannedPDFOCR
        self.maxImageDimension = maxImageDimension
    }
}

public enum AttachmentProcessor {
    private static let imageExtensions: Set<String> = [
        "png", "jpg", "jpeg", "webp", "gif", "heic", "heif", "tiff", "tif", "bmp"
    ]

    public static func processFile(
        at url: URL,
        options: AttachmentProcessingOptions = AttachmentProcessingOptions()
    ) throws -> ChatAttachment {
        let accessed = url.startAccessingSecurityScopedResource()
        defer { if accessed { url.stopAccessingSecurityScopedResource() } }

        let filename = url.lastPathComponent
        let ext = url.pathExtension.lowercased()
        let attrs = try? FileManager.default.attributesOfItem(atPath: url.path)
        let fileSize = (attrs?[.size] as? NSNumber)?.intValue ?? 0

        if imageExtensions.contains(ext) {
            return try ImageProcessor.processImage(
                from: url,
                maxDimension: options.maxImageDimension,
                enableOCR: options.enableImageOCR
            )
        }

        var extractedText: String
        var pageCount: Int?
        let mimeType = UTType(filenameExtension: ext)?.preferredMIMEType ?? "text/plain"

        switch ext {
        case "pdf":
            let result = try PDFParser.extractText(
                from: url,
                enableOCRForScannedPages: options.enableScannedPDFOCR
            )
            extractedText = result.text
            pageCount = result.pageCount

        case "docx":
            extractedText = try OfficeDocumentParser.parseDOCX(at: url)

        case "xlsx":
            extractedText = try OfficeDocumentParser.parseXLSX(at: url)

        case "doc", "rtf", "rtfd", "odt":
            extractedText = try OfficeDocumentParser.parseWithAttributedString(at: url)

        case "html", "htm":
            let raw = try readStringWithFallbackEncoding(at: url)
            extractedText = OfficeDocumentParser.stripHTMLToText(raw)

        case "csv":
            let raw = try readStringWithFallbackEncoding(at: url)
            extractedText = OfficeDocumentParser.parseDelimitedText(raw, delimiter: ",")

        case "tsv":
            let raw = try readStringWithFallbackEncoding(at: url)
            extractedText = OfficeDocumentParser.parseDelimitedText(raw, delimiter: "\t")

        default:
            extractedText = try readStringWithFallbackEncoding(at: url)
        }

        let trimmed = extractedText.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            throw AttachmentProcessorError.emptyDocument(filename)
        }

        let originalCount = trimmed.count
        var finalText = trimmed
        var truncated = false
        if options.maxDocumentCharacters > 0 && originalCount > options.maxDocumentCharacters {
            let cutIndex = trimmed.index(trimmed.startIndex, offsetBy: options.maxDocumentCharacters)
            finalText = String(trimmed[..<cutIndex]) + "\n\n[... Document truncated at \(options.maxDocumentCharacters) of \(originalCount) characters ...]"
            truncated = true
        }

        return ChatAttachment(
            filename: filename,
            kind: .document,
            mimeType: mimeType,
            fileSizeBytes: fileSize,
            extractedText: finalText,
            ocrText: nil,
            pageCount: pageCount,
            imageBase64: nil,
            thumbnailData: nil,
            truncated: truncated,
            originalCharacterCount: originalCount
        )
    }

    private static func readStringWithFallbackEncoding(at url: URL) throws -> String {
        let data = try Data(contentsOf: url)
        if let utf8 = String(data: data, encoding: .utf8) {
            return utf8
        }
        if let utf16 = String(data: data, encoding: .utf16) {
            return utf16
        }
        if let latin1 = String(data: data, encoding: .isoLatin1) {
            return latin1
        }
        throw AttachmentProcessorError.unreadableFile(url.lastPathComponent)
    }
}
