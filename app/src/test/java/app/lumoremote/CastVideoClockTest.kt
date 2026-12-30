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
        assertFalse(clock.stalled(origin + 7_144_000_000L))
        assertTrue(clock.stalled(origin + 7_145_000_000L))
    }

    private fun ns(ms: Long) = origin + ms * 1_000_000L

    @Test
    fun aLateFinalPictureAndTenLateRepeatsGetOneRedrawThenCanStayStill() {
        assertNotNull(picture(0, 10, true))
        for (index in 0L..10L) {
            val capture = 100 + index * 107
            // A short burst of stale references cannot recover without an independent frame.
            assertNull(picture(capture, capture + 130))
        }
        assertFalse(clock.redraw(ns(1799)))
        assertTrue(clock.redraw(ns(1800)))
        clock.starting(ns(1810))
        assertFalse(clock.redraw(ns(1850)))
        assertNotNull(picture(1900, 2030, true))
        assertFalse(clock.redraw(ns(20_000)))
        assertFalse(clock.stalled(ns(20_000)))
    }

    @Test
    fun firstKeyAfterASwitchCanBeLateWithoutLeavingAStillPageFrozen() {
        assertEquals(0L, picture(0, 20, true))
        clock.starting(ns(9000))
        assertNull(picture(9010, 9140, true))
        assertFalse(clock.redraw(ns(9639)))
        assertTrue(clock.redraw(ns(9640)))
        clock.starting(ns(9660))
        assertEquals(9700L * 90, picture(9700, 9720, true))
        assertFalse(clock.needsKeyFrame)
        assertFalse(clock.stalled(ns(20_000)))
    }

    @Test
    fun anUnansweredRedrawCannotRestartOrPostponeTheSevenSecondDeadline() {
        clock.starting(origin)
        assertTrue(clock.redraw(ns(500)))
        clock.starting(ns(510))
        assertFalse(clock.redraw(ns(1500)))
        assertFalse(clock.stalled(ns(6999)))
        assertTrue(clock.stalled(ns(7000)))
    }

    @Test
    fun advancingPicturesPreventAFalseTimeoutEvenWhileWaitingForAKey() {
        clock.starting(origin)
        for (capture in 0L..9000L step 100L) {
            assertNull(picture(capture, capture + 140))
            assertFalse(clock.stalled(ns(capture + 150)))
        }
        assertTrue(clock.stalled(ns(16_140)))
    }

    @Test
    fun aSteadyOneHundredFortyMillisecondDelayPreservesCaptureTime() {
        sustainedDelay(140, 0)
    }

    @Test
    fun aSteadyThreeHundredMillisecondDelayCompensatesOnlyTheCommonPart() {
        sustainedDelay(300, 125)
        assertNull(picture(10_100, 10_850, true))
        assertEquals(10_900L * 90, picture(10_900, 10_920, true))
        assertNull(picture(11_000, 11_140))
    }

    private fun sustainedDelay(delayMs: Long, correctionMs: Long) {
        clock.starting(origin)
        var sent = 0
        for (i in 0L..150L) {
            val capture = i * 1000 / 15
            val time = picture(capture, capture + delayMs, i % 15 == 0L)
            if (time != null) {
                assertEquals((capture + correctionMs) * 90, time)
                sent++
            }
            if (capture >= 4000) assertNotNull(time)
            assertFalse(clock.stalled(ns(capture + delayMs)))
        }
        assertTrue(sent >= 90)
    }

    @Test
    fun drainingOldPicturesAllAtOnceCannotTrainTheClock() {
        for (capture in 0L..1800L step 20L) assertNull(picture(capture, 2200, true))
        assertEquals(2210L * 90, picture(2210, 2220, true))
    }
}
