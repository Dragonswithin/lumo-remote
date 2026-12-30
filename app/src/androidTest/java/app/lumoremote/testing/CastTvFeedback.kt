/**
 * Relays one test Cast stream on a network worker. Counts datagrams independently of media parsing.
 * Unexpected sources are discarded. Only packet counts, RTCP kinds and sizes describe unknown traffic.
 * All media passes unchanged. Except in plain mode, the worker withholds feedback from three through six
 * seconds after the first media packet. Optional receiver events are measured separately from
 * traffic, including during that gap. The receiver's playout
 * clock can be compared with RTP time, but neither identifies the tone or flash. Keep bounded in-memory
 * timing and test clip data. The instrumentation thread closes the socket, checks forwarding failures
 * and can then decode the cues and pair them with the receiver's playout events.
 */
package app.lumoremote.testing

import android.net.Network
import android.os.SystemClock
import app.lumoremote.CastStream
import app.lumoremote.CastVideo
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PortUnreachableException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.concurrent.thread

internal class CastTvFeedback(
    network: Network,
    guest: InetAddress,
    port: Int,
    private val videoReceiver: Int,
    private val audioReceiver: Int,
    picture: CastStream,
    sound: CastStream,
    private val withhold: Boolean = true,
) : AutoCloseable {
    private val destination = InetSocketAddress(guest, port)
    val address: InetAddress = DatagramSocket(null).use {
        network.bindSocket(it)
        it.connect(destination)
        it.localAddress.also { local -> check(local is Inet4Address && !local.isLoopbackAddress) }
    }
    private val socket = DatagramSocket(null).apply {
        try {
            network.bindSocket(this)
            bind(InetSocketAddress(address, 0))
            soTimeout = 10
        } catch (error: Exception) {
            close()
            throw error
        }
    }
    val port: Int = socket.localPort

    private class Volume {
        var count = 0
        var bytes = 0L

        fun add(length: Int) {
            count++
            bytes += length
        }
    }

    /** RTCP blocks can be compound. Keep at most eight distinct public header shapes in each group. */
    private class Kinds {
        private val counts = linkedMapOf<String, Int>()
        private var other = 0
        var total = 0
            private set

        fun add(header: Int, length: Int) {
            total++
            val type = header and 255
            val format = (header ushr 8) and 31
            val kind = if (header ushr 14 == 2 && type in 192..223) "pt${type}f$format" else "invalid"
            val key = "${kind}b$length"
            if (counts.size < 8 || key in counts) counts[key] = (counts[key] ?: 0) + 1 else other++
        }

        override fun toString(): String {
            val entries = counts.entries.joinToString(",") { "${it.key}=${it.value}" }
            return "$total[$entries" + (if (other > 0) ",other=$other" else "") + "]"
        }
    }

    /** Snapshot after relay shutdown. Datagram counts are separate from recognized RTCP blocks. */
    data class Traffic(
        val sent: Int,
        val media: Int,
        val received: Int,
        val wrongPort: Int,
        val recognized: Int,
        val sentBytes: Long,
        val receivedBytes: Long,
    )

    private val outbound = Volume()
    private val rtp = Volume()
    private val received = Volume()
    private val wrongPort = Volume()
    private val recognized = Kinds()
    private val unknown = Kinds()
    private var receiverMismatch = 0
    private var mediaMismatch = 0
    private var malformed = 0
    private var unreachable = 0
    private var videoPackets = 0
    private var videoReports = 0
    private var audioReports = 0
    val traffic get() = Traffic(
        outbound.count, rtp.count, received.count, wrongPort.count, recognized.total, outbound.bytes, received.bytes,
    )

    private class Counts {
        val bins = IntArray(20)
        @Volatile var first = -1L
        var last = -1L
        var count = 0

        fun add(ms: Long) {
            if (first < 0) first = ms
            last = ms
            count++
            val bin = (ms / 3000).toInt()
            if (bin in bins.indices) bins[bin]++
        }

        override fun toString() = "$count@$first..$last[${bins.take((last / 3000 + 1).toInt()).joinToString(",")}]"
    }

    private data class Frame(val sent: Long, val time: Int, val scheduleError: Int, val offset: Double)

    private class Sample(private val frames: List<Frame>) {
        val offset get() = if (frames.isEmpty()) null else frames.sumOf { it.offset } / frames.size

        fun summary(played: Boolean): String {
            if (frames.isEmpty()) return "absent"
            val times = frames.map { it.time }.sorted()
            val span = times.last() - times.first()
            val fps = if (span == 0) "n/a" else decimal((times.size - 1) * 1000.0 / span)
            val gap = times.zipWithNext { a, b -> b - a }.maxOrNull()?.toString() ?: "n/a"
            val error = if (played) " scheduleErrorMs=" + decimal(frames.map { it.scheduleError }.average()) else ""
            return "${times.size}@${times.first()}..${times.last()} fps=$fps maxGapMs=$gap$error"
        }
    }

    /** A receiver may repeat the same event in several reports. Count each RTP timestamp once. */
    private class Events(private val ticksPerMs: Int) {
        private val seen = mutableMapOf<Int, Frame>()

        fun add(pts: Int, sent: Long, time: Int, scheduleError: Int) {
            if (pts in seen) return
            val mediaTime = (pts.toLong() and 0xffffffffL).toDouble() / ticksPerMs
            seen[pts] = Frame(sent, time, scheduleError, time - mediaTime)
        }

        fun sample(period: LongRange) = Sample(seen.values.filter { it.sent in period })

        fun at(pts: Int) = seen[pts]?.time
    }

    private class Track(val stream: CastStream, ticksPerMs: Int) {
        val sent = mutableMapOf<Int, Long>()
        val frames = Counts()
        val ackChanges = Counts()
        val decoded = Events(ticksPerMs)
        val played = Events(ticksPerMs)
        private var checkpoint = -1

        fun frame(pts: Int, ms: Long) {
            if (sent.size >= 30000 || pts in sent) return
            sent[pts] = ms
            frames.add(ms)
        }

        fun acknowledge(id: Int, ms: Long): Boolean {
            if (id == checkpoint || frames.count == 0 || checkpoint < 0 && (id == 255 || id >= frames.count)) {
                return false
            }
            checkpoint = id
            ackChanges.add(ms)
            return true
        }
    }

    private val video = Track(picture, 90)
    private val audio = Track(sound, 48)
    val firstVideoAckMs get() = video.ackChanges.first
    val firstAudioAckMs get() = audio.ackChanges.first
    val uninterrupted get() = affected == 0
    private val clip = CastTvCues(picture, sound)
    private var origin: Int? = null
    private var logPackets = 0
    private var start = -1L
    private var beforeGap = -1L
    private var afterGap = -1L
    private var videoWithheld = 0
    @Volatile private var affected = 0
    @Volatile private var restored = -1L
    /** A video checkpoint advanced after verified feedback on both sides of the withholding interval. */
    val resumed: Boolean get() = restored >= 0
    val verified get() = clip.verified
    val returnedToFullRate get() = clip.roundTrip
    val synchronizedUnderLoad get() = clip.synchronizedUnderLoad
    @Volatile private var failure: Exception? = null
    private val worker = thread(isDaemon = true, name = "CastTvFeedback") {
        try {
            relay()
        } catch (error: Exception) {
            if (!socket.isClosed) failure = error
        }
    }

    private fun relay() {
        val bytes = ByteArray(65535)
        val packet = DatagramPacket(bytes, bytes.size)
        var sender: InetSocketAddress? = null
        while (!socket.isClosed) {
            packet.length = bytes.size
            try {
                socket.receive(packet)
                val now = SystemClock.elapsedRealtime()
                val peer = packet.socketAddress as InetSocketAddress
                val data = ByteBuffer.wrap(bytes, 0, packet.length)
                // A rehearsal shares the receiver's address with the local sender. Establish that
                // sender only from its negotiated RTP or sender report and never change its endpoint.
                when {
                    peer == destination -> {
                        received.add(packet.length)
                        val ms = if (start < 0) -1L else now - start
                        val drop = withhold && ms in GAP
                        if (drop) affected++ else if (sender != null) {
                            socket.send(DatagramPacket(bytes, packet.length, sender))
                        }
                        feedback(data, ms, drop)
                    }
                    peer == sender || sender == null && peer.address == address && localStream(data) -> {
                        sender = peer
                        socket.send(DatagramPacket(bytes, packet.length, destination))
                        outbound.add(packet.length)
                        media(data, now)
                    }
                    peer.address == destination.address -> wrongPort.add(packet.length)
                }
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: PortUnreachableException) {
                // The unconnected relay socket may never receive an ICMP error. Count only observations.
                unreachable++
            }
        }
    }

    private fun localStream(data: ByteBuffer): Boolean {
        if (data.limit() == 28 && data.getInt(0) == 0x80c80006.toInt()) {
            val source = data.getInt(4)
            return source == video.stream.ssrc || source == audio.stream.ssrc
        }
        return mediaTrack(data) != null
    }

    private fun mediaTrack(data: ByteBuffer): Track? {
        if (data.limit() !in 20..1200 || data[0].toInt() and 255 != 0x80) return null
        val track = when (data[1].toInt() and 127) {
            video.stream.payload -> video
            audio.stream.payload -> audio
            else -> return null
        }
        return track.takeIf { it.stream.ssrc == data.getInt(8) }
    }

    @Synchronized
    private fun media(data: ByteBuffer, now: Long) {
        val track = mediaTrack(data) ?: return
        rtp.add(data.limit())
        if (track === video) videoPackets++
        if (start < 0) start = now
        track.frame(data.getInt(4), now - start)
        clip.record(data, track === video)
    }

    private enum class Block { KNOWN, OTHER, RECEIVER_MISMATCH, MEDIA_MISMATCH, MALFORMED }

    /** Classify every block from the exact peer, including reports withheld from the sender. */
    @Synchronized
    private fun feedback(data: ByteBuffer, ms: Long, drop: Boolean) {
        var at = 0
        do {
            val remaining = data.limit() - at
            val header = if (remaining >= 4) data.getShort(at).toInt() and 65535 else 0
            val length = if (remaining >= 4) ((data.getShort(at + 2).toInt() and 65535) + 1) * 4 else 0
            if (length > remaining || header ushr 14 != 2 || (header and 255) !in 192..223) {
                malformed++
                unknown.add(header, remaining)
                return
            }
            val result = classify(data, at, length, header, ms, drop)
            if (result == Block.KNOWN) recognized.add(header, length) else unknown.add(header, length)
            when (result) {
                Block.RECEIVER_MISMATCH -> receiverMismatch++
                Block.MEDIA_MISMATCH -> mediaMismatch++
                Block.MALFORMED -> malformed++
                else -> Unit
            }
            at += length
        } while (at < data.limit())
    }

    private fun classify(data: ByteBuffer, at: Int, length: Int, header: Int, ms: Long, drop: Boolean): Block {
        if (header != 0x82cc && header != 0x81ce && header != 0x8fce) return Block.OTHER
        if (length < 12 || header == 0x8fce && length < 20) return Block.MALFORMED
        val track = when (data.getInt(at + 4)) {
            videoReceiver -> video
            audioReceiver -> audio
            else -> return Block.RECEIVER_MISMATCH
        }
        if (header == 0x82cc) {
            if (data.getInt(at + 8) != CAST) return Block.OTHER
            // Validate all event groups before letting any of them affect the timing report.
            val end = at + length
            var cursor = at + 12
            if (cursor == end) return Block.MALFORMED
            while (cursor + 8 <= end) cursor += 8 + 4 * ((data[cursor + 4].toInt() and 255) + 1)
            if (cursor != end) return Block.MALFORMED
            if (ms >= 0) events(track, data, at, end)
            return Block.KNOWN
        }
        if (data.getInt(at + 8) != track.stream.ssrc) return Block.MEDIA_MISMATCH
        if (header == 0x81ce) return if (length == 12) Block.KNOWN else Block.MALFORMED
        if (data.getInt(at + 12) != CAST) return Block.OTHER
        if (20 + 4 * (data[at + 17].toInt() and 255) > length) return Block.MALFORMED
        if (track === video) videoReports++ else audioReports++
        if (ms >= 0) checkpoint(track, data[at + 16].toInt() and 255, ms, drop)
        return Block.KNOWN
    }

    private fun checkpoint(track: Track, id: Int, ms: Long, drop: Boolean) {
        if (drop) {
            if (track === video) videoWithheld++
            return
        }
        val changed = track.acknowledge(id, ms)
        if (track !== video) return
        if (ms < GAP.first) {
            if (video.ackChanges.count > 0) beforeGap = ms
        } else if (beforeGap >= 0 && videoWithheld > 0) {
            if (afterGap < 0) afterGap = ms
            if (changed && !resumed) restored = ms
        }
    }

    /** Open Screen RTCP APP receiver logs contain one or more frame groups, each with 1–256 events. */
    private fun events(track: Track, data: ByteBuffer, at: Int, limit: Int) {
        logPackets++
        var cursor = at + 12
        while (cursor + 8 <= limit) {
            val pts = data.getInt(cursor)
            val header = data.getInt(cursor + 4)
            val count = (header ushr 24) + 1
            cursor += 8
            val sent = track.sent[pts]
            if (sent == null) {
                cursor += count * 4
                continue
            }
            val base = header and 0xffffff
            val anchor = origin ?: base.also { origin = it }
            // Expand the receiver's 24-bit millisecond clock around the same origin for both tracks.
            val time = anchor + ((base - anchor + 0x800000) and 0xffffff) - 0x800000
            repeat(count) {
                val value = data.getInt(cursor)
                cursor += 4
                val event = when ((value ushr 12) and 15) {
                    12 -> track.played
                    13 -> track.decoded
                    2 -> if (track === audio) track.played else null
                    3 -> if (track === audio) track.decoded else null
                    6 -> if (track === video) track.played else null
                    7 -> if (track === video) track.decoded else null
                    else -> null
                }
                event?.add(pts, sent, time + (value and 0xfff), value shr 16)
            }
        }
    }

    private fun timing(period: LongRange): String {
        val v = video.played.sample(period)
        val a = audio.played.sample(period)
        val audioOffset = a.offset
        val videoOffset = v.offset
        // Positive skew means audio played later relative to its own RTP time than video did.
        val difference = if (audioOffset != null && videoOffset != null) {
            String.format(Locale.ROOT, "%+.1f", audioOffset - videoOffset)
        } else "absent"
        return "video(decoded=${video.decoded.sample(period).summary(false)} played=${v.summary(true)}) " +
            "audio(decoded=${audio.decoded.sample(period).summary(false)} played=${a.summary(true)}) " +
            "receiverClockSkewAudioMinusVideoMs=$difference"
    }

    @Synchronized
    fun report(): String {
        val gap = if (afterGap >= 0) (afterGap - beforeGap).toString() else "absent"
        val counts = "firstVideoAckMs=$firstVideoAckMs firstAudioAckMs=$firstAudioAckMs " +
            "udpSent=${outbound.count} sentBytes=${outbound.bytes} " +
            "mediaPackets=${rtp.count} mediaBytes=${rtp.bytes} " +
            "videoPackets=$videoPackets audioPackets=${rtp.count - videoPackets} " +
            "udpReceived=${received.count + wrongPort.count} exactPeer=${received.count} receivedBytes=${received.bytes} " +
            "wrongPort=${wrongPort.count} wrongPortBytes=${wrongPort.bytes} portUnreachable=$unreachable " +
            "rtcpKnown=$recognized rtcpUnknown=$unknown receiverSsrcMismatch=$receiverMismatch " +
            "mediaSsrcMismatch=$mediaMismatch malformed=$malformed videoCastReports=$videoReports " +
            "audioCastReports=$audioReports ms[3s bins] sentV=${video.frames} sentA=${audio.frames} " +
            "ackChangesV=${video.ackChanges} ackChangesA=${audio.ackChanges} " +
            "dropped=$affected withheldVideoReports=$videoWithheld videoFeedbackGapMs=$gap " +
            "feedbackResumed=$resumed resumedMs=$restored logs=$logPackets"
        if (logPackets == 0) return "$counts receiverTiming=absent receiverClockSkewAudioMinusVideoMs=absent"
        return buildString {
            append("$counts all=${timing(0L..Long.MAX_VALUE)}")
            append(" early0-3s=${timing(0L until 3000L)}")
            if (video.frames.last >= 7000) append(" low6-33s=${timing(6000L until 33000L)}")
            if (video.frames.last >= 38000) append(" late37s+=${timing(37000L..Long.MAX_VALUE)}")
        }
    }

    fun cues(mode: CastVideo, allowResize: Boolean): String {
        check(!worker.isAlive) { "Close the relay before decoding the test clip" }
        return clip.measure(mode, video.played::at, audio.played::at, allowResize)
    }

    override fun close() {
        socket.close()
        worker.join(1000)
        check(!worker.isAlive) { "Cast relay did not stop" }
        failure?.let { throw IllegalStateException("Cast relay failed", it) }
    }

    private companion object {
        const val CAST = 0x43415354
        val GAP = 3000L until 6000L
        fun decimal(value: Double) = String.format(Locale.ROOT, "%.1f", value)
    }
}
