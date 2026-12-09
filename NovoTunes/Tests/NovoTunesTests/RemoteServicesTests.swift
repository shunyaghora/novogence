import Foundation
import Testing
@testable import NovoTunesCore

@Suite("Remote Services Tests")
struct RemoteServicesTests {
    @Test("Parses SFTP URLs and SCP-style locations")
    func parsesSFTPEndpoints() {
        let urlStyle = SFTPEndpoint.parse(location: "sftp://alice@music.local:2222/mnt/audio/flac")
        #expect(urlStyle == SFTPEndpoint(host: "music.local", port: 2222, username: "alice", remotePath: "/mnt/audio/flac"))
        #expect(urlStyle?.sshDestination == "alice@music.local")

        let scpStyle = SFTPEndpoint.parse(location: "bob@nas.home:/volume1/music", overridePort: 2200)
        #expect(scpStyle == SFTPEndpoint(host: "nas.home", port: 2200, username: "bob", remotePath: "/volume1/music"))

        let invalid = SFTPEndpoint.parse(location: "not-valid")
        #expect(invalid == nil)
    }

    @Test("Parses WebDAV PROPFIND multistatus XML with folders and tracks")
    func parsesWebDAVMultistatus() throws {
        let xml = """
        <?xml version="1.0" encoding="utf-8"?>
        <D:multistatus xmlns:D="DAV:">
            <D:response>
                <D:href>/dav/Music/</D:href>
                <D:propstat>
                    <D:prop>
                        <D:displayname>Music</D:displayname>
                        <D:resourcetype><D:collection/></D:resourcetype>
                    </D:prop>
                </D:propstat>
            </D:response>
            <D:response>
                <D:href>/dav/Music/Ambient/</D:href>
                <D:propstat>
                    <D:prop>
                        <D:displayname>Ambient</D:displayname>
                        <D:resourcetype><D:collection/></D:resourcetype>
                    </D:prop>
                </D:propstat>
            </D:response>
            <D:response>
                <D:href>/dav/Music/01%20Solaris.flac</D:href>
                <D:propstat>
                    <D:prop>
                        <D:displayname>01 Solaris.flac</D:displayname>
                        <D:resourcetype/>
                        <D:getcontentlength>42198012</D:getcontentlength>
                    </D:prop>
                </D:propstat>
            </D:response>
        </D:multistatus>
        """

        let baseURL = try #require(URL(string: "https://cloud.example.com/dav/Music/"))
        let entries = WebDAVXMLParser.parse(data: Data(xml.utf8), baseURL: baseURL)

        #expect(entries.count == 3)
        #expect(entries[1].isCollection == true)
        #expect(entries[1].displayName == "Ambient")
        #expect(entries[1].url.absoluteString == "https://cloud.example.com/dav/Music/Ambient/")

        #expect(entries[2].isCollection == false)
        #expect(entries[2].displayName == "01 Solaris.flac")
        #expect(entries[2].contentLength == 42198012)
        #expect(entries[2].url.absoluteString == "https://cloud.example.com/dav/Music/01%20Solaris.flac")
    }

    @Test("Builds Basic Authorization header for WebDAV")
    func webDAVAuthHeader() {
        let headers = WebDAVService.authorizationHeaders(username: "sanjay", password: "secret")
        let expected = Data("sanjay:secret".utf8).base64EncodedString()
        #expect(headers["Authorization"] == "Basic \(expected)")
        #expect(WebDAVService.authorizationHeaders(username: nil, password: "secret").isEmpty)
    }
}
