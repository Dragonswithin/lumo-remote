/**
 * Bridges an optional playback capture worker to a single Cast media worker. A new or stopped
 * source sends only Opus silence. The UI detaches it without waiting. At most four 20 ms frames
 * are buffered in memory. No persistence. A slow sender drops old audio to stay near live video.
 */
package app.lumoremote

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicReference

internal class CastAudio {
    private val current = AtomicReference<Source?>()
    private val silence = byteArrayOf(0xf8.toByte(), 0xff.toByte(), 0xfe.toByte())

    fun begin() = Source().also { current.set(it) }

    fun next(): ByteArray = current.get()?.read() ?: silence

    fun stop() = current.set(null)

    inner class Source {
        private val frames = ArrayBlockingQueue<ByteArray>(4)

        fun active() = current.get() === this

        fun write(packet: ByteArray) {
            if (!active()) return
            if (!frames.offer(packet)) {
                frames.poll()
                frames.offer(packet)
            }
        }

        fun read(): ByteArray? = frames.poll()?.takeIf { active() }
    }
}
