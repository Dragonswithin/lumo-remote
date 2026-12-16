/**
 * Exercises the bounded in-memory audio handoff with deterministic worker ordering on the JVM.
 * No capture, networking or storage. JUnit reports leaks across pages and queue regressions.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class CastAudioTest {
    private val stream = CastAudio()
    private val silence = byteArrayOf(0xf8.toByte(), 0xff.toByte(), 0xfe.toByte())

    private fun primeSmallBurst() {
        repeat(2) { assertArrayEquals(silence, stream.next()) }
    }

    @Test
    fun silenceBeforeThePageAfterStopAndOnUnderrun() {
        assertArrayEquals(silence, stream.next())
        val first = stream.begin()
        assertTrue(first.active())
        assertArrayEquals(silence, stream.next())
        first.write(byteArrayOf(1))
        first.write(byteArrayOf(2))
        primeSmallBurst()
        assertArrayEquals(byteArrayOf(1), stream.next())
        stream.stop()
        assertFalse(first.active())
        first.write(byteArrayOf(3))
        assertArrayEquals(silence, stream.next())
        val second = stream.begin()
        first.write(byteArrayOf(4))
        second.write(byteArrayOf(5))
        primeSmallBurst()
        assertArrayEquals(byteArrayOf(5), stream.next())
        assertArrayEquals(silence, stream.next())
    }

    @Test
    fun acceptsWebViewStartupBurstWithoutDroppingAudio() {
        val source = stream.begin()
        val burst = List(13) { n -> ByteArray(PCM_BYTES) { n.toByte() } }
        burst.forEach(source::submit)
        for (frame in burst) {
            assertArrayEquals(frame, source.input())
            source.write(byteArrayOf(frame.first()))
        }
        for (frame in burst) assertArrayEquals(byteArrayOf(frame.first()), stream.next())
        assertArrayEquals(silence, stream.next())
    }

    @Test
    fun slowSenderOnlyGetsTheMostRecentPacketsInOrder() {
        val source = stream.begin()
        repeat(21) { source.write(byteArrayOf(it.toByte())) }
        for (expected in 5..20) assertArrayEquals(byteArrayOf(expected.toByte()), stream.next())
        assertArrayEquals(silence, stream.next())
    }

    @Test
    fun onlyCompleteStereoFramesReachTheEncoderAndBacklogIsBounded() {
        val source = stream.begin()
        assertEquals(3840, PCM_BYTES)
        repeat(19) { frame -> source.submit(ByteArray(PCM_BYTES) { frame.toByte() }) }
        for (size in listOf(0, 1, PCM_BYTES - 1, PCM_BYTES + 1, 2 * PCM_BYTES)) source.submit(ByteArray(size))
        for (frame in 3..18) assertArrayEquals(ByteArray(PCM_BYTES) { frame.toByte() }, source.input())
        assertNull(source.input())
    }

    @Test
    fun replacingAWindowInvalidatesItsAudioAndLateCloseCannotSilenceTheNewOne() {
        val stale = stream.begin()
        val pcm = ByteArray(PCM_BYTES) { 7 }
        stale.submit(pcm)
        stale.write(byteArrayOf(4))
        val current = stream.begin()
        assertNull(stale.input())
        assertFalse(stale.close())
        stale.submit(pcm)
        stale.write(byteArrayOf(5))
        assertArrayEquals(silence, stream.next())
        current.submit(pcm)
        assertArrayEquals(pcm, current.input())
        current.write(byteArrayOf(6))
        primeSmallBurst()
        assertArrayEquals(byteArrayOf(6), stream.next())
        assertTrue(current.close())
        current.write(byteArrayOf(8))
        assertArrayEquals(silence, stream.next())
    }
}
