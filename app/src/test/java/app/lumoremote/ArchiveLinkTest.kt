/**
 * Exercises the public MP4 request boundary on the test thread using invented paths and in-memory
 * headers. No connections, credentials or persistence. JUnit reports unexpected eligibility.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class ArchiveLinkTest {
    private val publicMovie = "https://archive.org/download/example-item/folder/First%20Take.mp4"
    private val headers = mapOf("Referer" to "${ArchiveLink.PLAYER}/", "Range" to "bytes=4096-")

    private fun request(
        url: String = publicMovie,
        fields: Map<String, String> = headers,
        method: String = "GET",
    ) = ArchiveLink.parse(method, url, fields)

    @Test
    fun onlyAnExistingAnonymousPlayerRequestIsEligible() {
        val link = checkNotNull(request())
        assertEquals(publicMovie, link.url.toASCIIString())
        assertEquals(4096L, link.offset)
        assertEquals(headers["Range"], link.range)
        assertNull(request(method = "POST"))
        assertNull(request(fields = headers - "Referer"))
        assertNull(request(fields = headers + ("Referer" to "https://example.invalid/")))
        assertNull(request(fields = headers - "Range"))
        for (name in listOf("oRigiN", "Authorization", "PrOXy-Authorization", "cookie")) {
            assertNull(request(fields = headers + (name to "present")))
        }
        for (range in listOf("", "bytes=-1", "bytes=0-99", "bytes=1-,5-", "bytes=99999999999-")) {
            assertNull(request(fields = headers + ("Range" to range)))
        }
    }

    @Test
    fun noAlternateAddressesOrPrivateResources() {
        for (url in listOf(
            publicMovie.replace("https:", "http:"),
            publicMovie.replace("archive.org", "archive.org.example.invalid"),
            publicMovie.replace("archive.org", "files.archive.org"),
            publicMovie.replace("archive.org", "archive.org:1234"),
            publicMovie.replace("archive.org", "guest@archive.org"),
            publicMovie.replace("download/", "other/"),
            publicMovie.replace("/folder/", "/%2E%2E/"),
            publicMovie.replace("/folder/", "/x%2F..%2Fy/"),
            publicMovie.replace("/folder/", "/x%2F%2Fy/"),
            publicMovie.replace("/folder/", "%2Ffolder/"),
            publicMovie.replace("/download/", "/download%2F"),
            publicMovie.replace("/folder/", "/%5C/"),
            publicMovie.replace("/folder/", "/bad%0A/"),
            publicMovie.replace("mp4", "html"),
            "$publicMovie?private",
            "$publicMovie#fragment",
            "invalid",
        )) assertNull(url, request(url))
    }

    @Test
    fun aNestedFilenameRetainsTheExactRequestedEncoding() {
        val encoded = publicMovie.replace("/folder/", "/folder%2F")
        val link = checkNotNull(request(encoded))
        assertEquals(encoded, link.url.toASCIIString())
        val same = "https://media.archive.org/12/items/example-item/folder%2FFirst%20Take.mp4"
        assertEquals(same, link.redirect(link.url, same)?.toString())
        assertNotNull(link.redirect(link.url, same.replace("%2F", "/")))
        assertNull(link.redirect(link.url, same.replace("folder", "other")))
        assertNull(link.redirect(link.url, same.replace("folder", "folder%2f..")))
    }

    @Test
    fun redirectsMustStillServeTheSameFile() {
        val link = checkNotNull(request())
        val same = "https://media.archive.org/12/items/example-item/folder/First%20Take.mp4"
        val node = checkNotNull(link.redirect(link.url, same))
        assertEquals(same, node.toString())
        assertEquals(node, link.redirect(node, "/12/items/example-item/folder/First%20Take.mp4"))
        for (target in listOf(
            same.replace("https:", "http:"),
            same.replace("media.archive.org", "other.example.invalid"),
            same.replace("media.archive.org", "notarchive.org"),
            same.replace("example-item", "another-item"),
            same.replace("First", "Second"),
            "$same?alternate",
            "/another.mp4",
        )) assertNull(link.redirect(link.url, target))
    }

    @Test
    fun theResponseMustDescribeTheRequestedBytesExactly() {
        val link = checkNotNull(request())
        assertEquals(8192L, link.fileSize(206, 4096, "bytes 4096-8191/8192"))
        assertNull(link.fileSize(206, 4096, "bytes 0-4095/8192"))
        assertNull(link.fileSize(206, 4095, "bytes 4096-8191/8192"))
        assertNull(link.fileSize(206, 4096, "bytes 4096-8191/8100"))
        assertNull(link.fileSize(206, 4096, "bytes 4096-8191/999999999999"))
        assertNull(link.fileSize(206, 4096, null))
        assertNull(link.fileSize(200, 8192, null))
        val start = checkNotNull(request(fields = headers + ("Range" to "bytes=0-")))
        assertEquals(100L, start.fileSize(200, 100, null))
        assertNull(start.fileSize(200, -1, null))
        assertNull(start.fileSize(200, Long.MAX_VALUE, null))
        assertNull(start.fileSize(404, 100, null))
    }
}
