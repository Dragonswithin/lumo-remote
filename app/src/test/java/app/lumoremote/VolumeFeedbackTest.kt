/**
 * Drives the on-screen and phone-panel estimates on the JVM with a manual timer. No workers,
 * network or storage. JUnit checks every visible step, late responses, rejection and readback.
 */
package app.lumoremote

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class VolumeFeedbackTest {
    private val waits = ArrayDeque<Pair<Long, Runnable>>()
    private val reads = ArrayDeque<VolumeReadback.Read>()
    private val levels = VolumeFeedback({ task, delay -> waits.addLast(delay to task) }, reads::addLast)
    private val display get() = levels.display

    private fun start(level: Int?, max: Int = 35, muted: Boolean = false) {
        levels.refresh()
        assertTrue(levels.receive(reads.removeFirst(), VolumeReading(level, max, muted)))
    }

    private fun advance(delay: Long = 250) {
        val (actual, timer) = waits.removeFirst()
        assertEquals(delay, actual)
        timer.run()
    }

    @Test
    fun aNewOutputStartsWithoutThePreviousMuteRangeOrLevelEvenWithALateReadAndKey() {
        val bar = VolumeReading(13, 35, true)
        val tv = VolumeReading(22, 100, false)
        for ((before, after) in listOf(bar to tv, tv to bar)) {
            start(before.level, before.maximum, before.muted)
            levels.refresh()
            val oldRead = reads.removeFirst()
            val oldKey = levels.press("down")
            levels.clear()
            assertEquals(VolumeDisplay(), display)
            val first = levels.press("up")
            assertEquals("+1", display.number)
            assertFalse(levels.receive(oldRead, before))
            oldKey(true)
            first(true)
            advance()
            assertTrue(levels.receive(reads.removeFirst(), after))
            assertEquals(VolumeDisplay(after), display)
            levels.clear()
        }
    }

    @Test
    fun tenFastTapsMoveBothTheNumberAndTheBarBeforeAnyCommandCompletes() {
        start(12)
        val steps = (1..10).map { tap ->
            val complete = levels.press("down")
            assertEquals((12 - tap).toString(), display.number)
            assertEquals(VolumeReading(12 - tap, 35, false), display.reading)
            levels.refresh()
            assertTrue(reads.isEmpty())
            complete
        }
        assertTrue(waits.isEmpty())
        steps.forEach { it(true) }
        assertEquals("2", display.number)
        assertEquals(1, waits.size)
        advance()
        assertTrue(levels.receive(reads.single(), VolumeReading(2, 35, false)))
        assertEquals("2", display.number)
        assertTrue(waits.isEmpty())
    }

    @Test
    fun interleavedRepliesAndDirectionChangesUseTheMostRecentTap() {
        start(10, max = 100)
        levels.refresh()
        val earlier = reads.removeFirst()
        val up = levels.press("up")
        assertEquals("11", display.number)
        up(true)
        val down = levels.press("down")
        advance()
        assertTrue(reads.isEmpty())
        assertEquals("10", display.number)
        val next = levels.press("down")
        assertFalse(levels.receive(earlier, VolumeReading(11, 100, false)))
        down(true)
        assertEquals("9", display.number)
        next(true)
        advance()
        // An external change wins once the current burst has actually settled.
        assertTrue(levels.receive(reads.single(), VolumeReading(7, 100, false)))
        assertEquals("7", display.number)
    }

    @Test
    fun eachStepClampsSeparatelyAndRejectedKeysDoNotEraseLaterTaps() {
        start(34)
        val first = levels.press("volume-up")
        val second = levels.press("volume-up")
        assertEquals("35", display.number)
        val third = levels.press("volume-down")
        assertEquals("34", display.number)
        first(false)
        assertEquals("34", display.number)
        second(false)
        assertEquals("33", display.number)
        third(true)
        advance()
        assertTrue(levels.receive(reads.removeFirst(), VolumeReading(0, 35, false)))
        levels.press("volume-down")(true)
        assertEquals("0", display.number)
        levels.press("volume-up")(true)
        assertEquals("1", display.number)
    }

    @Test
    fun pendingHardwareAndTouchStepsCanFinishOutOfOrderOrBeCanceled() {
        start(3)
        val first = levels.press("down")
        val second = levels.press("up")
        val third = levels.press("up")
        assertEquals("4", display.number)
        second(false)
        assertEquals("3", display.number)
        first(true)
        assertEquals("3", display.number)
        levels.clear()
        start(29)
        third(false)
        assertEquals("29", display.number)
        assertTrue(waits.isEmpty())
        assertTrue(reads.isEmpty())
    }

    @Test
    fun anUnchangedReplyAfterSuccessfulStepsGetsOneBoundedRecheck() {
        start(12)
        levels.press("down")(true)
        advance()
        assertFalse(levels.receive(reads.removeFirst(), VolumeReading(12, 35, false)))
        assertEquals("11", display.number)
        advance(750)
        assertTrue(levels.receive(reads.removeFirst(), VolumeReading(12, 35, false)))
        assertEquals("12", display.number)
        assertTrue(waits.isEmpty())
    }

    @Test
    fun aPartlyAppliedTenTapBurstKeepsItsTargetThroughOneRecheck() {
        start(12)
        val keys = List(10) { levels.press("down") }
        keys.forEach { it(true) }
        advance()
        assertFalse(levels.receive(reads.removeFirst(), VolumeReading(7, 35, false)))
        assertEquals("2", display.number)
        advance(750)
        assertTrue(levels.receive(reads.removeFirst(), VolumeReading(2, 35, false)))
        assertEquals("2", display.number)
        assertTrue(waits.isEmpty())
        // A later independent volume change must not be mistaken for the old burst.
        start(7)
        assertEquals("7", display.number)
    }

    @Test
    fun aDirectionChangeCanPassAnEarlierLevelTwiceButANewRangeTakesEffectImmediately() {
        start(10)
        val keys = listOf("up", "up", "up", "down", "down", "down").map(levels::press)
        keys.forEach { it(true) }
        advance()
        assertFalse(levels.receive(reads.removeFirst(), VolumeReading(12, 35, false)))
        assertEquals("10", display.number)
        advance(750)
        assertTrue(levels.receive(reads.removeFirst(), VolumeReading(11, 35, false)))
        assertEquals("11", display.number)
        levels.press("down")(true)
        advance()
        assertTrue(levels.receive(reads.removeFirst(), VolumeReading(11, 48, false)))
        assertEquals(48, display.reading?.maximum)
        assertTrue(waits.isEmpty())
    }

    @Test
    fun anExtraTapSupersedesTheLaggingReadAndNeverSchedulesASecondWrite() {
        start(12)
        levels.press("down")(true)
        advance()
        assertFalse(levels.receive(reads.removeFirst(), VolumeReading(12, 35, false)))
        val more = levels.press("down")
        advance(750)
        assertTrue(reads.isEmpty())
        assertEquals("10", display.number)
        more(true)
        advance()
        assertTrue(levels.receive(reads.single(), VolumeReading(10, 35, false)))
        assertEquals("10", display.number)
    }

    @Test
    fun missingBaselineShowsRelativeStepsAndMuteKeepsTheNumber() {
        val up = levels.press("up")
        assertEquals("+1", display.number)
        assertNull(display.reading)
        val next = levels.press("up")
        assertEquals("+2", display.number)
        next(false)
        assertEquals("+1", display.number)
        up(true)
        advance()
        assertTrue(levels.receive(reads.removeFirst(), VolumeReading(18, 35, true)))
        assertEquals("18", display.number)
        levels.press("mute")(true)
        assertEquals(VolumeReading(18, 35, true), display.reading)
        advance()
        assertTrue(levels.receive(reads.removeFirst(), VolumeReading(null, 35, false)))
        levels.press("down")(true)
        assertEquals("-1", display.number)
        assertNull(display.reading?.level)
        levels.clear()
        advance()
        assertNull(display.number)
        assertTrue(reads.isEmpty())
    }

    @Test
    fun aFailedWriteRollsBackAndALostReadNeverLeavesAnEstimateAsFact() {
        start(8)
        val done = levels.press("up")
        assertEquals("9", display.number)
        done(false)
        assertEquals("8", display.number)
        advance()
        assertTrue(levels.receive(reads.removeFirst(), VolumeReading(9, 35, false)))
        assertEquals("9", display.number)
        levels.press("up")(true)
        advance()
        assertFalse(levels.receive(reads.removeFirst(), null, IOException()))
        assertEquals("10", display.number)
        advance(750)
        assertTrue(levels.receive(reads.removeFirst(), null, IOException()))
        assertNull(display.number)
        assertNull(display.reading)
    }

    @Test
    fun aPartialFailureOnlyRollsBackTheOutputShownInTheMeter() {
        val warning = Guidance(R.string.issue_device_busy)
        val tvError = VolumeResult(warning, null)
        val barError = VolumeResult(null, warning)
        assertTrue(barError.meterDelivered(VolumeRoute()))
        assertFalse(tvError.meterDelivered(VolumeRoute()))
        for (output in listOf(VolumeOutput.SOUNDBAR, VolumeOutput.BOTH)) {
            val route = VolumeRoute(output, "speaker")
            assertTrue(tvError.meterDelivered(route))
            assertFalse(barError.meterDelivered(route))
        }
    }
}
