/**
 * Exercises capture, codec and sender ordering on a manual monotonic clock on the JVM.
 * No device access or persistence. JUnit reports leaks across sources and timing regressions.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class CastAudioTest {
    private val start = 123_000_000_000L
    private var now = start
    private val stream = CastAudio { now }
    private val silence = byteArrayOf(0xf8.toByte(), 0xff.toByte(), 0xfe.toByte())
    private val pcm = ByteArray(PCM_BYTES)
    private val packets = mutableListOf<Pair<Int, Long>>()

    private fun drain(ms: Long) {
        now = start + ms * 1_000_000
        stream.drain(start, now) { data, pts ->
            val value = if (data.contentEquals(silence)) -1 else data.single().toInt()
            packets += value to pts
        }
    }

    private fun CastAudio.Source.Track.encode(value: Int, blockStartMs: Long) {
        queued(start + blockStartMs * 1_000_000)
        write(byteArrayOf(value.toByte()))
    }

    @Test
    fun keepsTheCurrentIntervalOpenAndNeverBackdatesAcrossSentSilence() {
        drain(19)
        assertTrue(packets.isEmpty())
        drain(20)
        val track = stream.begin().track
        track.encode(1, 4)
        drain(25)
        drain(59)
        assertEquals(listOf(-1 to 0L, 1 to 960L), packets)
        drain(60)
        assertEquals(-1 to 1920L, packets.last())
    }

    @Test
    fun captureTimesSurviveCodecJitterAndMultipleOutstandingBlocks() {
        val page = stream.begin()
        val track = page.track
        for (ms in listOf(27L, 47L)) {
            now = start + ms * 1_000_000
            page.submit(pcm)
            val block = checkNotNull(track.input())
            assertSame(pcm, block.data)
            assertEquals(now - 20_000_000, block.startNs)
            track.queued(block.startNs)
        }
        track.write(byteArrayOf(1))
        track.write(byteArrayOf(2))
        drain(62)
        now = start + 67_000_000
        page.submit(pcm)
        track.queued(checkNotNull(track.input()).startNs)
        track.write(byteArrayOf(3))
        drain(75)
        assertEquals(listOf(1 to 336L, 2 to 1296L, 3 to 2256L), packets)
    }

    @Test
    fun consecutiveBurstsStayOrderedAndDoNotPrependSilence() {
        val track = stream.begin().track
        repeat(4) { burst ->
            repeat(3) { track.encode(3 * burst + it, 60L * burst) }
            repeat(3) { drain(60L * burst + it * 20L) }
        }
        assertEquals(List(12) { it to it * 960L }, packets)
    }

    @Test
    fun acceptsWebViewStartupBurstWithoutDroppingAudioOrSendingAhead() {
        val source = stream.begin()
        now = start + 20_000_000
        val burst = List(13) { n -> ByteArray(PCM_BYTES) { n.toByte() } }
        burst.forEach(source::submit)
        for (frame in burst) {
            val block = checkNotNull(source.track.input())
            assertSame(frame, block.data)
            source.track.queued(block.startNs)
            source.track.write(byteArrayOf(frame.first()))
        }
        drain(20)
        assertEquals(2, packets.size)
        repeat(11) { drain(40L + it * 20) }
        assertEquals(List(13) { it to it * 960L }, packets)
    }

    @Test
    fun stalledMediaWorkerSkipsStaleAudioAndBoundsSilenceCatchup() {
        val track = stream.begin().track
        repeat(10) { track.encode(it, it * 20L) }
        drain(140)
        assertEquals((4..7).map { it to it * 960L }, packets)
        packets.clear()
        drain(2000)
        assertEquals(listOf(-1 to 93120L, -1 to 94080L, -1 to 95040L), packets)
        track.encode(42, 2005)
        drain(2028)
        assertEquals(42 to 96240L, packets.last())
    }

    @Test
    fun slowSenderGetsOnlyRecentPacketsInOrder() {
        val track = stream.begin().track
        repeat(21) { track.encode(it, it * 20L) }
        drain(100)
        assertEquals(listOf(5 to 4800L), packets)
        repeat(15) { drain(120L + it * 20) }
        assertEquals((5..20).map { it to it * 960L }, packets)
    }

    @Test
    fun onlyCompleteStereoFramesReachTheEncoderAndBacklogIsBounded() {
        val source = stream.begin()
        assertEquals(3840, PCM_BYTES)
        repeat(19) { frame -> source.submit(ByteArray(PCM_BYTES) { frame.toByte() }) }
        for (size in listOf(0, 1, PCM_BYTES - 1, PCM_BYTES + 1, 2 * PCM_BYTES)) source.submit(ByteArray(size))
        for (frame in 3..18) assertArrayEquals(ByteArray(PCM_BYTES) { frame.toByte() }, source.track.input()?.data)
        assertNull(source.track.input())
    }

    @Test
    fun aMovieTakesOverExclusivelyWithItsOwnClockAndCodecQueue() {
        val source = stream.begin()
        val page = source.track
        page.encode(1, 0)
        val movie = source.selectMovie(true)
        assertFalse(page.active())
        assertSame(movie, source.selectMovie(true))
        now = start + 32_000_000
        source.submit(ByteArray(PCM_BYTES))
        movie.submit(pcm)
        val block = checkNotNull(movie.input())
        assertSame(pcm, block.data)
        assertEquals(start + 12_000_000, block.startNs)
        assertNull(movie.input())
        movie.queued(block.startNs)
        movie.write(byteArrayOf(2))
        drain(39)
        assertEquals(listOf(2 to 576L), packets)
        movie.queued(now)
        val next = source.selectMovie(false)
        movie.write(byteArrayOf(3))
        page.write(byteArrayOf(4))
        drain(52)
        assertEquals(-1 to 1536L, packets.last())
        source.submit(pcm)
        assertSame(pcm, next.input()?.data)
        assertTrue(source.close())
        assertFalse(next.active())
    }

    @Test
    fun replacingOrStoppingAWindowInvalidatesItsAudio() {
        val stale = stream.begin()
        stale.submit(pcm)
        stale.track.encode(4, 0)
        val current = stream.begin()
        assertNull(stale.track.input())
        assertFalse(stale.close())
        stale.submit(pcm)
        stale.track.write(byteArrayOf(5))
        drain(20)
        current.track.encode(6, 20)
        drain(25)
        current.track.encode(7, 40)
        stream.stop()
        assertFalse(current.active())
        current.track.write(byteArrayOf(8))
        drain(60)
        assertEquals(listOf(-1 to 0L, 6 to 960L, -1 to 1920L), packets)
    }

    @Test(expected = IllegalStateException::class)
    fun anEncoderThatKeepsAcceptingWithoutOutputCannotGrowTheTimestampQueue() {
        val track = stream.begin().track
        repeat(17) { track.queued(start + it * 20_000_000L) }
    }
}
