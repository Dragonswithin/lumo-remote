/**
 * Checks InputTracker's restart detection with a fake clock: when a reading learns the TV's input,
 * when it returns the TV after a restart, and how long gaps, lost contact and choices made by other
 * phones or remotes stop a return. Pure in-memory state; no device, scheduler or storage is used.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class InputTrackerTest {
    private val tracker = InputTracker()
    private var now = 0L

    private fun read(reading: TvReading, after: Long = InputTracker.WATCH_MS): InputStep {
        now += after
        return tracker.read(now, reading)
    }

    private fun on(input: String?, after: Long = InputTracker.WATCH_MS) = read(TvReading.On(input), after)

    private fun watchedThenOff() {
        assertEquals(InputStep.Remember("hdmi2"), on("hdmi2"))
        assertEquals(InputStep.Wait, read(TvReading.Off))
    }

    @Test
    fun learnsEachInputSeenWhileTheTvStaysOn() {
        assertEquals(InputStep.Remember("hdmi2"), on("hdmi2"))
        assertEquals(InputStep.Wait, on("hdmi2"))
        assertEquals(InputStep.Remember("cast"), on("cast"))
        assertEquals(InputStep.Wait, on(null))
        assertEquals(InputStep.Remember("hdmi3"), on("hdmi3"))
        assertEquals(InputTracker.STEADY_MS, tracker.delay)
    }

    @Test
    fun aSeenPowerOnReturnsUntilTheTvLeavesItsStartingInput() {
        watchedThenOff()
        assertEquals(InputTracker.WATCH_MS, tracker.delay)
        assertEquals(InputStep.Return("hdmi1"), on("hdmi1"))
        assertTrue(tracker.settling)
        assertEquals(InputStep.Return("hdmi1"), on("hdmi1"))
        assertEquals(InputStep.Remember("hdmi2"), on("hdmi2"))
        assertFalse(tracker.settling)
    }

    @Test
    fun aChoiceFromAnotherPhoneOrRemoteAfterStartupStandsAndIsLearned() {
        watchedThenOff()
        assertEquals(InputStep.Return("hdmi1"), on("hdmi1"))
        assertEquals(InputStep.Remember("hdmi3"), on("hdmi3"))
        assertEquals(InputStep.Wait, on("hdmi3"))
    }

    @Test
    fun anUnchangedStartingInputAfterSettlingKeepsTheSavedInput() {
        watchedThenOff()
        assertEquals(InputStep.Return("hdmi1"), on("hdmi1"))
        assertEquals(InputStep.Wait, on("hdmi1", InputTracker.SETTLE_MS))
        assertFalse(tracker.settling)
        assertEquals(InputStep.Wait, on("hdmi1"))
        assertEquals(InputStep.Remember("hdmi2"), on("hdmi2"))
    }

    @Test
    fun aBriefRestartReturnsButALongAbsenceOnlyLearns() {
        assertEquals(InputStep.Remember("hdmi2"), on("hdmi2"))
        read(TvReading.Unreachable)
        read(TvReading.Unreachable, 30_000)
        assertEquals(InputStep.Return("hdmi1"), on("hdmi1", 30_000))

        on("hdmi2", InputTracker.SETTLE_MS)
        read(TvReading.Unreachable)
        repeat(12) { read(TvReading.Unreachable, 30_000) }
        assertEquals(InputStep.Remember("hdmi1"), on("hdmi1", 30_000))
    }

    @Test
    fun turningOffAfterALongAbsenceWhileOnDisarmsTheNextPowerOn() {
        assertEquals(InputStep.Remember("hdmi2"), on("hdmi2"))
        read(TvReading.Unreachable)
        repeat(12) { read(TvReading.Unreachable, 30_000) }
        read(TvReading.Off, 30_000)
        assertEquals(InputStep.Remember("hdmi1"), on("hdmi1"))
    }

    @Test
    fun theFirstReadingAfterStartingOrAGapNeverReturns() {
        assertEquals(InputStep.Wait, read(TvReading.Off))
        assertEquals(InputStep.Remember("hdmi1"), on("hdmi1"))

        read(TvReading.Off)
        assertEquals(InputStep.Remember("hdmi3"), on("hdmi3", InputTracker.GAP_MS + 1))
    }

    @Test
    fun standbySeenAcrossAGapStillReturnsAfterAFreshOffReading() {
        watchedThenOff()
        assertEquals(InputStep.Wait, read(TvReading.Off, InputTracker.GAP_MS + 1))
        assertEquals(InputStep.Return("hdmi1"), on("hdmi1"))
    }

    @Test
    fun aGapAfterSeeingTheTvOnDisarmsUntilItIsSeenOnAgain() {
        assertEquals(InputStep.Remember("hdmi2"), on("hdmi2"))
        read(TvReading.Off, InputTracker.GAP_MS + 1)
        assertEquals(InputStep.Remember("hdmi1"), on("hdmi1"))
        read(TvReading.Off)
        assertEquals(InputStep.Return("cast"), on("cast"))
    }
}
