/**
 * Verifies Jellyfin address selection, DNS changes and redirect handling on the JVM. Resolvers and
 * connections are local test doubles. No keys or network configuration are persisted.
 */
package app.lumoremote

import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import org.junit.Assert.*
import org.junit.Test

class JellyfinTransportTest {
    private val transport = JellyfinTransport()

    @Test
    fun onlyPrivateLiteralsAndPrivateLocalNamesMayUseHttp() {
        for (host in
            listOf(
                "10.0.0.1",
                "172.16.0.1",
                "172.31.255.254",
                "192.168.0.1",
                "[fc00::1]",
                "[fdff::1]",
                "[fe80::1]",
                "[febf::1]",
            )) {
            val url = transport.destination(URI("http://$host:8096/path"))
            assertEquals(InetAddress.getByName(host), InetAddress.getByName(url.host))
            assertEquals(8096, url.port)
            assertEquals("/path", url.file)
        }
        for (host in
            listOf(
                "172.15.1.1",
                "172.32.0.1",
                "192.169.0.1",
                "169.254.0.1",
                "127.0.0.1",
                "192.0.2.1",
                "0.0.0.0",
                "[::1]",
                "[2001:db8::1]",
                "[fec0::1]",
                "[ff02::1]",
                "[::ffff:10.0.0.1]",
                "10.1",
                "010.0.0.1",
            )) {
            assertThrows(host, IllegalArgumentException::class.java) {
                transport.destination(URI("http://$host"))
            }
        }
        val noDns =
            JellyfinTransport(
                resolve = { error("This name must not be resolved by the HTTP policy.") }
            )
        assertThrows(IllegalArgumentException::class.java) {
            noDns.destination(URI("http://public.example"))
        }
        assertEquals("public.example", noDns.destination(URI("https://public.example")).host)
        val pointsInside =
            JellyfinTransport(resolve = { arrayOf(InetAddress.getByName("192.168.5.1")) })
        assertThrows(IllegalArgumentException::class.java) {
            pointsInside.destination(URI("http://public.example"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            pointsInside.destination(URI("http://203.0.113.1"))
        }
        assertEquals("192.168.5.1", pointsInside.destination(URI("http://media.LOCAL.:8096")).host)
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
    fun httpPinsEachRequestToItsOwnVerifiedResolution() {
        var answers = listOf("10.0.0.1")
        val connected = mutableListOf<Reply>()
        val client =
            JellyfinTransport(
                { host ->
                    assertEquals("media.local", host)
                    answers.map(InetAddress::getByName).toTypedArray()
                },
                { Reply(it, 200).also(connected::add) },
            )
        fun request() =
            client.request("http://media.local:8096/base", "fixture", "GET", "/Sessions?active=1")
        assertEquals("[]", request())
        assertEquals(
            "http://10.0.0.1:8096/base/Sessions?active=1",
            connected.single().url.toString(),
        )
        assertEquals("media.local:8096", connected.single().getRequestProperty("Host"))
        answers = listOf("192.168.2.1")
        request()
        assertEquals("192.168.2.1", connected.last().url.host)
        for (invalid in listOf(listOf("192.0.2.1"), listOf("10.0.0.1", "192.0.2.1"), emptyList())) {
            answers = invalid
            assertThrows(IllegalArgumentException::class.java) { request() }
        }
        assertEquals(2, connected.size)
    }

    @Test
    fun credentialsNeverFollowARedirect() {
        for (base in listOf("https://media.example", "http://10.0.0.1")) {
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
