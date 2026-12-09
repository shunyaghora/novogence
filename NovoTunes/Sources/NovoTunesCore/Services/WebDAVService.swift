import Foundation

public struct WebDAVEntry: Equatable, Sendable {
    public let url: URL
    public let displayName: String
    public let isCollection: Bool
    public let contentLength: Int64?

    public init(url: URL, displayName: String, isCollection: Bool, contentLength: Int64? = nil) {
        self.url = url
        self.displayName = displayName
        self.isCollection = isCollection
        self.contentLength = contentLength
    }
}

public enum WebDAVError: LocalizedError, Sendable {
    case invalidURL(String)
    case httpError(statusCode: Int, url: String)
    case invalidResponse

    public var errorDescription: String? {
        switch self {
        case .invalidURL(let raw):
            return "Invalid WebDAV URL: \(raw). Use an http:// or https:// URL."
        case .httpError(let code, let url):
            return "WebDAV server returned HTTP \(code) for \(url). Check credentials and permissions."
        case .invalidResponse:
            return "Unexpected response from WebDAV server."
        }
    }
}

public enum WebDAVXMLParser {
    /// Parses a WebDAV RFC 4918 `PROPFIND` XML multistatus response into normalized `WebDAVEntry` items.
    public static func parse(data: Data, baseURL: URL) -> [WebDAVEntry] {
        let delegate = MultistatusParserDelegate(baseURL: baseURL)
        let parser = XMLParser(data: data)
        parser.delegate = delegate
        parser.shouldProcessNamespaces = true
        parser.parse()
        return delegate.entries
    }

    private final class MultistatusParserDelegate: NSObject, XMLParserDelegate {
        let baseURL: URL
        var entries: [WebDAVEntry] = []

        private var inResponse = false
        private var currentElement = ""
        private var currentText = ""

        private var href: String?
        private var displayName: String?
        private var isCollection = false
        private var contentLength: Int64?

        init(baseURL: URL) {
            self.baseURL = baseURL
        }

        private func localName(_ elementName: String) -> String {
            if let colon = elementName.lastIndex(of: ":") {
                return String(elementName[elementName.index(after: colon)...]).lowercased()
            }
            return elementName.lowercased()
        }

        func parser(
            _ parser: XMLParser,
            didStartElement elementName: String,
            namespaceURI: String?,
            qualifiedName qName: String?,
            attributes attributeDict: [String: String] = [:]
        ) {
            let name = localName(elementName)
            currentElement = name
            currentText = ""

            if name == "response" {
                inResponse = true
                href = nil
                displayName = nil
                isCollection = false
                contentLength = nil
            } else if inResponse && name == "collection" {
                isCollection = true
            }
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) {
            guard inResponse else { return }
            currentText += string
        }

        func parser(
            _ parser: XMLParser,
            didEndElement elementName: String,
            namespaceURI: String?,
            qualifiedName qName: String?
        ) {
            guard inResponse else { return }
            let name = localName(elementName)
            let trimmed = currentText.trimmingCharacters(in: .whitespacesAndNewlines)

            switch name {
            case "href":
                if !trimmed.isEmpty {
                    href = trimmed
                }
            case "displayname":
                if !trimmed.isEmpty {
                    displayName = trimmed
                }
            case "getcontentlength":
                if let size = Int64(trimmed) {
                    contentLength = size
                }
            case "response":
                if let rawHref = href, let resolvedURL = resolveURL(rawHref, relativeTo: baseURL) {
                    let fallbackName = resolvedURL.lastPathComponent.removingPercentEncoding ?? resolvedURL.lastPathComponent
                    let finalName = (displayName?.isEmpty == false) ? displayName! : fallbackName
                    let isDir = isCollection || rawHref.hasSuffix("/")
                    entries.append(WebDAVEntry(
                        url: resolvedURL,
                        displayName: finalName,
                        isCollection: isDir,
                        contentLength: contentLength
                    ))
                }
                inResponse = false
            default:
                break
            }
            currentText = ""
            currentElement = ""
        }

        private func resolveURL(_ rawHref: String, relativeTo base: URL) -> URL? {
            if let absolute = URL(string: rawHref), absolute.scheme != nil {
                return absolute
            }
            if let resolved = URL(string: rawHref, relativeTo: base)?.absoluteURL {
                return resolved
            }
            let encoded = rawHref.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? rawHref
            return URL(string: encoded, relativeTo: base)?.absoluteURL
        }
    }
}

public struct WebDAVService: Sendable {
    private let session: URLSession
    private let cacheManager: RemoteCacheManager

    public init(session: URLSession = .shared, cacheManager: RemoteCacheManager) {
        self.session = session
        self.cacheManager = cacheManager
    }

    public static func authorizationHeaders(username: String?, password: String?) -> [String: String] {
        guard let username, !username.isEmpty else { return [:] }
        let raw = "\(username):\(password ?? "")"
        let encoded = Data(raw.utf8).base64EncodedString()
        return ["Authorization": "Basic \(encoded)"]
    }

    public func scan(source: MusicSource, password: String? = nil) async throws -> FolderNode {
        let trimmed = source.location.trimmingCharacters(in: .whitespacesAndNewlines)
        guard var rootURL = URL(string: trimmed),
              let scheme = rootURL.scheme?.lowercased(),
              scheme == "http" || scheme == "https",
              rootURL.host != nil else {
            throw WebDAVError.invalidURL(trimmed)
        }

        if !rootURL.absoluteString.hasSuffix("/") {
            rootURL = URL(string: rootURL.absoluteString + "/") ?? rootURL
        }

        let headers = Self.authorizationHeaders(username: source.username, password: password)
        var tracks: [Track] = []
        var visited: Set<String> = []

        try await walkCollection(
            collectionURL: rootURL,
            relativeFolderPath: "",
            source: source,
            headers: headers,
            recursive: source.recursive,
            visited: &visited,
            tracks: &tracks
        )

        return FolderTreeBuilder.buildTree(source: source, tracks: tracks)
    }

    public func ensureLocalCachedFile(
        source: MusicSource,
        remoteURL: URL,
        password: String? = nil
    ) async throws -> URL {
        let ext = remoteURL.pathExtension
        if let existing = await cacheManager.existingCachedFile(
            sourceID: source.id,
            remoteKey: remoteURL.absoluteString,
            fileExtension: ext
        ) {
            return existing
        }

        var request = URLRequest(url: remoteURL)
        request.httpMethod = "GET"
        for (key, value) in Self.authorizationHeaders(username: source.username, password: password) {
            request.setValue(value, forHTTPHeaderField: key)
        }

        let (tempDownloadURL, response) = try await session.download(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw WebDAVError.invalidResponse
        }
        guard (200...299).contains(http.statusCode) else {
            throw WebDAVError.httpError(statusCode: http.statusCode, url: remoteURL.absoluteString)
        }

        let destinationURL = await cacheManager.cachedFileURL(
            sourceID: source.id,
            remoteKey: remoteURL.absoluteString,
            fileExtension: ext
        )
        if FileManager.default.fileExists(atPath: destinationURL.path) {
            try? FileManager.default.removeItem(at: destinationURL)
        }
        try FileManager.default.moveItem(at: tempDownloadURL, to: destinationURL)
        await cacheManager.pruneIfNeeded()
        return destinationURL
    }

    private func walkCollection(
        collectionURL: URL,
        relativeFolderPath: String,
        source: MusicSource,
        headers: [String: String],
        recursive: Bool,
        visited: inout Set<String>,
        tracks: inout [Track]
    ) async throws {
        let canonical = normalizedCollectionKey(collectionURL)
        guard visited.insert(canonical).inserted else { return }

        let entries = try await propfind(url: collectionURL, headers: headers)

        var childCollections: [(url: URL, name: String)] = []
        var audioEntries: [WebDAVEntry] = []
        var coverURL: URL?

        for entry in entries {
            // Skip the collection itself returned by Depth: 1
            if normalizedCollectionKey(entry.url) == canonical {
                continue
            }

            let name = entry.displayName.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            guard !name.isEmpty else { continue }

            if entry.isCollection {
                if !AudioFileSupport.shouldSkipDirectory(name) {
                    var childURL = entry.url
                    if !childURL.absoluteString.hasSuffix("/") {
                        childURL = URL(string: childURL.absoluteString + "/") ?? childURL
                    }
                    childCollections.append((childURL, name))
                }
            } else {
                if AudioFileSupport.shouldSkipFile(name) { continue }
                if coverURL == nil && AudioFileSupport.isCoverImage(name) {
                    coverURL = entry.url
                } else if AudioFileSupport.isSupportedAudioFile(name) {
                    audioEntries.append(entry)
                }
            }
        }

        for item in audioEntries {
            let fileName = item.url.lastPathComponent.removingPercentEncoding ?? item.displayName
            let track = Track(
                sourceID: source.id,
                sourceName: source.name,
                relativeFolderPath: relativeFolderPath,
                fileName: fileName,
                location: .webdav(sourceID: source.id, remoteURL: item.url),
                fileSize: item.contentLength,
                folderArtworkURL: coverURL
            )
            tracks.append(track)
        }

        guard recursive else { return }

        childCollections.sort { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
        for child in childCollections {
            let nextRel = relativeFolderPath.isEmpty ? child.name : "\(relativeFolderPath)/\(child.name)"
            try await walkCollection(
                collectionURL: child.url,
                relativeFolderPath: nextRel,
                source: source,
                headers: headers,
                recursive: true,
                visited: &visited,
                tracks: &tracks
            )
        }
    }

    private func propfind(url: URL, headers: [String: String]) async throws -> [WebDAVEntry] {
        var request = URLRequest(url: url)
        request.httpMethod = "PROPFIND"
        request.setValue("1", forHTTPHeaderField: "Depth")
        request.setValue("application/xml; charset=utf-8", forHTTPHeaderField: "Content-Type")
        for (key, value) in headers {
            request.setValue(value, forHTTPHeaderField: key)
        }

        let propfindBody = """
        <?xml version="1.0" encoding="utf-8" ?>
        <D:propfind xmlns:D="DAV:">
            <D:prop>
                <D:displayname/>
                <D:resourcetype/>
                <D:getcontentlength/>
            </D:prop>
        </D:propfind>
        """
        request.httpBody = Data(propfindBody.utf8)

        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw WebDAVError.invalidResponse
        }
        guard (200...299).contains(http.statusCode) else {
            throw WebDAVError.httpError(statusCode: http.statusCode, url: url.absoluteString)
        }

        return WebDAVXMLParser.parse(data: data, baseURL: url)
    }

    private func normalizedCollectionKey(_ url: URL) -> String {
        let path = (url.path.removingPercentEncoding ?? url.path)
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let host = (url.host ?? "").lowercased()
        let port = url.port.map { ":\($0)" } ?? ""
        return "\(url.scheme?.lowercased() ?? "http")://\(host)\(port)/\(path)"
    }
}
