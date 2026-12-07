import Foundation

public struct DuckDuckGoResult: Identifiable, Codable, Sendable, Equatable {
    public var id: String { url + title }
    public var title: String
    public var url: String
    public var snippet: String

    public init(title: String, url: String, snippet: String) {
        self.title = title
        self.url = url
        self.snippet = snippet
    }
}

public enum DuckDuckGoError: Error, LocalizedError {
    case invalidQuery
    case invalidURL(String)
    case requestFailed(String)

    public var errorDescription: String? {
        switch self {
        case .invalidQuery: return "Search query cannot be empty."
        case .invalidURL(let url): return "Invalid URL: \(url)"
        case .requestFailed(let msg): return "Web request failed: \(msg)"
        }
    }
}

public final class DuckDuckGoSearchService: Sendable {
    public static let searchToolName = "web_search"
    public static let fetchToolName = "fetch_webpage"

    private let userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15"

    public init() {}

    public static var toolSchemas: [OpenAIToolSchema] {
        [
            OpenAIToolSchema(
                name: searchToolName,
                description: "Search the web using DuckDuckGo to find current information, facts, documentation, or news. Returns titles, URLs, and snippets.",
                parameters: .object([
                    "type": .string("object"),
                    "properties": .object([
                        "query": .object([
                            "type": .string("string"),
                            "description": .string("The search query string.")
                        ]),
                        "max_results": .object([
                            "type": .string("integer"),
                            "description": .string("Maximum number of results to return (1 to 10, default 5).")
                        ])
                    ]),
                    "required": .array([.string("query")])
                ])
            ),
            OpenAIToolSchema(
                name: fetchToolName,
                description: "Fetch and extract readable plain text from a specific webpage URL (such as one returned by web_search).",
                parameters: .object([
                    "type": .string("object"),
                    "properties": .object([
                        "url": .object([
                            "type": .string("string"),
                            "description": .string("The full http:// or https:// URL of the webpage to fetch.")
                        ]),
                        "max_chars": .object([
                            "type": .string("integer"),
                            "description": .string("Maximum characters of readable text to return (default 8000).")
                        ])
                    ]),
                    "required": .array([.string("url")])
                ])
            )
        ]
    }

    public func search(query: String, maxResults: Int = 5) async throws -> [DuckDuckGoResult] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { throw DuckDuckGoError.invalidQuery }
        let limit = max(1, min(maxResults, 10))

        // Primary: DuckDuckGo HTML endpoint
        if let html = try? await postSearchForm(
            endpoint: "https://html.duckduckgo.com/html/",
            query: trimmed
        ) {
            let parsed = Self.parseHTMLResults(html, maxResults: limit)
            if !parsed.isEmpty {
                return parsed
            }
        }

        // Fallback: DuckDuckGo Lite endpoint
        let liteHTML = try await postSearchForm(
            endpoint: "https://lite.duckduckgo.com/lite/",
            query: trimmed
        )
        return Self.parseLiteResults(liteHTML, maxResults: limit)
    }

    public func formatSearchResults(_ results: [DuckDuckGoResult], query: String) -> String {
        guard !results.isEmpty else {
            return "No DuckDuckGo search results found for \"\(query)\"."
        }
        var lines: [String] = ["DuckDuckGo search results for \"\(query)\":", ""]
        for (idx, item) in results.enumerated() {
            lines.append("[\(idx + 1)] \(item.title)")
            lines.append("URL: \(item.url)")
            if !item.snippet.isEmpty {
                lines.append("Snippet: \(item.snippet)")
            }
            lines.append("")
        }
        return lines.joined(separator: "\n")
    }

    public func fetchWebpage(urlString: String, maxChars: Int = 8000) async throws -> String {
        guard let url = URL(string: urlString.trimmingCharacters(in: .whitespacesAndNewlines)),
              let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https" else {
            throw DuckDuckGoError.invalidURL(urlString)
        }

        var request = URLRequest(url: url)
        request.httpMethod = "GET"
        request.timeoutInterval = 20
        request.setValue(userAgent, forHTTPHeaderField: "User-Agent")
        request.setValue("text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.8", forHTTPHeaderField: "Accept")

        let (data, response) = try await URLSession.shared.data(for: request)
        if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw DuckDuckGoError.requestFailed("HTTP \(http.statusCode) for \(urlString)")
        }

        let raw = String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) ?? ""
        let contentType = (response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Content-Type")?.lowercased() ?? ""
        let cleaned = contentType.contains("text/plain") || contentType.contains("application/json")
            ? raw
            : OfficeDocumentParser.stripHTMLToText(raw)

        let limit = max(500, min(maxChars, 30_000))
        if cleaned.count > limit {
            let cut = cleaned.index(cleaned.startIndex, offsetBy: limit)
            return String(cleaned[..<cut]) + "\n\n[... Webpage content truncated at \(limit) characters ...]"
        }
        return cleaned.isEmpty ? "(Page returned no readable text)" : cleaned
    }

    private func postSearchForm(endpoint: String, query: String) async throws -> String {
        guard let url = URL(string: endpoint) else {
            throw DuckDuckGoError.invalidURL(endpoint)
        }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.timeoutInterval = 20
        request.setValue(userAgent, forHTTPHeaderField: "User-Agent")
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        request.setValue("en-US,en;q=0.9", forHTTPHeaderField: "Accept-Language")

        var components = URLComponents()
        components.queryItems = [
            URLQueryItem(name: "q", value: query),
            URLQueryItem(name: "kl", value: "wt-wt")
        ]
        request.httpBody = components.percentEncodedQuery?.data(using: .utf8)

        let (data, response) = try await URLSession.shared.data(for: request)
        if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw DuckDuckGoError.requestFailed("DuckDuckGo returned HTTP \(http.statusCode)")
        }
        return String(data: data, encoding: .utf8) ?? String(data: data, encoding: .isoLatin1) ?? ""
    }

    // MARK: - Pure HTML Parsers (Unit-Testable)

    public static func parseHTMLResults(_ html: String, maxResults: Int = 5) -> [DuckDuckGoResult] {
        var results: [DuckDuckGoResult] = []
        // Match each result link `<a ... class="result__a" ... href="...">Title</a>`
        let linkPattern = #"(?is)<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>(.*?)</a>"#
        let snippetPattern = #"(?is)<(?:a|div)[^>]*class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</(?:a|div)>"#

        guard let linkRegex = try? NSRegularExpression(pattern: linkPattern),
              let snippetRegex = try? NSRegularExpression(pattern: snippetPattern) else {
            return []
        }

        let fullRange = NSRange(html.startIndex..., in: html)
        let linkMatches = linkRegex.matches(in: html, range: fullRange)
        let snippetMatches = snippetRegex.matches(in: html, range: fullRange)

        for (index, match) in linkMatches.enumerated() {
            if results.count >= maxResults { break }
            guard let hrefRange = Range(match.range(at: 1), in: html),
                  let titleRange = Range(match.range(at: 2), in: html) else {
                continue
            }
            let rawHref = OfficeDocumentParser.decodeHTMLEntities(String(html[hrefRange]))
            let resolvedURL = unwrapDuckDuckGoURL(rawHref)
            // Skip DuckDuckGo ad redirects
            if resolvedURL.contains("duckduckgo.com/y.js") { continue }

            let title = cleanInlineHTML(String(html[titleRange]))
            var snippet = ""
            if index < snippetMatches.count,
               let snipRange = Range(snippetMatches[index].range(at: 1), in: html) {
                snippet = cleanInlineHTML(String(html[snipRange]))
            }

            if !title.isEmpty && !resolvedURL.isEmpty {
                results.append(DuckDuckGoResult(title: title, url: resolvedURL, snippet: snippet))
            }
        }
        return results
    }

    public static func parseLiteResults(_ html: String, maxResults: Int = 5) -> [DuckDuckGoResult] {
        var results: [DuckDuckGoResult] = []
        let linkPattern = #"(?is)<a[^>]*class=['"][^'"]*result-link[^'"]*['"][^>]*href=['"]([^'"]+)['"][^>]*>(.*?)</a>"#
        let altLinkPattern = #"(?is)<a[^>]*href=['"]([^'"]+)['"][^>]*class=['"][^'"]*result-link[^'"]*['"][^>]*>(.*?)</a>"#
        let snippetPattern = #"(?is)<td[^>]*class=['"][^'"]*result-snippet[^'"]*['"][^>]*>(.*?)</td>"#

        let fullRange = NSRange(html.startIndex..., in: html)
        var linkMatches: [NSTextCheckingResult] = []
        if let regex = try? NSRegularExpression(pattern: linkPattern) {
            linkMatches = regex.matches(in: html, range: fullRange)
        }
        if linkMatches.isEmpty, let regex = try? NSRegularExpression(pattern: altLinkPattern) {
            linkMatches = regex.matches(in: html, range: fullRange)
        }
        let snippetMatches = (try? NSRegularExpression(pattern: snippetPattern))?.matches(in: html, range: fullRange) ?? []

        for (index, match) in linkMatches.enumerated() {
            if results.count >= maxResults { break }
            guard let hrefRange = Range(match.range(at: 1), in: html),
                  let titleRange = Range(match.range(at: 2), in: html) else {
                continue
            }
            let rawHref = OfficeDocumentParser.decodeHTMLEntities(String(html[hrefRange]))
            let resolvedURL = unwrapDuckDuckGoURL(rawHref)
            if resolvedURL.contains("duckduckgo.com/y.js") { continue }

            let title = cleanInlineHTML(String(html[titleRange]))
            var snippet = ""
            if index < snippetMatches.count,
               let snipRange = Range(snippetMatches[index].range(at: 1), in: html) {
                snippet = cleanInlineHTML(String(html[snipRange]))
            }
            if !title.isEmpty && !resolvedURL.isEmpty {
                results.append(DuckDuckGoResult(title: title, url: resolvedURL, snippet: snippet))
            }
        }
        return results
    }

    public static func unwrapDuckDuckGoURL(_ raw: String) -> String {
        var normalized = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if normalized.hasPrefix("//") {
            normalized = "https:" + normalized
        } else if normalized.hasPrefix("/l/?") {
            normalized = "https://duckduckgo.com" + normalized
        }
        if let components = URLComponents(string: normalized),
           let uddg = components.queryItems?.first(where: { $0.name == "uddg" })?.value,
           !uddg.isEmpty {
            return uddg
        }
        return normalized
    }

    private static func cleanInlineHTML(_ fragment: String) -> String {
        let stripped = fragment.replacingOccurrences(
            of: #"(?s)<[^>]+>"#,
            with: "",
            options: .regularExpression
        )
        return OfficeDocumentParser.decodeHTMLEntities(stripped)
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)
    }
}
