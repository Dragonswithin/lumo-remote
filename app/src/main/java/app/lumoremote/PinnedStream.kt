/**
 * Drives TLS over a reliable byte stream. One worker handles both directions, including
 * handshake tasks and post-handshake records. The channel owns timeouts and closes the raw
 * transport to interrupt I/O. EOF, bad TLS or an oversized record aborts the exchange.
 * No network sockets, credentials or saved state.
 */
package app.lumoremote

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLEngineResult.Status
import javax.net.ssl.SSLException

internal class PinnedStream(
    private val engine: SSLEngine,
    private val input: InputStream,
    private val output: OutputStream,
    transmitSize: Int,
) : InputStream() {
    private val chunk = minOf(transmitSize, MAX_CHUNK)
    private val incoming = ByteBuffer.allocate(RECORD).apply { limit(0) }
    private val outgoing = ByteBuffer.allocate(RECORD)
    private val plain = ByteBuffer.allocate(RECORD).apply { limit(0) }
    private val empty = ByteBuffer.allocate(0)

    init {
        if (chunk <= 0) throw SSLException("Invalid channel packet size.")
        engine.beginHandshake()
        handshake()
    }

    fun send(bytes: ByteArray) {
        val source = ByteBuffer.wrap(bytes)
        while (source.hasRemaining()) {
            wrap(source)
            handshake()
        }
    }

    override fun read(): Int {
        receive()
        return plain.get().toInt() and 255
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        receive()
        val count = minOf(plain.remaining(), length)
        plain.get(bytes, offset, count)
        return count
    }

    private fun receive() {
        while (!plain.hasRemaining()) {
            unwrap()
            handshake()
        }
    }

    private fun handshake() {
        while (true) {
            when (engine.handshakeStatus) {
                HandshakeStatus.NOT_HANDSHAKING, HandshakeStatus.FINISHED -> return
                HandshakeStatus.NEED_TASK -> (engine.delegatedTask ?: throw SSLException("Missing TLS task.")).run()
                HandshakeStatus.NEED_WRAP -> wrap(empty)
                HandshakeStatus.NEED_UNWRAP -> unwrap()
                else -> throw SSLException("Unsupported TLS state.")
            }
        }
    }

    private fun wrap(source: ByteBuffer) {
        val before = engine.handshakeStatus
        outgoing.clear()
        progress(before, engine.wrap(source, outgoing))
        var offset = 0
        while (offset < outgoing.position()) {
            val length = minOf(chunk, outgoing.position() - offset)
            output.write(outgoing.array(), offset, length)
            offset += length
        }
        output.flush()
    }

    private fun unwrap() {
        val before = engine.handshakeStatus
        plain.compact()
        val result = engine.unwrap(incoming, plain)
        plain.flip()
        if (result.status != Status.BUFFER_UNDERFLOW) return progress(before, result)
        // A record can span many packets. Preserve a partial header as well as a partial body.
        incoming.compact()
        if (!incoming.hasRemaining()) throw SSLException("TLS record too large.")
        val count = input.read(incoming.array(), incoming.position(), minOf(MAX_CHUNK, incoming.remaining()))
        if (count <= 0) throw EOFException()
        incoming.position(incoming.position() + count)
        incoming.flip()
    }

    private fun progress(before: HandshakeStatus, result: SSLEngineResult) {
        if (result.status == Status.CLOSED) throw EOFException()
        if (result.status != Status.OK) throw SSLException("Invalid TLS record.")
        if (result.bytesConsumed() == 0 && result.bytesProduced() == 0 && result.handshakeStatus == before)
            throw SSLException("TLS made no progress.")
    }

    private companion object {
        const val RECORD = 32 * 1024 // One TLS record plus overhead, with a fixed bound on both directions.
        const val MAX_CHUNK = 512
    }
}
