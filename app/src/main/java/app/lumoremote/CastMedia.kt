/**
 * Sends a private web display or approved app projection over Cast RTP. A media worker owns the
 * connected, nonblocking UDP socket and drives the encoder and RTCP loop together. [CastFlow] turns the
 * receiver's feedback into the bit rate and picture rate that the encoder follows.
 * No persisted frames or listener.
 * Lost feedback, a stopped display or encoder failure closes the session.
 */
package app.lumoremote

import android.content.Context
import android.media.projection.MediaProjection
import android.net.Network
import android.view.Display
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.util.concurrent.locks.LockSupport

internal class CastMedia(
    private val network: Network,
    private val address: InetAddress,
    private val stream: CastStream,
    private val sound: CastStream,
    private val destination: CastDestination,
    encoderName: String?,
) {
    val audio = destination.soundReceiver?.let { CastAudio() }
    private val flow = CastFlow(destination.video, System.nanoTime())
    private val encoderName = encoderName.takeUnless { destination.video == CastVideo.HD }

    fun play(context: Context, active: () -> Boolean, screen: (Display) -> Unit, receiving: () -> Unit) =
        send(CastEncoder(flow, context, screen, encoderName), active, receiving)

    fun project(projection: MediaProjection, active: () -> Boolean, receiving: () -> Unit) {
        check(audio == null)
        send(CastEncoder(flow, projection, encoderName), active, receiving)
    }

    private fun send(encoder: CastEncoder, active: () -> Boolean, receiving: () -> Unit) {
        DatagramChannel.open().use { channel ->
            network.bindSocket(channel.socket())
            channel.configureBlocking(false)
            // Only the port comes from negotiation. A reply cannot redirect video to a different host.
            channel.connect(InetSocketAddress(address, destination.port))
            val output = Output(channel, active, receiving)
            try {
                encoder.run(active, output::refresh, output::frame)
            } finally {
                audio?.stop()
            }
        }
    }

    private inner class Output(
        private val channel: DatagramChannel,
        private val active: () -> Boolean,
        private val receiving: () -> Unit,
    ) {
        private val start = System.nanoTime()
        private val wall = System.currentTimeMillis()
        private val packets = CastPackets(stream, destination.receiver, confirmed = flow::confirmed, send = ::write)
        private val soundPackets = destination.soundReceiver?.let { CastPackets(sound, it, send = ::write) }
        private var nextAudio = 0L
        private val buffer = ByteBuffer.allocate(2048)
        private var lastFeedback = start
        private var nextReport = start
        private var nextBurst = start
        private var burst = 0
        private var offsetUs: Long? = null
        private var lastTimestamp = -1L
        private var connected = false

        fun refresh(): Boolean {
            val now = System.nanoTime()
            for (i in 0..15) {
                buffer.clear()
                if (channel.read(buffer) <= 0) break
                buffer.flip()
                if (packets.feedback(buffer)) lastFeedback = now
                buffer.rewind()
                soundPackets?.feedback(buffer)
            }
            flow.update(now, packets.oldest?.let { now - it })
            if (packets.receiving && !connected) {
                connected = true
                receiving()
            }
            val elapsed = (now - start) / 1000
            if (now >= nextReport) {
                packets.report(wall + elapsed / 1000, elapsed * 9 / 100)
                soundPackets?.report(wall + elapsed / 1000, elapsed * CAST_SAMPLE_RATE / 1_000_000)
                nextReport = now + 250_000_000
            }
            if (soundPackets != null && audio != null) {
                // Both tracks share a clock. A ready frame can use the current interval right
                // away. Sending silence here too early pushes real samples into later intervals.
                val tick = elapsed / 20_000
                if (tick - 3 > nextAudio) audio.skip(tick - 3 - nextAudio)
                nextAudio = maxOf(nextAudio, tick - 3)
                while (nextAudio <= tick) {
                    val packet = audio.next(complete = nextAudio < tick) ?: break
                    soundPackets.frame(packet, true, nextAudio++ * CAST_SAMPLE_RATE / 50)
                }
            }
            // The encoder can go quiet indefinitely on a still page. After the first video
            // acknowledgement, the receiver's feedback tells us whether it is still connected.
            if (now - lastFeedback > 7_000_000_000L || !connected && now - start > 7_000_000_000L) {
                throw ConnectionProblem(Guidance(R.string.cast_lost))
            }
            return packets.needsKeyFrame
        }

        fun frame(data: ByteArray, key: Boolean, timeUs: Long) {
            if (!packets.accepts(key)) return
            val now = System.nanoTime()
            val elapsed = (now - start) / 1000
            flow.encoded((elapsed - timeUs) * 1000)
            val pts = timeUs - (offsetUs ?: (timeUs - elapsed).also { offsetUs = it })
            val reference = if (pts in elapsed - 250_000..elapsed + 50_000) pts else elapsed
            lastTimestamp = maxOf(lastTimestamp + 1, reference * 9 / 100)
            packets.frame(data, key, lastTimestamp)
        }

        private fun write(packet: ByteBuffer) {
            check(active())
            // Pace large keyframes in small bursts instead of overflowing a Wi-Fi transmit queue.
            if (++burst == 8) {
                burst = 0
                val wait = nextBurst - System.nanoTime()
                if (wait > 0) LockSupport.parkNanos(wait)
                nextBurst = System.nanoTime() + 2_000_000
            }
            channel.write(packet)
        }
    }
}
