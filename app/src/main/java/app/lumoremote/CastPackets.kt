/**
 * Encrypts Cast frames, splits them into RTP datagrams and interprets RTCP feedback on one media
 * worker. Retains a bounded window of ciphertext in memory for retransmission and reports how long each
 * frame waited for the receiver's confirmation. Video pauses before the eight-bit frame number
 * becomes ambiguous. No disk or network calls. Malformed, stale or foreign feedback cannot select
 * a destination or supply payload bytes.
 */
package app.lumoremote

import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal class CastPackets(
    private val stream: CastStream,
    private val receiver: Int,
    private val clock: () -> Long = System::nanoTime,
    private val confirmed: (Long) -> Unit = {},
    private val send: (ByteBuffer) -> Unit,
) {
    private val cipher = Cipher.getInstance("AES/CTR/NoPadding")
    private val key = SecretKeySpec(stream.key, "AES")
    private val buffer = ByteBuffer.allocate(1200)
    private val pending = ArrayDeque<Frame>()
    private var retained = 0
    private var sequence = SecureRandom().nextInt(65536)
    private var nextId = 0L
    private var packets = 0
    private var octets = 0
    private var lastTimestamp = -1L
    private var acknowledged = -1L
    private var needsSync = false
    private val outstanding get() = nextId - 1 - acknowledged

    val receiving get() = acknowledged >= 0

    /** Send time of the oldest retained frame still awaiting confirmation. */
    val oldest get() = pending.firstOrNull()?.sent

    // Leave room for a late receiver to join or recover from a lost frame. Even at startup, the
    // oldest possible checkpoint must remain within the same window used to interpret replies.
    val needsKeyFrame
        get() =
            if (outstanding < PAUSE_AT) needsSync
            else outstanding < WINDOW && clock() - pending.last().sent >= RETRY_NS

    /** Call once per encoded video frame. After a skipped frame, its dependents must also be skipped. */
    fun accepts(key: Boolean): Boolean {
        if (outstanding < PAUSE_AT) return key || !needsSync
        if (key && needsKeyFrame) return true
        needsSync = true
        return false
    }

    fun frame(data: ByteArray, keyFrame: Boolean, timestamp: Long) {
        require(data.size in 1..1_048_576 && nextId <= 0xffffffffL)
        require(timestamp > lastTimestamp && (keyFrame || nextId > 0))
        val id = nextId++
        lastTimestamp = timestamp
        val iv = stream.mask.copyOf()
        val nonce = ByteBuffer.wrap(iv)
        nonce.putInt(8, nonce.getInt(8) xor id.toInt())
        cipher.init(Cipher.ENCRYPT_MODE, key, IvParameterSpec(iv))
        val frame = Frame(id, timestamp.toInt(), keyFrame, cipher.doFinal(data))
        if (keyFrame) needsSync = false
        pending.addLast(frame)
        retained += frame.data.size
        while (pending.size > 96 || retained > 4 * 1024 * 1024) discardFirst()
        for (part in 0..frame.last) packet(frame, part)
        frame.sent = clock()
    }

    // Pair the local media clock with wall time. The receiver uses this even for a still page.
    fun report(millis: Long, timestamp: Long) {
        val seconds = millis / 1000 + 2_208_988_800L
        val fraction = ((millis % 1000) shl 32) / 1000
        buffer.clear()
        buffer.putInt(0x80c80006.toInt()).putInt(stream.ssrc)
        buffer.putInt(seconds.toInt()).putInt(fraction.toInt())
        buffer.putInt(timestamp.toInt()).putInt(packets).putInt(octets)
        buffer.flip()
        send(buffer)
    }

    private class Frame(val id: Long, val timestamp: Int, val key: Boolean, val data: ByteArray) {
        val last = (data.size - 1) / PAYLOAD
        val retries = ByteArray(last + 1)
        var sent = 0L
    }

    private fun packet(frame: Frame, part: Int) {
        val start = part * PAYLOAD
        val count = minOf(PAYLOAD, frame.data.size - start)
        val marker = if (part == frame.last) 128 else 0
        buffer.clear()
        buffer.put(0x80.toByte())
        buffer.put((stream.payload or marker).toByte())
        buffer.putShort(sequence++.toShort())
        buffer.putInt(frame.timestamp)
        buffer.putInt(stream.ssrc)
        buffer.put((if (frame.key) 0xc0 else 0x40).toByte())
        buffer.put(frame.id.toByte())
        buffer.putShort(part.toShort())
        buffer.putShort(frame.last.toShort())
        buffer.put((if (frame.key) frame.id else frame.id - 1).toByte())
        buffer.put(frame.data, start, count)
        buffer.flip()
        send(buffer)
        packets++
        octets += count
    }

    /** Only progress or a repeat of the latest sent frame keeps the video session alive. */
    fun feedback(input: ByteBuffer): Boolean {
        var live = false
        while (input.remaining() >= 4) {
            val version = input.get().toInt() and 255
            val type = input.get().toInt() and 255
            val length = (input.short.toInt() and 65535) * 4
            if (version shr 6 != 2 || length > input.remaining()) return false
            val next = input.position() + length
            if (type == 206 && length >= 8 && input.int == receiver && input.int == stream.ssrc) {
                if (version == 0x81) needsSync = true
                if (version == 0x8f && length >= 16 && input.int == 0x43415354) {
                    val checkpoint = input.get().toInt() and 255
                    val count = input.get().toInt() and 255
                    input.short // Current playout delay.
                    if (count * 4 > next - input.position()) return false
                    live = acknowledge(checkpoint, count, input) || live
                }
            }
            input.position(next)
        }
        return live
    }

    private fun acknowledge(checkpoint: Int, count: Int, input: ByteBuffer): Boolean {
        // Only the low byte of the frame ID is on the wire. Reject future or stale checkpoints.
        val latest = nextId - 1
        val id = latest - ((latest - checkpoint) and 255L)
        if (id < maxOf(acknowledged, latest - WINDOW)) return false
        val live = id > acknowledged || id == latest && receiving
        acknowledged = id
        while (pending.isNotEmpty() && pending.first().id <= id) confirmed(clock() - discardFirst().sent)
        var budget = 64
        repeat(count) {
            val requested = input.get().toInt() and 255
            val part = input.short.toInt() and 65535
            val bits = input.get().toInt() and 255
            val frame = pending.firstOrNull { (it.id.toInt() and 255) == requested }
            if (frame != null && budget > 0) {
                val parts = if (part == 65535) 0..frame.last else part..minOf(frame.last, part + 8)
                for (index in parts) {
                    if (part != 65535 && index > part && bits and (1 shl (index - part - 1)) == 0) continue
                    if (frame.retries[index] >= 3) continue
                    frame.retries[index]++
                    packet(frame, index)
                    if (--budget == 0) break
                }
            }
        }
        return live
    }

    private fun discardFirst() = pending.removeFirst().also { retained -= it.data.size }

    private companion object {
        const val PAUSE_AT = 100
        const val WINDOW = 120 // Less than half of the 256 wire IDs.
        const val RETRY_NS = 500_000_000L
        const val PAYLOAD = 1181 // 1200-byte datagrams including the 19-byte Cast RTP header.
    }
}
