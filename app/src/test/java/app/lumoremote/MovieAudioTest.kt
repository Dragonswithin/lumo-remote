/**
 * Verifies player time, resampling and gain on the test thread with generated PCM. No playback,
 * network, storage or waiting. JUnit detects drift, channel swaps and stale player readings.
 */
package app.lumoremote

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class MovieAudioTest {
    @Test
    fun longMoviesUseIntegerMillisecondsAndOldReadingsExpire() {
        val now = 1_000_000L
        val clock = checkNotNull(MovieClock.read("[5434123,500]", now))
        assertEquals(5_434_123_000L, clock.timeUs)
        assertEquals(500, clock.level)
        assertEquals(5_434_223_000L, clock.currentUs(now + 100_000_000L))
        assertNull(clock.currentUs(now - 1))
        assertNull(clock.currentUs(now + 401_000_000L))
        assertEquals(0L, checkNotNull(MovieClock.read("[0,1]", now)).timeUs)
    }

    @Test
    fun pausedMissingInvalidAndMutedPlayersDoNotYieldAClock() {
        for (value in listOf(
            null, "null", "false", "[]", "[-1,30]", "[999999999,500]", "[1,0]", "[2,1001]", "[4,1,1]",
            "[56.2,500]", "[1e6,500]", "[1,400]trailing", "[1,https://example.invalid/]",
        )) assertNull(MovieClock.read(value, 0))
    }

    @Test
    fun stereoResamplingAcrossCodecBoundariesKeepsTwentyMillisecondFrames() {
        val samples = MoviePcm(44_100, 2)
        val start = 5_434_123_000L
        var sent = 0
        var remaining = 44_101
        while (remaining > 0) {
            val count = minOf(1024, remaining)
            val pcm = ByteBuffer.allocate(count * 4).order(ByteOrder.LITTLE_ENDIAN)
            repeat(count) { pcm.putShort(18000).putShort(-24000) }
            pcm.flip()
            val time = start + (44_101 - remaining) * 1_000_000L / 44_100
            assertTrue(samples.convert(pcm, time) { data, timestamp ->
                assertEquals(start + 20_000L * sent++, timestamp)
                assertEquals(PCM_BYTES, data.size)
                adjustMovieLevel(data, 500)
                val stereo = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
                while (stereo.hasRemaining()) {
                    assertEquals(9000, stereo.short.toInt())
                    assertEquals(-12000, stereo.short.toInt())
                }
                true
            })
            remaining -= count
        }
        assertEquals(50, sent)
    }

    @Test
    fun monoInterpolatesIntoBothChannelsAndStopsWhenThePlayerChanges() {
        val samples = MoviePcm(24_000, 1)
        val pcm = ByteBuffer.allocate(2000).order(ByteOrder.LITTLE_ENDIAN)
        repeat(1000) { pcm.putShort((it * 10).toShort()) }
        pcm.flip()
        var sent = 0
        assertFalse(samples.convert(pcm, 0) { data, _ ->
            sent++
            val stereo = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
            repeat(960) { i ->
                assertEquals(5 * i, stereo.short.toInt())
                assertEquals(5 * i, stereo.short.toInt())
            }
            false
        })
        assertEquals(1, sent)
    }

    @Test
    fun unsupportedAudioAndDiscontinuitiesAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { MoviePcm(0, 2) }
        assertThrows(IllegalArgumentException::class.java) { MoviePcm(48_000, 6) }
        val samples = MoviePcm(48_000, 2)
        assertThrows(IllegalArgumentException::class.java) {
            samples.convert(ByteBuffer.allocate(3), 0) { _, _ -> true }
        }
        assertTrue(samples.convert(ByteBuffer.allocate(32), 0) { _, _ -> true })
        assertFalse(samples.convert(ByteBuffer.allocate(32), 500_000) { _, _ -> true })
        val pcm = byteArrayOf(-1, 127, 0, -128)
        adjustMovieLevel(pcm, 0)
        assertArrayEquals(ByteArray(4), pcm)
        assertThrows(IllegalArgumentException::class.java) { adjustMovieLevel(pcm, -1) }
    }
}
