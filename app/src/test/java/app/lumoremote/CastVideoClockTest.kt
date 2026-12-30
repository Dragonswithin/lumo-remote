/**
 * Checks video capture time, key frame recovery and timeout with a manual clock on the JVM.
 * No threads, codec or storage. Assertions expose lost timestamps and undecodable frames.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class CastVideoClockTest {
    private val origin = 765_432_100_000L
    private val clock = CastVideoClock(origin)

    private fun picture(captureMs: Long, exitMs: Long, key: Boolean = false) =
        clock.timestamp(origin / 1000 + captureMs * 1000, origin + exitMs * 1_000_000, key)

    @Test
    fun startupAndReplacementLatencyDoNotMoveTheSharedClock() {
        assertEquals(0L, picture(0, 88, true))
        assertEquals(9000L, picture(100, 180, true))
        assertEquals(15300L, picture(170, 183))
        assertEquals(90000L, picture(1000, 1054, true))
        assertFalse(clock.needsKeyFrame)
    }

    @Test
    fun aPictureMustLeaveHalfThePlayoutDelayForTheNetworkAndDecoder() {
        assertEquals(0L, picture(0, CAST_DELAY / 2L, true))
        assertNull(picture(50, 51 + CAST_DELAY / 2L))
        assertTrue(clock.needsKeyFrame)
    }

    @Test
    fun latePicturesAndAllTheirDependentsAreDiscardedUntilAFreshKey() {
        assertEquals(0L, picture(0, 32, true))
        assertNull(picture(33, 828))
        assertNull(picture(400, 829, true))
        assertNull(picture(820, 830))
        assertTrue(clock.needsKeyFrame)
        assertEquals(81000L, picture(900, 915, true))
        assertFalse(clock.needsKeyFrame)
        assertFalse(clock.stalled(origin + 12_000_000_000L))
    }

    @Test
    fun aBadTimestampCannotSendAnOlderPictureOrResetTheRecoveryDeadline() {
        assertEquals(9000L, picture(100, 140, true))
        assertNull(picture(99, 145))
        assertNull(picture(100, 150, true))
        assertNull(picture(12000, 5900, true))
        assertNull(picture(6900, 7100, true))
        assertFalse(clock.stalled(origin + 7_144_000_000L))
        assertTrue(clock.stalled(origin + 7_145_000_000L))
    }
}
