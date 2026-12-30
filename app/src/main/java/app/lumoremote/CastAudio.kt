/**
 * Carries stereo samples from the page or its movie decoder to the encoder and Opus packets
 * to the sender. Changing sources retires both queues and any outstanding codec output.
 * Only the encoder waits for input. Each in-memory queue drops old frames when full. Detached
 * pages and underruns give the sender silence once a 20 ms interval ends. No audio is saved.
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

    // The packet timestamp marks the start of its 20 ms of sound. Leave the current interval
    // open for the encoder. Once it ends, fill a missing packet with silence to keep the clock.
    fun next(complete: Boolean): ByteArray? = current.get()?.track?.read() ?: silence.takeIf { complete }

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

            fun read(): ByteArray? = frames.poll()?.takeIf { active() }
        }
    }
}
