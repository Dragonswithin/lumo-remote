/**
 * Checks the WebSocket client against in-memory streams: the upgrade request and its refusals,
 * masked sends at each length size, fragmented and control frames, and the limits. No sockets,
 * threads or timers. A fixed random source makes the handshake key and the masks predictable.
 */
package app.lumoremote

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.security.SecureRandom
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WebSocketTest {
    private class Fixed : SecureRandom() {
        override fun nextBytes(bytes: ByteArray) = bytes.fill(7)
    }

    private val key = "BwcHBwcHBwcHBwcHBwcHBw=="
    private val sent = ByteArrayOutputStream()

    private fun head(accept: String = WebSocket.accept(key), status: String = "HTTP/1.1 101 Switching Protocols") =
        "$status\r\nUpgrade: WebSocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n"
            .toByteArray()

    private fun frame(first: Int, payload: ByteArray, masked: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(first)
        val flag = if (masked) 0x80 else 0
        when {
            payload.size <= 125 -> out.write(flag or payload.size)
            payload.size <= 0xFFFF -> {
                out.write(flag or 126)
                out.write(byteArrayOf((payload.size shr 8).toByte(), payload.size.toByte()))
            }
            else -> {
                out.write(flag or 127)
                out.write(ByteArray(4) + ByteArray(4) { (payload.size shr (24 - 8 * it)).toByte() })
            }
        }
        if (masked) out.write(ByteArray(4))
        out.write(payload)
        return out.toByteArray()
    }

    private fun open(vararg frames: ByteArray): WebSocket {
        val input = ByteArrayInputStream(head() + frames.fold(ByteArray(0), ByteArray::plus))
        return WebSocket.open(input, sent, "tv:8002", "/channel?name=TA%3D%3D", Fixed()).also { sent.reset() }
    }

    /** Reads back one client frame: opcode byte and unmasked payload. */
    private fun clientFrames(): List<Pair<Int, ByteArray>> {
        val bytes = sent.toByteArray()
        val frames = mutableListOf<Pair<Int, ByteArray>>()
        var at = 0
        while (at < bytes.size) {
            val first = bytes[at].toInt() and 0xFF
            val second = bytes[at + 1].toInt() and 0xFF
            assertTrue("A client frame must be masked", second and 0x80 != 0)
            var length = second and 0x7F
            at += 2
            if (length == 126) {
                length = ((bytes[at].toInt() and 0xFF) shl 8) or (bytes[at + 1].toInt() and 0xFF)
                at += 2
            } else if (length == 127) {
                length = (4 until 8).fold(0) { sum, i -> (sum shl 8) or (bytes[at + i].toInt() and 0xFF) }
                at += 8
            }
            val mask = bytes.copyOfRange(at, at + 4)
            at += 4
            frames += first to ByteArray(length) { (bytes[at + it].toInt() xor mask[it and 3].toInt()).toByte() }
            at += length
        }
        return frames
    }

    @Test
    fun acceptValueMatchesTheStandardsExample() {
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", WebSocket.accept("dGhlIHNhbXBsZSBub25jZQ=="))
    }

    @Test
    fun upgradeRequestNamesTheChannelAndARefusedUpgradeFails() {
        val request = ByteArrayOutputStream()
        WebSocket.open(ByteArrayInputStream(head()), request, "tv:8002", "/channel?name=TA%3D%3D", Fixed())
        val text = request.toString(Charsets.US_ASCII.name())
        assertTrue(text.startsWith("GET /channel?name=TA%3D%3D HTTP/1.1\r\nHost: tv:8002\r\n"))
        assertTrue(text.contains("Sec-WebSocket-Key: $key\r\n") && text.endsWith("Sec-WebSocket-Version: 13\r\n\r\n"))
        val endless = ByteArray(9000) { 'a'.code.toByte() }
        val refusals = listOf(head(accept = "wrong"), head(status = "HTTP/1.1 200 OK"), endless)
        for (reply in refusals) {
            assertThrows(WebSocketException::class.java) {
                WebSocket.open(ByteArrayInputStream(reply), ByteArrayOutputStream(), "tv:8002", "/channel", Fixed())
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            WebSocket.open(ByteArrayInputStream(head()), ByteArrayOutputStream(), "tv", "/a b", Fixed())
        }
        assertThrows(EOFException::class.java) {
            WebSocket.open(ByteArrayInputStream(ByteArray(0)), ByteArrayOutputStream(), "tv", "/a", Fixed())
        }
    }

    @Test
    fun sendsMaskedTextAtEveryLengthSize() {
        val socket = open()
        for (size in listOf(5, 125, 126, 65535, 65536)) {
            sent.reset()
            val text = "é".repeat(1) + "a".repeat(size - 2)
            socket.send(text)
            val (first, payload) = clientFrames().single()
            assertEquals(0x81, first)
            assertEquals(size, payload.size)
            assertEquals(text, payload.toString(Charsets.UTF_8))
        }
    }

    @Test
    fun readsWholeAndFragmentedMessagesAndAnswersAPingBetweenFragments() {
        val socket =
            open(
                frame(0x81, "one".toByteArray()),
                frame(0x01, "tw".toByteArray()),
                frame(0x89, "hi".toByteArray()),
                frame(0x8A, ByteArray(0)),
                frame(0x80, "o".toByteArray()),
                frame(0x81, ByteArray(300) { 'x'.code.toByte() }),
            )
        assertEquals("one", socket.receive())
        assertEquals("two", socket.receive())
        val (first, payload) = clientFrames().single()
        assertEquals(0x8A, first)
        assertArrayEquals("hi".toByteArray(), payload)
        assertEquals(300, socket.receive()?.length)
        assertThrows(EOFException::class.java) { socket.receive() }
    }

    @Test
    fun aCloseFromTheDeviceIsAnsweredOnceAndEndsTheConnection() {
        val socket = open(frame(0x88, byteArrayOf(0x03, 0xE8.toByte()) + "bye".toByteArray()))
        assertNull(socket.receive())
        val (first, payload) = clientFrames().single()
        assertEquals(0x88, first)
        assertArrayEquals(byteArrayOf(0x03, 0xE8.toByte()), payload)
        sent.reset()
        socket.close()
        assertEquals(0, sent.size())
        assertThrows(WebSocketException::class.java) { socket.send("late") }
    }

    @Test
    fun closingFirstSendsOneGoodbye() {
        val socket = open()
        socket.close()
        socket.close()
        assertEquals(listOf(0x88), clientFrames().map { it.first })
    }

    @Test
    fun framesThatBreakTheRulesAreRefused() {
        val bad =
            listOf(
                frame(0x81, "x".toByteArray(), masked = true),
                frame(0xC1, "x".toByteArray()),
                frame(0x82, "x".toByteArray()),
                frame(0x80, "x".toByteArray()),
                frame(0x09, "x".toByteArray()),
                frame(0x89, ByteArray(126)),
                frame(0x81, byteArrayOf(0xC3.toByte(), 0x28)),
                frame(0x01, "a".toByteArray()) + frame(0x81, "b".toByteArray()),
                frame(0x81, ByteArray(WebSocket.MAX_MESSAGE_BYTES + 1)),
                frame(0x01, ByteArray(WebSocket.MAX_MESSAGE_BYTES)) + frame(0x80, ByteArray(1)),
            )
        for (bytes in bad) assertThrows(WebSocketException::class.java) { open(bytes).receive() }
    }
}
