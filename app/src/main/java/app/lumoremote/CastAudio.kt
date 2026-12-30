/**
 * Carries stereo samples from the approved projection, page or movie decoder to the encoder and Opus packets
 * to the sender. PCM carries the start of its block on the video clock. The encoder pairs
 * packets with accepted inputs in order. Only the media worker advances the RTP timeline.
 * Changing sources retires both queues and any outstanding codec output.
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
private const val FRAME_NS = 20_000_000L
private const val FRAME_TICKS = CAST_SAMPLE_RATE / 50L

internal class CastAudio(private val clock: () -> Long = System::nanoTime) {
    class Block(val data: ByteArray, val startNs: Long)

    private val current = AtomicReference<Source?>()
    private val silence = byteArrayOf(0xf8.toByte(), 0xff.toByte(), 0xfe.toByte())
    private var next = 0L

    fun begin() = Source().also { current.set(it) }

    /** Keep at most three completed intervals after a stall. Never overwrite already sent silence. */
    fun drain(startNs: Long, nowNs: Long, emit: (ByteArray, Long) -> Unit) {
        val now = ticks(nowNs - startNs)
        val earliest = (now / FRAME_TICKS - 3) * FRAME_TICKS
        next = maxOf(next, earliest)
        var discarded = 0
        while (next <= now) {
            val block = if (discarded < BUFFER_FRAMES) current.get()?.track?.read() else null
            if (block == null) {
                if (next + FRAME_TICKS > now) return
                emit(silence, next)
            } else {
                val pts = ticks(block.startNs - startNs)
                if (pts < earliest) {
                    discarded++
                    continue
                }
                next = pts.coerceIn(next, now)
                emit(block.data, next)
            }
            next += FRAME_TICKS
        }
    }

    private fun ticks(ns: Long) = ns / 1000 * CAST_SAMPLE_RATE / 1_000_000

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

            private val samples = ArrayBlockingQueue<Block>(BUFFER_FRAMES)
            private val frames = ArrayBlockingQueue<Block>(BUFFER_FRAMES)
            // Encoder worker only. A new track has its own codec and its own pending timestamps.
            private val submitted = ArrayDeque<Long>()
            private var previous: Long? = null

            fun submit(pcm: ByteArray) {
                if (pcm.size == PCM_BYTES && active()) samples.keepLatest(Block(pcm, clock() - FRAME_NS))
            }

            fun input(): Block? = samples.poll(20, TimeUnit.MILLISECONDS)?.takeIf { active() }

            fun queued(startNs: Long) {
                check(submitted.size < BUFFER_FRAMES)
                submitted.addLast(startNs)
            }

            fun write(packet: ByteArray) {
                if (!active()) return
                val captured = submitted.removeFirst()
                // Multiple blocks can arrive in one WebView callback burst. Space them as PCM,
                // bounding lookahead even when a producer persistently runs faster than real time.
                val start = previous?.let {
                    (it + FRAME_NS).coerceIn(captured, captured + (BUFFER_FRAMES - 1) * FRAME_NS)
                } ?: captured
                previous = start
                frames.keepLatest(Block(packet, start))
            }

            private fun ArrayBlockingQueue<Block>.keepLatest(packet: Block) {
                if (!offer(packet)) {
                    poll()
                    offer(packet)
                }
            }

            fun read(): Block? = frames.poll()?.takeIf { active() }
        }
    }
}
