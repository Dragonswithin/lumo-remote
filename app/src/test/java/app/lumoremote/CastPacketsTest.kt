/**
 * Checks encrypted RTP transport and RTCP feedback with local byte arrays on the JVM test
 * thread. No sockets, device access or persistence. Incorrect packets fail JUnit assertions.
 */
package app.lumoremote

import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test

class CastPacketsTest {
    private val stream = CastStream()
    private val sent = mutableListOf<ByteArray>()
    private val receiver = 412
    private var now = 0L
    private val waits = mutableListOf<Long>()
    private val packets = CastPackets(stream, receiver, { now }, waits::add) { packet ->
        sent.add(ByteArray(packet.remaining()).also { packet.get(it) })
    }

    @Test
    fun noInitialConfirmationIsDistinctFromLaterLossAndEncoderStartupFailure() {
        assertEquals(R.string.cast_encode_failed, castMediaTimeout(false, false, false))
        assertEquals(R.string.cast_blocked, castMediaTimeout(true, false, false))
        assertEquals(R.string.cast_lost, castMediaTimeout(true, false, true))
        assertEquals(R.string.cast_lost, castMediaTimeout(false, true, false))
        assertEquals(R.string.cast_lost, castMediaTimeout(true, true, true))
    }

    @Test
    fun encryptedFramesHaveCorrectIdsReferencesTimestampsAndMarker() {
        val frame = ByteArray(3015) { it.toByte() }
        packets.frame(frame, true, 90000)
        assertEquals(3, sent.size)
        var encrypted = byteArrayOf()
        sent.forEachIndexed { index, data ->
            val header = ByteBuffer.wrap(data)
            assertTrue(data.size <= 1200)
            assertEquals(128, header.get().toInt() and 255)
            assertEquals(if (index == 2) 229 else 101, header.get().toInt() and 255)
            assertEquals(90000, header.getInt(4))
            assertEquals(stream.ssrc, header.getInt(8))
            assertEquals(192, header[12].toInt() and 255)
            assertEquals(0, header[13].toInt())
            assertEquals(index, header.getShort(14).toInt())
            assertEquals(2, header.getShort(16).toInt())
            assertEquals(0, header[18].toInt())
            encrypted += data.copyOfRange(19, data.size)
        }
        assertFalse(frame.contentEquals(encrypted))
        assertArrayEquals(frame, decrypt(encrypted, 0))
        packets.frame(frame, false, 93000)
        val second = sent[3]
        assertEquals(64, second[12].toInt())
        assertEquals(1, second[13].toInt())
        assertEquals(0, second[18].toInt())
        assertFalse(second.copyOfRange(19, second.size).contentEquals(sent[0].copyOfRange(19, second.size)))
        val next = sent.drop(3).fold(byteArrayOf()) { all, packet -> all + packet.drop(19) }
        assertArrayEquals(frame, decrypt(next, 1))
    }

    @Test
    fun scopedFeedbackRetransmitsOnlyUnacknowledgedPackets() {
        packets.frame(byteArrayOf(1), true, 0)
        packets.frame(ByteArray(3200), false, 3000)
        assertFalse(packets.receiving)
        assertFalse(packets.feedback(report(0, 1, 1, 1, receiver + 1)))
        assertFalse(packets.feedback(report(4, 1, 1, 1)))
        assertEquals(4, sent.size)
        assertTrue(packets.feedback(report(0, 1, 1, 1)))
        assertTrue(packets.receiving)
        assertEquals(6, sent.size)
        assertArrayEquals(sent[2].drop(4).toByteArray(), sent[4].drop(4).toByteArray())
        assertArrayEquals(sent[3].drop(4).toByteArray(), sent[5].drop(4).toByteArray())
        assertTrue(packets.feedback(report(1, 1, 1, 1)))
        assertFalse(packets.feedback(report(0, 1, 1, 1)))
        assertEquals(6, sent.size)
    }

    @Test
    fun packetLossAndWrappingFrameNumbersAreBounded() {
        repeat(270) {
            packets.frame(byteArrayOf(3), it % 20 == 0, it * 3000L)
            assertTrue(packets.feedback(report(it, it, 0, 0)))
        }
        val loss = ByteBuffer.allocate(12).putInt(0x81ce0002.toInt()).putInt(receiver).putInt(stream.ssrc)
        packets.feedback(loss.apply { flip() })
        assertTrue(packets.needsKeyFrame)
        packets.frame(byteArrayOf(1), true, 999999)
        assertFalse(packets.needsKeyFrame)
        repeat(50) { packets.feedback(report(269, 270, 65535, 0)) }
        assertEquals(274, sent.size)
        assertThrows(IllegalArgumentException::class.java) { packets.frame(byteArrayOf(3), false, 999999) }
    }

    @Test
    fun everyConfirmedFrameTellsHowLongItWaited() {
        for (i in 0..3) {
            now = i * 10L
            packets.frame(byteArrayOf(1), i == 0, i * 3000L)
        }
        assertEquals(0L, packets.oldest)
        now = 45
        packets.feedback(report(1, 2, 0, 0, receiver + 1))
        packets.feedback(report(4, 4, 0, 0))
        assertTrue(waits.isEmpty())
        packets.feedback(report(1, 2, 0, 0))
        assertEquals(listOf(45L, 35L), waits)
        assertEquals(20L, packets.oldest)
        packets.feedback(report(1, 2, 0, 0))
        now = 50
        packets.feedback(report(3, 3, 0, 0))
        assertEquals(listOf(45L, 35L, 30L, 20L), waits)
        assertNull(packets.oldest)
    }

    @Test
    fun aLateReceiverCanStartFromAPacedKeyFrame() {
        repeat(100) { sendVideo(it, key = it == 0) }
        assertFalse(packets.receiving)
        assertFalse(packets.accepts(false))
        assertFalse(packets.feedback(report(-1, 0, 0, 0)))
        now = 499_999_999L
        assertFalse(packets.needsKeyFrame)
        assertFalse(packets.accepts(true))
        now++
        assertTrue(packets.needsKeyFrame)
        assertFalse(packets.accepts(false))
        sendVideo(100, key = true)
        assertFalse(packets.needsKeyFrame)
        assertTrue(packets.feedback(report(100, 0, 0, 0)))
        assertTrue(packets.receiving)
        sendVideo(101)
    }

    @Test
    fun duplicateReportsKeepAStillPageAliveButCannotHideAStallOrPreventRepair() {
        sendVideo(0, key = true)
        assertTrue(packets.feedback(report(0, 0, 0, 0)))
        now += 8_000_000_000L
        assertTrue(packets.feedback(report(0, 0, 0, 0)))
        assertEquals(listOf(0L), waits)
        sendVideo(1)
        assertFalse(packets.feedback(report(0, 1, 0, 0)))
        assertEquals(3, sent.size)
        assertTrue(packets.feedback(report(1, 0, 0, 0)))
        assertEquals(listOf(0L, 0L), waits)
    }

    @Test
    fun stalledFeedbackCannotExhaustTheFrameIdWindowAcrossWrap() {
        repeat(250) {
            sendVideo(it, key = it == 0)
            assertTrue(packets.feedback(report(it, 0, 0, 0)))
        }
        repeat(100) {
            sendVideo(250 + it)
            assertFalse(packets.feedback(report(249, 249, 0, 0)))
        }
        // A hundred pictures are outstanding, even though the receiver has kept replying.
        repeat(20) {
            assertFalse(packets.accepts(false))
            assertFalse(packets.accepts(true))
            now += 500_000_000L
            sendVideo(350 + it, key = true)
        }
        now += 500_000_000L
        assertFalse(packets.needsKeyFrame)
        assertFalse(packets.accepts(true))
        assertFalse(packets.feedback(report(369, 0, 0, 0, receiver + 1)))
        assertFalse(packets.feedback(report(370, 0, 0, 0)))
        assertTrue(packets.feedback(report(250, 0, 0, 0)))
        assertFalse("still 119 frames behind", packets.accepts(false))
        assertTrue(packets.feedback(report(369, 0, 0, 0)))
        assertFalse(packets.accepts(false))
        assertTrue(packets.needsKeyFrame)
        sendVideo(370, key = true)
        sendVideo(371)
        assertFalse(packets.feedback(report(368, 0, 0, 0)))
        assertTrue(packets.feedback(report(371, 0, 0, 0)))
    }

    private fun sendVideo(id: Int, key: Boolean = false) {
        assertTrue("send frame $id", packets.accepts(key))
        packets.frame(byteArrayOf(1), key, id * 3000L)
        assertEquals(id.toByte(), sent.last()[13])
    }

    @Test
    fun reportsPairNtpAndRtpAndMalformedPacketsAreIgnored() {
        packets.report(1500L, 135000L)
        val report = ByteBuffer.wrap(sent.single())
        assertEquals(28, report.remaining())
        assertEquals(0x80c80006.toInt(), report.int)
        assertEquals(stream.ssrc, report.int)
        assertEquals(2_208_988_801L, report.int.toLong() and 0xffffffffL)
        assertEquals(Int.MIN_VALUE, report.int)
        assertEquals(135000, report.int)
        val message = report(0, 0, 0, 0).array()
        for (size in 0 until message.size) assertFalse(packets.feedback(ByteBuffer.wrap(message.copyOf(size))))
        assertFalse(packets.receiving)
    }

    private fun decrypt(data: ByteArray, frame: Int): ByteArray {
        val nonce = ByteBuffer.allocate(16).putInt(8, frame).array()
        for (i in nonce.indices) nonce[i] = (nonce[i].toInt() xor stream.mask[i].toInt()).toByte()
        return Cipher.getInstance("AES/CTR/NoPadding").apply {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(stream.key, "AES"), IvParameterSpec(nonce))
        }.doFinal(data)
    }

    private fun report(id: Int, lost: Int, packet: Int, mask: Int, source: Int = receiver): ByteBuffer =
        ByteBuffer.allocate(24).putInt(0x8fce0005.toInt()).putInt(source).putInt(stream.ssrc)
            .putInt(0x43415354).put(id.toByte()).put(1).putShort(250)
            .put(lost.toByte()).putShort(packet.toShort()).put(mask.toByte()).apply { flip() }
}
