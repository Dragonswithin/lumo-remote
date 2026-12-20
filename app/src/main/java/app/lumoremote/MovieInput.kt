/**
 * Copies only bytes the browser actually consumes to an optional in-memory decoder window.
 * WebView's stream worker owns reads. Cancellation, EOF and I/O errors close the single response.
 * No persistence and no ability to open another connection.
 */
package app.lumoremote

import java.io.IOException
import java.io.InputStream
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean

internal class MovieInput(
    private val input: InputStream,
    private val start: Long,
    private val length: Long,
    window: MovieWindow?,
    private val live: () -> Boolean,
    private val disconnect: () -> Unit,
) : InputStream() {
    // Only the selected movie and candidate own windows. A retired range can keep feeding the
    // browser without keeping old buffers alive.
    private val output = WeakReference(window)
    private val closed = AtomicBoolean()
    private val single = ByteArray(1)
    private var received = 0L
    private var aligned = false

    override fun skip(n: Long): Long {
        // WebView calls skip with the absolute range offset even for a 206 response. The server
        // already positioned that stream. A second skip here would discard the selected picture.
        if (!aligned && start > 0 && n == start && received == 0L && !closed.get()) {
            aligned = true
            return n
        }
        return super.skip(n)
    }

    override fun read(): Int = if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 255

    override fun read(bytes: ByteArray, offset: Int, len: Int): Int {
        if (len == 0) return 0
        if (closed.get()) return -1
        if (!live() || received >= length) {
            close()
            return -1
        }
        val n = try {
            input.read(bytes, offset, minOf(len.toLong(), length - received).toInt())
        } catch (e: IOException) {
            close()
            throw e
        }
        if (n > 0) {
            output.get()?.append(start + received, bytes, offset, n)
            received += n
        }
        if (n == -1 || received >= length) close()
        return n
    }

    override fun close() {
        if (closed.getAndSet(true)) return
        try {
            input.close()
        } finally {
            disconnect()
        }
    }
}
