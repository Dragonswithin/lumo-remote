/**
 * Relays one test Cast stream on a network worker. All media passes unchanged. The worker withholds
 * receiver feedback from three through six seconds after the first media packet. Optional receiver
 * events are measured separately from traffic, including during that gap. The receiver's playout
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

    private class Counts {
        val bins = IntArray(20)
        var first = -1L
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
            if (id == checkpoint || checkpoint < 0 && id == 255) return false
            checkpoint = id
            ackChanges.add(ms)
            return true
        }
    }

    private val video = Track(picture, 90)
    private val audio = Track(sound, 48)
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
            } catch (_: SocketTimeoutException) {
                continue
            }
            val now = SystemClock.elapsedRealtime()
            val peer = packet.socketAddress as InetSocketAddress
            // In rehearsal the receiver and sender have the same address but different ports.
            if (peer == destination) {
                val target = sender ?: continue
                val ms = now - start
                val drop = start >= 0 && ms in GAP
                if (drop) affected++ else socket.send(DatagramPacket(bytes, packet.length, target))
                feedback(ByteBuffer.wrap(bytes, 0, packet.length), ms, drop)
            } else if (peer.address == address && (sender == null || peer == sender)) {
                sender = peer
                socket.send(DatagramPacket(bytes, packet.length, destination))
                media(ByteBuffer.wrap(bytes, 0, packet.length), now)
            }
        }
    }

    @Synchronized
    private fun media(data: ByteBuffer, now: Long) {
        if (data.limit() !in 20..1200 || data[0].toInt() and 255 != 0x80) return
        val track = when (data[1].toInt() and 127) {
            video.stream.payload -> video
            audio.stream.payload -> audio
            else -> return
        }
        if (track.stream.ssrc != data.getInt(8)) return
        if (start < 0) start = now
        track.frame(data.getInt(4), now - start)
        clip.record(data, track === video)
    }

    @Synchronized
    private fun feedback(data: ByteBuffer, ms: Long, drop: Boolean) {
        if (start < 0) return
        var offset = 0
        while (offset + 4 <= data.limit()) {
            val at = offset
            val length = ((data.getShort(offset + 2).toInt() and 65535) + 1) * 4
            offset += length
            if (offset > data.limit()) return
            if (length < 12) continue
            val track = when (data.getInt(at + 4)) {
                videoReceiver -> video
                audioReceiver -> audio
                else -> continue
            }
            when (data.getShort(at).toInt() and 65535) {
                0x82cc -> if (data.getInt(at + 8) == 0x43415354) events(track, data, at, offset)
                0x8fce -> if (length >= 20 && data.getInt(at + 8) == track.stream.ssrc &&
                    data.getInt(at + 12) == 0x43415354
                ) {
                    if (20 + 4 * (data[at + 17].toInt() and 255) > length) continue
                    if (drop) {
                        if (track === video) videoWithheld++
                        continue
                    }
                    val changed = track.acknowledge(data[at + 16].toInt() and 255, ms)
                    if (track !== video) continue
                    if (ms < GAP.first) {
                        if (video.ackChanges.count > 0) beforeGap = ms
                    } else if (beforeGap >= 0 && videoWithheld > 0) {
                        if (afterGap < 0) afterGap = ms
                        if (changed && !resumed) restored = ms
                    }
                }
            }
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
            if (cursor + count * 4 > limit) return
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
        val traffic = "ms[3s bins] sentV=${video.frames} sentA=${audio.frames} " +
            "ackChangesV=${video.ackChanges} ackChangesA=${audio.ackChanges} " +
            "dropped=$affected withheldVideoReports=$videoWithheld videoFeedbackGapMs=$gap " +
            "feedbackResumed=$resumed resumedMs=$restored logs=$logPackets"
        if (logPackets == 0) return "$traffic receiverTiming=absent receiverClockSkewAudioMinusVideoMs=absent"
        return buildString {
            append("$traffic all=${timing(0L..Long.MAX_VALUE)}")
            append(" early0-3s=${timing(0L until 3000L)}")
            if (video.frames.last >= 7000) append(" low6-33s=${timing(6000L until 33000L)}")
            if (video.frames.last >= 38000) append(" late37s+=${timing(37000L..Long.MAX_VALUE)}")
        }
    }

    fun cues(mode: CastVideo = CastVideo.FULL_60): String {
        check(!worker.isAlive) { "Close the relay before decoding the test clip" }
        return clip.measure(mode, video.played::at, audio.played::at)
    }

    override fun close() {
        socket.close()
        worker.join(1000)
        check(!worker.isAlive) { "Cast relay did not stop" }
        failure?.let { throw IllegalStateException("Cast relay failed", it) }
    }

    private companion object {
        val GAP = 3000L until 6000L
        fun decimal(value: Double) = String.format(Locale.ROOT, "%.1f", value)
    }
}
