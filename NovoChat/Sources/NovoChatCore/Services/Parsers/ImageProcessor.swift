import AppKit
import Foundation
import ImageIO
import Vision

public enum ImageProcessorError: Error, LocalizedError {
    case unreadableImage(String)
    case encodingFailed

    public var errorDescription: String? {
        switch self {
        case .unreadableImage(let name): return "Could not decode image '\(name)'."
        case .encodingFailed: return "Failed to encode image for model upload."
        }
    }
}

public enum ImageProcessor {
    public static func processImage(
        from url: URL,
        maxDimension: CGFloat = 2048,
        enableOCR: Bool = false
    ) throws -> ChatAttachment {
        let data = try Data(contentsOf: url)
        return try processImageData(
            data,
            filename: url.lastPathComponent,
            maxDimension: maxDimension,
            enableOCR: enableOCR
        )
    }

    public static func processImageData(
        _ data: Data,
        filename: String,
        maxDimension: CGFloat = 2048,
        enableOCR: Bool = false
    ) throws -> ChatAttachment {
        guard let source = CGImageSourceCreateWithData(data as CFData, nil),
              let cgImage = CGImageSourceCreateImageAtIndex(source, 0, nil) else {
            throw ImageProcessorError.unreadableImage(filename)
        }

        let resized = resizeIfNeeded(cgImage: cgImage, maxDimension: maxDimension)
        let (encodedData, mimeType) = try encodeForModel(cgImage: resized)
        let thumbnail = encodeThumbnail(cgImage: cgImage, maxDimension: 140)
        let ocrText: String? = enableOCR ? recognizeText(in: cgImage) : nil

        return ChatAttachment(
            filename: filename,
            kind: .image,
            mimeType: mimeType,
            fileSizeBytes: data.count,
            extractedText: nil,
            ocrText: ocrText,
            pageCount: nil,
            imageBase64: encodedData.base64EncodedString(),
            thumbnailData: thumbnail,
            truncated: false
        )
    }

    public static func recognizeText(in cgImage: CGImage) -> String? {
        let request = VNRecognizeTextRequest()
        request.recognitionLevel = .accurate
        request.usesLanguageCorrection = true

        let handler = VNImageRequestHandler(cgImage: cgImage, options: [:])
        do {
            try handler.perform([request])
            let observations = request.results ?? []
            let lines = observations.compactMap { $0.topCandidates(1).first?.string }
            let joined = lines.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
            return joined.isEmpty ? nil : joined
        } catch {
            return nil
        }
    }

    private static func resizeIfNeeded(cgImage: CGImage, maxDimension: CGFloat) -> CGImage {
        let width = CGFloat(cgImage.width)
        let height = CGFloat(cgImage.height)
        let longest = max(width, height)
        guard longest > maxDimension, longest > 0 else { return cgImage }

        let scale = maxDimension / longest
        let newWidth = max(1, Int(width * scale))
        let newHeight = max(1, Int(height * scale))

        let colorSpace = cgImage.colorSpace ?? CGColorSpaceCreateDeviceRGB()
        guard let context = CGContext(
            data: nil,
            width: newWidth,
            height: newHeight,
            bitsPerComponent: 8,
            bytesPerRow: 0,
            space: colorSpace,
            bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue
        ) else {
            return cgImage
        }
        context.interpolationQuality = .high
        context.draw(cgImage, in: CGRect(x: 0, y: 0, width: newWidth, height: newHeight))
        return context.makeImage() ?? cgImage
    }

    private static func encodeForModel(cgImage: CGImage) throws -> (Data, String) {
        let bitmap = NSBitmapImageRep(cgImage: cgImage)
        if let jpeg = bitmap.representation(using: .jpeg, properties: [.compressionFactor: 0.85]) {
            return (jpeg, "image/jpeg")
        }
        if let png = bitmap.representation(using: .png, properties: [:]) {
            return (png, "image/png")
        }
        throw ImageProcessorError.encodingFailed
    }

    private static func encodeThumbnail(cgImage: CGImage, maxDimension: CGFloat) -> Data? {
        let thumb = resizeIfNeeded(cgImage: cgImage, maxDimension: maxDimension)
        let bitmap = NSBitmapImageRep(cgImage: thumb)
        return bitmap.representation(using: .jpeg, properties: [.compressionFactor: 0.75])
    }
}
