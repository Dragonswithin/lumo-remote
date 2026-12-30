/**
 * Sends a private web display or approved app projection over Cast RTP. A media worker owns the
 * connected, nonblocking UDP socket and drives the encoder and RTCP loop together. [CastFlow] turns the
 * receiver's feedback into the bit rate and picture rate that the encoder follows.
 * Both page and projection audio require an accepted sound track. No persisted frames or listener.
 * Distinguishes no initial confirmation from a later loss. Either timeout, a stopped display
 * or an encoder failure closes the session.
 */
package app.lumoremote

import android.content.Context
import android.media.projection.MediaProjection
import android.net.Network
import android.os.Build
import android.view.Display
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.DatagramChannel
import java.util.concurrent.locks.LockSupport

/** Only suggest network isolation when media went out and neither track was ever acknowledged. */
internal fun castMediaTimeout(pictureSent: Boolean, pictureConfirmed: Boolean, soundConfirmed: Boolean) = when {
    pictureConfirmed || soundConfirmed -> R.string.cast_lost
    pictureSent -> R.string.cast_blocked
    else -> R.string.cast_encode_failed
}

internal class CastMedia(
    private val network: Network,
    private val address: InetAddress,
    private val stream: CastStream,
    private val sound: CastStream,
    private val destination: CastDestination,
    encoderName: String?,
) {
    val audio = destination.soundReceiver?.let { CastAudio() }
    // Older versions of Presentation can dismiss the page when display metrics change.
    private val flow = CastFlow(
        destination.video, System.nanoTime(), destination.canScaleDown && Build.VERSION.SDK_INT >= 31,
    )
    private val encoderName = encoderName.takeUnless { destination.video == CastVideo.HD }

    fun play(context: Context, active: () -> Boolean, screen: (Display) -> Unit, receiving: () -> Unit) =
        send(CastEncoder(flow, context, screen, encoderName), active, receiving)

    fun project(projection: MediaProjection, active: () -> Boolean, receiving: () -> Unit) {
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
                encoder.run(active, output.video, output::refresh, output::frame)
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
        val video = CastVideoClock(start)
        private val buffer = ByteBuffer.allocate(2048)
        private var lastFeedback: Long? = null
        private var nextReport = start
        private var nextBurst = start
        private var burst = 0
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
                audio.drain(start, now) { packet, pts -> soundPackets.frame(packet, true, pts) }
            }
            if (video.stalled(now)) throw ConnectionProblem(Guidance(R.string.cast_encode_failed))
            // The encoder can go quiet indefinitely on a still page. After the first video
            // acknowledgement, the receiver's feedback tells us whether it is still connected.
            val feedback = lastFeedback
            if (feedback != null && now - feedback > 7_000_000_000L) {
                val message = castMediaTimeout(
                    packets.oldest != null, packets.receiving, soundPackets?.receiving == true,
                )
                throw ConnectionProblem(Guidance(message))
            }
            return video.needsKeyFrame || packets.needsKeyFrame
        }

        fun frame(data: ByteArray, key: Boolean, timeUs: Long) {
            val now = System.nanoTime()
            val pts = video.timestamp(timeUs, now, key)
            flow.encoded(now - timeUs * 1000, timeUs, waitingForKeyFrame = video.needsKeyFrame)
            if (pts == null || !packets.accepts(key)) {
                flow.dropped(now)
                return
            }
            packets.frame(data, key, pts)
            // A late first key is an encoder issue. Start the TV deadline only after sending it.
            if (lastFeedback == null) lastFeedback = now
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
