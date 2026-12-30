/**
 * Carries stereo samples from the page or its movie decoder to the encoder and Opus packets
 * to the sender. Changing sources retires both queues and any outstanding codec output.
 * Only the encoder waits for input. Each in-memory queue drops old frames when full. Detached
 * pages and underruns give the sender silence. No audio is saved.
 */
package app.lumoremote

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

internal const val PCM_BYTES = CAST_SAMPLE_RATE / 50 * 2 * Short.SIZE_BYTES // 20 ms, stereo, signed 16-bit
// A muted WebView can deliver several render blocks together, including 13 frames at startup.
private const val BUFFER_FRAMES = 16

internal class CastAudio {
    private val current = AtomicReference<Source?>()
    private val silence = byteArrayOf(0xf8.toByte(), 0xff.toByte(), 0xfe.toByte())

    fun begin() = Source().also { current.set(it) }

    fun next(): ByteArray = current.get()?.track?.read() ?: silence

    /** Drop old Opus packets when the media clock skips ticks during a video encoder change. */
    fun skip(ticks: Long) {
        current.get()?.track?.skip(ticks)
    }

    fun stop() = current.set(null)

    inner class Source {
        @Volatile
        var track = Track(movie = false)
            private set

        fun active() = current.get() === this

        fun close() = current.compareAndSet(this, null)

        fun submit(pcm: ByteArray) {
            val target = track
            if (!target.movie) target.submit(pcm)
        }

        // Only the movie worker changes tracks. A late page callback keeps its old queue.
        fun selectMovie(playing: Boolean): Track {
            if (track.movie != playing) track = Track(playing)
            return track
        }

        inner class Track(val movie: Boolean) {
            fun active() = this@Source.active() && track === this

            private val samples = ArrayBlockingQueue<ByteArray>(BUFFER_FRAMES)
            private val frames = ArrayBlockingQueue<ByteArray>(BUFFER_FRAMES)
            private var primingTicks = 0

            fun submit(pcm: ByteArray) {
                if (pcm.size == PCM_BYTES && active()) samples.keepLatest(pcm)
            }

            fun input(): ByteArray? = samples.poll(20, TimeUnit.MILLISECONDS)?.takeIf { active() }

            fun write(packet: ByteArray) {
                if (active()) frames.keepLatest(packet)
            }

            fun skip(ticks: Long) {
                repeat(minOf(ticks, frames.size.toLong()).toInt()) { frames.poll() }
            }

            private fun ArrayBlockingQueue<ByteArray>.keepLatest(packet: ByteArray) {
                if (!offer(packet)) {
                    poll()
                    offer(packet)
                }
            }

            // The sender alone calls read, once per 20 ms tick. When WebView starts in small bursts,
            // reserve at most 40 ms to bridge the gap between callbacks. Larger bursts can play now.
            fun read(): ByteArray? {
                if (frames.isEmpty()) {
                    primingTicks = 0
                    return null
                }
                if (primingTicks < 2 && frames.size < 6) {
                    primingTicks++
                    return null
                }
                primingTicks = 2
                return frames.poll()?.takeIf { active() }
            }
        }
    }
}
