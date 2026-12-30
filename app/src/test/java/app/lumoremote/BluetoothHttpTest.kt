/**
 * Exercises the TV's HTTP framing on byte arrays only. No workers, network or storage.
 * Assertions reject ambiguous lengths, extra request lines and truncated replies.
 */
package app.lumoremote

import java.io.EOFException
import java.net.ProtocolException
import org.junit.Assert.*
import org.junit.Test

class BluetoothHttpTest {
    private val tv = Endpoint("192.168.3.4", 7345, "a".repeat(64), "test-token")

    @Test
    fun putUsesUtf8ByteCountAndOnlyNonstandardPortsAppearInTheHost() {
        val body = json("name" to "México")
        val put = BluetoothHttp.request(tv, "PUT", "/change", body).decodeToString()
        assertEquals(
            "PUT /change HTTP/1.1\r\nHost: 192.168.3.4:7345\r\nAccept: application/json\r\n" +
                "AUTH: test-token\r\nContent-Type: application/json\r\n" +
                "Content-Length: ${body.toString().toByteArray().size}\r\nConnection: keep-alive\r\n\r\n$body",
            put,
        )
        val get = BluetoothHttp.request(tv.copy(port = 443), "GET", "/read?q=1", null).decodeToString()
        assertTrue(get.startsWith("GET /read?q=1 HTTP/1.1\r\nHost: 192.168.3.4\r\n"))
        assertFalse(get.contains("Content-Length"))
        assertTrue(get.endsWith("\r\n\r\n"))
    }

    @Test
    fun noAbsoluteUrlsExtraLinesOrOversizedMessages() {
        for (path in listOf("https://example.com", "//other", "/bad path", "/#x", "/a\r\nAUTH: x", "/\\other")) {
            assertThrows(IllegalArgumentException::class.java) { BluetoothHttp.request(tv, "GET", path, null) }
        }
        assertThrows(IllegalArgumentException::class.java) { BluetoothHttp.request(tv, "POST", "/", null) }
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHttp.request(tv, "GET", "/".padEnd(8192, 'x'), null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHttp.request(tv, "PUT", "/", json("value" to "x".repeat(4096)))
        }
    }

    @Test
    fun libraryForbidsArtworkAndChecksEachLengthBeforeReadingTheBody() {
        assertThrows(IllegalArgumentException::class.java) {
            BluetoothHttp.request(tv, "PUT", LIBRARY_PATH, json("OP" to "ART"))
        }
        fun head(size: Int) = "HTTP/1.1 200 OK\r\nContent-Length: $size\r\n\r\n"
        for (path in listOf(LIBRARY_PATH, "$LIBRARY_PATH?VISIT=${"a".repeat(32)}&SEQ=1")) {
            val ok = (head(4096) + " ".repeat(4096)).byteInputStream()
            assertEquals(4096, BluetoothHttp.response(ok, path).body.size)
            assertThrows(ProtocolException::class.java) {
                BluetoothHttp.response(head(4097).byteInputStream(), path)
            }
        }
    }

    @Test
    fun readsExactlyOneBodyAtATime() {
        val ok = "HTTP/1.1 200 OK\r\ncOntent-lEngth: 2\r\n\r\n{}"
        val denied = "HTTP/1.1 401 Unauthorized\r\nContent-Length: 0\r\nConnection: keep-alive, Close\r\n\r\n"
        val input = (ok + denied).byteInputStream()
        val first = BluetoothHttp.response(input)
        assertEquals(200, first.status)
        assertEquals("{}", first.body.decodeToString())
        assertFalse(first.close)
        val second = BluetoothHttp.response(input)
        assertEquals(401, second.status)
        assertEquals(0, second.body.size)
        assertTrue(second.close)
        assertEquals(-1, input.read())
    }

    @Test
    fun rejectsTruncationAndAmbiguousOrOversizedReplies() {
        val head = "HTTP/1.1 200 OK\r\n"
        val length = "Content-Length: 2"
        val fields = listOf(
            "Connection: close", "Content-Length: +1", "Content-Length: -1", "Content-Length: 1048577",
            "Content-Length: 99999999999999999", "$length\r\ncontent-length: 2",
            "$length\r\nTransfer-Encoding: chunked",
            "$length\r\nContent-Encoding: gzip", "$length\nX: true", "$length\r\n X: true", "X: " + "a".repeat(8192),
        )
        for (field in fields) {
            assertThrows(ProtocolException::class.java) {
                BluetoothHttp.response("$head$field\r\n\r\n{}".byteInputStream())
            }
        }
        for (end in listOf("", "$length\r\n\r\n{")) {
            assertThrows(EOFException::class.java) { BluetoothHttp.response("$head$end".byteInputStream()) }
        }
    }
}
