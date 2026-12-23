/**
 * A small WebSocket client for one device connection, limited to what a TV's remote channel
 * needs: the opening handshake, text messages, ping, pong and close. It works on streams the
 * caller supplies, so the pinned TLS socket and its timeouts stay with the caller. Reads block one
 * worker and sends may come from others. Messages and handshake replies are size-limited. Nothing
 * is saved. A reply that breaks the protocol raises [WebSocketException], and a stream failure
 * propagates as it is.
 */
package app.lumoremote

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

internal class WebSocketException(message: String) : IOException(message)

internal class WebSocket
private constructor(
    private val input: DataInputStream,
    private val output: OutputStream,
    private val random: SecureRandom,
) : Closeable {
    @Volatile private var closed = false

    fun send(text: String) = write(TEXT, text.toByteArray())

    /** The next text message, or null once the device has closed the connection. */
    fun receive(): String? {
        val message = ByteArrayOutputStream()
        var started = false
        while (true) {
            val first = input.readUnsignedByte()
            val second = input.readUnsignedByte()
            // A server never masks, and no extension that would use the reserved bits was offered.
            if (first and 0x70 != 0 || second and 0x80 != 0) throw WebSocketException("Malformed frame.")
            val opcode = first and 0x0F
            val last = first and 0x80 != 0
            val short = second and 0x7F
            val length =
                when (short) {
                    126 -> input.readUnsignedShort().toLong()
                    127 -> input.readLong()
                    else -> short.toLong()
                }
            val control = opcode >= CLOSE
            if (control && (!last || short > 125)) throw WebSocketException("Malformed control frame.")
            if (length < 0 || length > MAX_MESSAGE_BYTES - message.size()) {
                throw WebSocketException("Message exceeded the expected size.")
            }
            val payload = ByteArray(length.toInt())
            input.readFully(payload)
            when (opcode) {
                TEXT -> if (started) throw WebSocketException("Unexpected new message.") else started = true
                CONTINUATION -> if (!started) throw WebSocketException("Unexpected continuation.")
                CLOSE -> {
                    runCatching { write(CLOSE, payload.copyOf(minOf(payload.size, 2))) }
                    closed = true
                    return null
                }
                PING -> write(PONG, payload)
                PONG -> Unit
                else -> throw WebSocketException("Unsupported frame.")
            }
            if (control) continue
            message.write(payload)
            if (last) return decode(message.toByteArray())
        }
    }

    /** Says goodbye once, then closes both streams. Safe to call again. */
    override fun close() {
        if (!closed) runCatching { write(CLOSE, byteArrayOf(0x03, 0xE8.toByte())) }
        closed = true
        runCatching { output.close() }
        runCatching { input.close() }
    }

    private fun write(opcode: Int, payload: ByteArray) {
        if (closed) throw WebSocketException("Connection is closed.")
        val mask = ByteArray(4).also(random::nextBytes)
        val frame = ByteArrayOutputStream(payload.size + 14)
        frame.write(0x80 or opcode)
        when {
            payload.size <= 125 -> frame.write(0x80 or payload.size)
            payload.size <= 0xFFFF -> {
                frame.write(0x80 or 126)
                frame.write(payload.size shr 8)
                frame.write(payload.size and 0xFF)
            }
            else -> {
                frame.write(0x80 or 127)
                frame.write(ByteBuffer.allocate(8).putLong(payload.size.toLong()).array())
            }
        }
        frame.write(mask)
        for (index in payload.indices) frame.write(payload[index].toInt() xor mask[index and 3].toInt())
        // One write per frame keeps frames from different threads apart.
        synchronized(output) {
            output.write(frame.toByteArray())
            output.flush()
        }
    }

    companion object {
        const val MAX_MESSAGE_BYTES = 256 * 1024
        private const val MAX_HANDSHAKE_BYTES = 8 * 1024
        private const val CONTINUATION = 0
        private const val TEXT = 1
        private const val CLOSE = 8
        private const val PING = 9
        private const val PONG = 10
        private const val ACCEPT_SUFFIX = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        /** Upgrades an open connection. [path] carries the channel and its query. */
        fun open(
            input: InputStream,
            output: OutputStream,
            host: String,
            path: String,
            random: SecureRandom = SecureRandom(),
        ): WebSocket {
            require(path.startsWith("/") && (path + host).none { it <= ' ' || it.code > 126 })
            val key = Base64.getEncoder().encodeToString(ByteArray(16).also(random::nextBytes))
            val request =
                "GET $path HTTP/1.1\r\nHost: $host\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                    "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n"
            output.write(request.toByteArray(Charsets.US_ASCII))
            output.flush()
            val reader = DataInputStream(BufferedInputStream(input))
            val lines = readHead(reader)
            val headers =
                lines.drop(1).associate {
                    it.substringBefore(':').trim().lowercase() to it.substringAfter(':', "").trim()
                }
            if (
                !lines.first().startsWith("HTTP/1.1 101") ||
                    !headers["upgrade"].equals("websocket", ignoreCase = true) ||
                    headers["sec-websocket-accept"] != accept(key)
            ) {
                throw WebSocketException("Device refused the connection upgrade.")
            }
            return WebSocket(reader, output, random)
        }

        /** The value a server must return for [key], which proves it understood the upgrade. */
        internal fun accept(key: String): String =
            Base64.getEncoder()
                .encodeToString(MessageDigest.getInstance("SHA-1").digest((key + ACCEPT_SUFFIX).toByteArray()))

        private fun readHead(reader: DataInputStream): List<String> {
            val head = ByteArrayOutputStream()
            var matched = 0
            while (matched < 4) {
                if (head.size() >= MAX_HANDSHAKE_BYTES) throw WebSocketException("Upgrade reply was too long.")
                val byte = reader.readUnsignedByte()
                head.write(byte)
                matched = if (byte == "\r\n\r\n"[matched].code) matched + 1 else if (byte == '\r'.code) 1 else 0
            }
            return head.toString(Charsets.ISO_8859_1.name()).trimEnd().split("\r\n")
        }

        private fun decode(bytes: ByteArray): String =
            try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes))
                    .toString()
            } catch (_: CharacterCodingException) {
                throw WebSocketException("Message was not valid text.")
            }
    }
}
