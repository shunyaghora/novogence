import AppKit
import Foundation
import PDFKit

public enum PDFParserError: Error, LocalizedError {
    case unreadablePDF(String)

    public var errorDescription: String? {
        switch self {
        case .unreadablePDF(let name):
            return "Unable to open PDF file '\(name)'."
        }
    }
}

public struct PDFExtractionResult: Sendable {
    public var text: String
    public var pageCount: Int
    public var ocrPagesUsed: Int
}

public enum PDFParser {
    public static func extractText(
        from url: URL,
        enableOCRForScannedPages: Bool = true
    ) throws -> PDFExtractionResult {
        guard let document = PDFDocument(url: url) else {
            throw PDFParserError.unreadablePDF(url.lastPathComponent)
        }

        let pageCount = document.pageCount
        var sections: [String] = []
        var ocrPagesUsed = 0

        for idx in 0..<pageCount {
            guard let page = document.page(at: idx) else { continue }
            var pageText = (page.string ?? "").trimmingCharacters(in: .whitespacesAndNewlines)

            if pageText.count < 20 && enableOCRForScannedPages {
                if let rendered = renderPageToCGImage(page: page),
                   let ocr = ImageProcessor.recognizeText(in: rendered),
                   !ocr.isEmpty {
                    pageText = ocr
                    ocrPagesUsed += 1
                }
            }

            if !pageText.isEmpty {
                sections.append("--- Page \(idx + 1) ---\n\(pageText)")
            }
        }

        let combined = sections.joined(separator: "\n\n")
        return PDFExtractionResult(
            text: combined,
            pageCount: pageCount,
            ocrPagesUsed: ocrPagesUsed
        )
    }

    private static func renderPageToCGImage(page: PDFPage, scale: CGFloat = 2.0) -> CGImage? {
        let bounds = page.bounds(for: .mediaBox)
        guard bounds.width > 0 && bounds.height > 0 else { return nil }
        let width = min(Int(bounds.width * scale), 3000)
        let height = min(Int(bounds.height * scale), 3000)
        guard width > 0 && height > 0 else { return nil }

        let colorSpace = CGColorSpaceCreateDeviceRGB()
        guard let ctx = CGContext(
            data: nil,
            width: width,
            height: height,
            bitsPerComponent: 8,
            bytesPerRow: 0,
            space: colorSpace,
            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
        ) else {
            return nil
        }

        ctx.setFillColor(NSColor.white.cgColor)
        ctx.fill(CGRect(x: 0, y: 0, width: width, height: height))

        let scaleX = CGFloat(width) / bounds.width
        let scaleY = CGFloat(height) / bounds.height
        ctx.scaleBy(x: scaleX, y: scaleY)
        ctx.translateBy(x: -bounds.origin.x, y: -bounds.origin.y)
        page.draw(with: .mediaBox, to: ctx)
        return ctx.makeImage()
    }
}
