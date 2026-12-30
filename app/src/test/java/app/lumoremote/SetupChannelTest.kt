/**
 * Runs the setup connection over real TLS between two JVM engines on in-memory pipes. The exported
 * bytes come from a stand-in, because only Android offers them for its own TLS. An emulator check
 * covers the real call. No radio or device.
 */
package app.lumoremote

import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class SetupChannelTest {
    private val pin = SmartCastProtocol.sha256Hex(BluetoothFixture.identity.peer.encoded)

    private fun channel(link: BluetoothLink, pin: String = this.pin, export: ByteArray? = ByteArray(32)) =
        SetupChannel(pin, { export }) { link }

    @Test
    fun sendsTheContractRequestsAndTheKeyOnlyForFinish() {
        val link = MemoryLink(247)
        val seen = mutableListOf<String>()
        val server = link.serve { tls ->
            for (body in listOf(
                """{"STATUS":{"RESULT":"SUCCESS"},"ITEM":{"VERSION":1,"STATE":"ASKING"}}""",
                """{"STATUS":{"RESULT":"PAIRING_DENIED"}}""",
                """{"STATUS":{"RESULT":"SUCCESS"},"ITEM":{"VERSION":2,"STATE":"PAIRED"}}""",
            )) {
                seen.add(BluetoothFixture.request(tls))
                tls.send(BluetoothFixture.reply(body))
            }
        }
        channel(link).use { channel ->
            channel.open(TIMEOUT)
            assertEquals(32, channel.exported().size)
            assertEquals("ASKING", channel.exchange(json("OP" to "PROVE"), null, TIMEOUT).getString("STATE"))
            val refusal = assertThrows(RemoteException::class.java) {
                channel.exchange(json("OP" to "WAIT"), null, TIMEOUT)
            }
            assertEquals("PAIRING_DENIED", refusal.result)
            assertThrows(IOException::class.java) { channel.exchange(json("OP" to "FINISH"), "key-1", TIMEOUT) }
        }
        server.get(5, TimeUnit.SECONDS)
        for (request in seen) assertTrue(request.startsWith("PUT /lumo/setup HTTP/1.1\r\nHost: lumo\r\n"))
        assertEquals(listOf(false, false, true), seen.map { "\r\nAUTH: key-1\r\n" in it })
    }

    @Test
    fun aRefusalIsReadBeforeTheEndOfItsLink() {
        val link = MemoryLink(247)
        val server = link.serve { tls ->
            BluetoothFixture.request(tls)
            tls.send(BluetoothFixture.reply("""{"STATUS":{"RESULT":"BUSY"}}"""))
            // Returning ends the TV's side of the link.
        }
        channel(link).use { channel ->
            channel.open(TIMEOUT)
            val refusal = assertThrows(RemoteException::class.java) {
                channel.exchange(json("OP" to "FINISH"), "key-1", TIMEOUT)
            }
            assertEquals("BUSY", refusal.result)
            assertThrows(IOException::class.java) { channel.exchange(json("OP" to "FINISH"), "key-1", 1_000) }
        }
        server.get(5, TimeUnit.SECONDS)
    }

    @Test
    fun theFirstUseOfTheKeyIsAnOrdinaryRequest() {
        val link = MemoryLink(247)
        val seen = mutableListOf<String>()
        val server = link.serve { tls ->
            seen.add(BluetoothFixture.request(tls))
            tls.send(BluetoothFixture.reply("""{"STATUS":{"RESULT":"SUCCESS"},"ITEM":{"VERSION":1}}"""))
        }
        channel(link).use { channel ->
            channel.open(TIMEOUT)
            channel.claim("key-1", TIMEOUT)
        }
        server.get(5, TimeUnit.SECONDS)
        assertTrue(seen.single().startsWith("GET /lumo/bluetooth HTTP/1.1\r\nHost: lumo\r\n"))
        assertTrue("\r\nAUTH: key-1\r\n" in seen.single())
    }

    @Test
    fun anotherCertificateIsRecognizedBeforeAnyRequest() {
        val link = MemoryLink(247)
        val server = link.serve { tls -> tls.read() }
        channel(link, pin = "a".repeat(64)).use { channel ->
            assertThrows(OtherTelevision::class.java) { channel.open(TIMEOUT) }
            assertThrows(IOException::class.java) { channel.exchange(json(), null, TIMEOUT) }
        }
        assertThrows(java.util.concurrent.ExecutionException::class.java) { server.get(5, TimeUnit.SECONDS) }
    }

    @Test
    fun olderTlsIsRefused() {
        val link = MemoryLink(247)
        link.serve("TLSv1.2") { tls -> tls.read() }
        channel(link).use { channel ->
            val failure = assertThrows(IOException::class.java) { channel.open(TIMEOUT) }
            assertFalse(failure is OtherTelevision)
        }
    }

    @Test
    fun missingKeyMaterialAndSilenceEndTheConnection() {
        assertThrows(IOException::class.java) { channel(MemoryLink(247), export = null).exported() }
        assertThrows(IOException::class.java) { channel(MemoryLink(247), export = ByteArray(16)).exported() }
        for (stage in Stage.entries) channel(BlockedLink(stage)).use { channel ->
            assertThrows(SocketTimeoutException::class.java) { channel.open(200) }
            assertThrows(IOException::class.java) { channel.open(TIMEOUT) }
        }
    }

    private companion object {
        const val TIMEOUT = 10_000
    }
}
