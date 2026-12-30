/**
 * Checks Player library routing and LAN byte limits on the JVM. In-memory fakes model a
 * route change and a lost response. No Android services, I/O waits or persistent state.
 */
package app.lumoremote

import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LibraryTransportTest {
    private val tv = Endpoint("fixture", 7345, "a".repeat(64), "test-token")
    private val poll = "$LIBRARY_PATH?VISIT=${"b".repeat(32)}&SEQ=1"
    private val forbidden = DeviceTransport { _, _, _, _ -> error("Unexpected transport") }

    @Test
    fun artworkAndItsPollUseOnlyTheLanAndStopOnBluetooth() {
        var bluetooth = false
        val calls = mutableListOf<String>()
        val art = libraryRequests(true, false, forbidden, { bluetooth }) { peer, method, path, _ ->
            calls.add("$method $path")
            DeviceReply(json(), requireNotNull(peer.pin))
        }
        val body = json("OP" to "ART")
        art.exchange(tv, "PUT", LIBRARY_PATH, body)
        art.exchange(tv, "GET", poll, null)
        bluetooth = true
        assertThrows(CancellationException::class.java) { art.exchange(tv, "GET", poll, null) }
        assertThrows(CancellationException::class.java) { art.exchange(tv, "PUT", LIBRARY_PATH, body) }
        assertEquals(listOf("PUT $LIBRARY_PATH", "GET $poll"), calls)
    }

    @Test
    fun wideListsAndSearchesStayOnLanIncludingTheirPolls() {
        var bluetooth = false
        val sent = mutableListOf<String>()
        val wide = libraryRequests(false, true, forbidden, { bluetooth }) { peer, method, path, _ ->
            sent.add("$method $path")
            DeviceReply(json(), requireNotNull(peer.pin))
        }
        val narrow = libraryRequests(false, false, forbidden, { true }, forbidden)
        for (operation in listOf("LIST", "SEARCH")) {
            val body = json("OP" to operation, "LIMIT" to 20)
            wide.exchange(tv, "PUT", LIBRARY_PATH, body)
            wide.exchange(tv, "GET", poll, null)
            bluetooth = true
            assertThrows(LibraryHandover::class.java) { wide.exchange(tv, "GET", poll, null) }
            assertThrows(LibraryHandover::class.java) { wide.exchange(tv, "PUT", LIBRARY_PATH, body) }
            assertThrows(IllegalArgumentException::class.java) { narrow.exchange(tv, "PUT", LIBRARY_PATH, body) }
            assertEquals(listOf("PUT $LIBRARY_PATH", "GET $poll"), sent)
            sent.clear()
            bluetooth = false
        }
    }

    @Test
    fun discoveryPlayAndPollUseTheRoutedTransportWithoutReplayingALostPlay() {
        val calls = mutableListOf<String>()
        val routed = DeviceTransport { peer, method, path, _ ->
            calls.add("$method $path")
            if (method == "PUT") throw IOException()
            DeviceReply(json(), requireNotNull(peer.pin))
        }
        val library = libraryRequests(false, false, routed, { true }, forbidden)
        library.exchange(tv, "GET", LIBRARY_PATH, null)
        assertThrows(IOException::class.java) {
            library.exchange(tv, "PUT", LIBRARY_PATH, json("OP" to "PLAY"))
        }
        library.exchange(tv, "GET", poll, null)
        assertEquals(listOf("GET $LIBRARY_PATH", "PUT $LIBRARY_PATH", "GET $poll"), calls)
    }

    @Test
    fun unpairedPeersOtherPathsAndWrongArtworkRouteAreRejectedBeforeSending() {
        val library = libraryRequests(false, false, forbidden, { false }, forbidden)
        val art = libraryRequests(true, false, forbidden, { false }, forbidden)
        for (peer in listOf(tv.copy(pin = null), tv.copy(auth = ""), tv.copy(maker = DeviceMaker.SAMSUNG))) {
            assertThrows(IllegalArgumentException::class.java) { library.exchange(peer, "GET", LIBRARY_PATH, null) }
        }
        assertThrows(IllegalArgumentException::class.java) { library.exchange(tv, "GET", LUMO_PLAYER_PATH, null) }
        assertThrows(IllegalArgumentException::class.java) {
            library.exchange(tv, "PUT", LIBRARY_PATH, json("OP" to "ART"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            art.exchange(tv, "PUT", LIBRARY_PATH, json("OP" to "PLAY"))
        }
    }

    @Test
    fun onlyArtworkAndItsPollGetTheLargerReplyAllowance() {
        val success = """{"STATUS":{"RESULT":"SUCCESS"}}"""
        for (path in listOf(LIBRARY_PATH, poll)) {
            for ((art, bytes) in listOf(false to 16 * 1024, true to 34 * 1024)) {
                val limit = path.libraryReplyLimit(bluetooth = false, art = art)
                assertEquals(bytes, limit)
                SmartCastClient.readReply(200, success.padEnd(bytes).byteInputStream(), limit)
                assertThrows(RemoteException::class.java) {
                    SmartCastClient.readReply(200, success.padEnd(bytes + 1).byteInputStream(), limit)
                }
            }
        }
        assertEquals(SmartCastClient.MAX_REPLY_BYTES, LUMO_PLAYER_PATH.libraryReplyLimit(bluetooth = false))
    }
}
