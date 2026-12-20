/**
 * Verifies Jellyfin HTTPS enforcement and redirect handling on the JVM. All test
 * connections are local test doubles. No keys or network configuration are persisted.
 */
package app.lumoremote

import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.*
import org.junit.Test

class JellyfinTransportTest {
    @Test
    fun everyCleartextRequestFailsBeforeOpeningAConnection() {
        val transport = JellyfinTransport { throw AssertionError("Unexpected connection") }
        for (host in listOf("media.local", "public.example", "10.0.0.1", "[fd00::1]", "[fe80::1]")) {
            val base = "http://$host:8096"
            assertNotNull(apiAddressError(base))
            for (method in listOf("GET", "POST")) {
                assertThrows(IllegalArgumentException::class.java) {
                    transport.request(base, "test", method, "/Sessions")
                }
            }
        }
    }

    private class Reply(url: URL, private val code: Int, private val location: String = "") :
        HttpURLConnection(url) {
        override fun connect() {}

        override fun disconnect() {}

        override fun usingProxy() = false

        override fun getResponseCode() = code

        override fun getInputStream() = ByteArrayInputStream("[]".toByteArray())

        override fun getHeaderField(name: String) = if (name == "Location") location else null
    }

    @Test
    fun encryptedRequestsUseTheSavedAddressAndAreBounded() {
        val seen = mutableListOf<Reply>()
        val transport = JellyfinTransport { Reply(it, 200).also(seen::add) }
        assertEquals("[]", transport.request("https://media.example/base", "fixture", "GET", "/Sessions"))
        val reply = seen.single()
        assertEquals("https://media.example/base/Sessions", reply.url.toString())
        assertTrue(reply.getRequestProperty("Authorization").contains("fixture"))
        assertTrue(reply.connectTimeout > 0 && reply.readTimeout > 0)
        assertFalse(reply.instanceFollowRedirects)
    }

    @Test
    fun credentialsNeverFollowARedirect() {
        for (base in listOf("https://media.example", "https://10.0.0.1")) {
            for (location in
                listOf(
                    "http://10.0.0.2",
                    "http://192.0.2.1",
                    "https://other.example",
                    "/elsewhere",
                )) {
                val seen = mutableListOf<Reply>()
                val client = JellyfinTransport(open = { Reply(it, 307, location).also(seen::add) })
                assertThrows(IllegalArgumentException::class.java) {
                    client.request(base, "fixture", "POST", "/Sessions")
                }
                assertFalse(seen.single().instanceFollowRedirects)
                assertEquals(base + "/Sessions", seen.single().url.toString())
            }
        }
    }
}
