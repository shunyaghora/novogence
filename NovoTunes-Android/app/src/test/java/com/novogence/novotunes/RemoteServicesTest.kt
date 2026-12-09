package com.novogence.novotunes

import com.novogence.novotunes.services.SftpEndpoint
import com.novogence.novotunes.services.SmbEndpoint
import com.novogence.novotunes.services.WebDAVService
import com.novogence.novotunes.services.WebDAVXmlParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteServicesTest {

    @Test
    fun parsesSftpUrlsAndScpSyntax() {
        val ep1 = SftpEndpoint.parse("sftp://alice@music.local:2222/mnt/library")
        assertNotNull(ep1)
        assertEquals("music.local", ep1?.host)
        assertEquals(2222, ep1?.port)
        assertEquals("alice", ep1?.username)
        assertEquals("/mnt/library", ep1?.remotePath)

        val ep2 = SftpEndpoint.parse("bob@192.168.1.5:/srv/audio", overridePort = 2200)
        assertNotNull(ep2)
        assertEquals("192.168.1.5", ep2?.host)
        assertEquals(2200, ep2?.port)
        assertEquals("bob", ep2?.username)
        assertEquals("/srv/audio", ep2?.remotePath)

        assertNull(SftpEndpoint.parse("invalid-no-colon"))
    }

    @Test
    fun parsesSmbUrls() {
        val ep = SmbEndpoint.parse("smb://WORKGROUP;media@nas.local/Music/Jazz/Miles")
        assertNotNull(ep)
        assertEquals("nas.local", ep?.host)
        assertEquals(445, ep?.port)
        assertEquals("Music", ep?.shareName)
        assertEquals("Jazz\\Miles", ep?.subPath)
        assertEquals("media", ep?.username)
        assertEquals("WORKGROUP", ep?.domain)

        val simple = SmbEndpoint.parse("smb://192.168.1.20/SharedMusic")
        assertNotNull(simple)
        assertEquals("SharedMusic", simple?.shareName)
        assertEquals("", simple?.subPath)

        assertNull(SmbEndpoint.parse("http://not-smb.local/Music"))
    }

    @Test
    fun parsesWebDavMultistatusXml() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response>
                <d:href>/dav/Music/</d:href>
                <d:propstat>
                  <d:prop>
                    <d:resourcetype><d:collection/></d:resourcetype>
                  </d:prop>
                </d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/Music/Chill%20Mix/</d:href>
                <d:propstat>
                  <d:prop>
                    <d:displayname>Chill Mix</d:displayname>
                    <d:resourcetype><d:collection/></d:resourcetype>
                  </d:prop>
                </d:propstat>
              </d:response>
              <d:response>
                <d:href>/dav/Music/01%20Sunrise.flac</d:href>
                <d:propstat>
                  <d:prop>
                    <d:getcontentlength>34567890</d:getcontentlength>
                    <d:resourcetype/>
                  </d:prop>
                </d:propstat>
              </d:response>
            </d:multistatus>
        """.trimIndent()

        val entries = WebDAVXmlParser.parse(xml.toByteArray(Charsets.UTF_8), "https://cloud.example.com/dav/Music/")
        assertEquals(3, entries.size)
        assertTrue(entries[0].isCollection)
        assertTrue(entries[1].isCollection)
        assertEquals("Chill Mix", entries[1].displayName)
        assertFalse(entries[2].isCollection)
        assertEquals("01 Sunrise.flac", entries[2].displayName)
        assertEquals(34567890L, entries[2].contentLength)
        assertEquals("https://cloud.example.com/dav/Music/01%20Sunrise.flac", entries[2].url)
    }

    @Test
    fun buildsBasicAuthHeaders() {
        assertTrue(WebDAVService.authorizationHeaders(null, "secret").isEmpty())
        val headers = WebDAVService.authorizationHeaders("user", "pass")
        assertEquals("Basic dXNlcjpwYXNz", headers["Authorization"])
    }
}
