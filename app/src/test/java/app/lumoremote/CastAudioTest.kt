/**
 * Exercises the bounded in-memory audio handoff with deterministic worker ordering on the JVM.
 * No capture, networking or storage. JUnit reports leaks across grants and queue regressions.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class CastAudioTest {
    private val stream = CastAudio()
    private val silence = byteArrayOf(0xf8.toByte(), 0xff.toByte(), 0xfe.toByte())

    @Test
    fun silenceBeforeConsentAfterStopAndOnUnderrun() {
        assertArrayEquals(silence, stream.next())
        val first = stream.begin()
        assertTrue(first.active())
        assertArrayEquals(silence, stream.next())
        first.write(byteArrayOf(1))
        first.write(byteArrayOf(2))
        assertArrayEquals(byteArrayOf(1), stream.next())
        stream.stop()
        assertFalse(first.active())
        first.write(byteArrayOf(3))
        assertArrayEquals(silence, stream.next())
        val second = stream.begin()
        first.write(byteArrayOf(4))
        second.write(byteArrayOf(5))
        assertArrayEquals(byteArrayOf(5), stream.next())
        assertArrayEquals(silence, stream.next())
    }

    @Test
    fun slowSenderOnlyGetsMostRecentFourPacketsInOrder() {
        val source = stream.begin()
        repeat(9) { source.write(byteArrayOf(it.toByte())) }
        for (expected in 5..8) assertArrayEquals(byteArrayOf(expected.toByte()), stream.next())
        assertArrayEquals(silence, stream.next())
    }
}
