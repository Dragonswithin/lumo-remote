/**
 * Scripts dp positions and monotonic time on the JVM. Compares ordered pointer events,
 * including release on interrupted drags. No Android, timers, persistence or I/O.
 */
package app.lumoremote

import app.lumoremote.PointerEvent.Cancel
import app.lumoremote.PointerEvent.Down
import app.lumoremote.PointerEvent.Move
import app.lumoremote.PointerEvent.Up
import app.lumoremote.PointerEvent.Wheel
import org.junit.Assert.*
import org.junit.Test

class TouchpadGesturesTest {
    private val events = mutableListOf<PointerEvent>()
    private val pad = TouchpadGestures(5f, 500, 300) { events.add(it) }

    private fun tap() {
        pad.touch(0, 1, 20f, 20f)
        pad.touch(20, 1, 23f, 24f)
        pad.lift(50)
    }

    @Test
    fun ordinaryTapToleratesSmallMotionAndTwoQuickTapsAreTwoClicks() {
        tap()
        assertEquals(listOf(Down(1), Up(1)), events)
        assertNull(pad.holdAt)
        pad.touch(150, 1, 21f, 21f)
        pad.lift(200)
        assertEquals(listOf(Down(1), Up(1), Down(1), Up(1)), events)
    }

    @Test
    fun motionIsRelativeAndKeepsFractionalTravelWithoutSendingZeroOrClicking() {
        pad.touch(0, 1, 100f, 20f)
        pad.touch(20, 1, 90f, 20f)
        assertNull(pad.holdAt)
        pad.touch(30, 1, 90f, 20.03125f)
        pad.touch(40, 1, 90f, 20.125f)
        pad.touch(50, 1, 91f, 19.125f)
        pad.hold(510)
        pad.lift(600)
        assertEquals(listOf(Move(-40, 0), Move(0, 1), Move(8, -8)), events)
    }

    @Test
    fun stationaryHoldRightClicksOnceEvenIfTheTimerWasLate() {
        pad.touch(10, 1, 7f, 9f)
        assertEquals(510L, pad.holdAt)
        pad.hold(509)
        assertTrue(events.isEmpty())
        pad.hold(510)
        assertEquals(listOf(Down(2), Up(2)), events)
        assertNull(pad.holdAt)
        pad.hold(700)
        pad.touch(750, 1, 42f, 71f)
        pad.lift(800)
        pad.touch(900, 1, 7f, 9f)
        pad.lift(1400)
        assertEquals(listOf(Down(2), Up(2), Down(2), Up(2)), events)
    }

    @Test
    fun tapThenHoldStartsADragAndLiftingReleasesTheLeftButton() {
        tap()
        pad.touch(120, 1, 22f, 20f)
        pad.hold(620)
        assertEquals(listOf(Down(1), Up(1), Down(1)), events)
        pad.touch(650, 1, 25f, 19f)
        pad.lift(700)
        assertEquals(listOf(Down(1), Up(1), Down(1), Move(24, -8), Up(1)), events)
    }

    @Test
    fun aDistantOrLateSecondTouchCannotBeginADrag() {
        tap()
        pad.touch(100, 1, 80f, 20f)
        pad.touch(120, 1, 90f, 20f)
        pad.lift(150)
        assertEquals(listOf(Down(1), Up(1), Move(40, 0)), events)
        events.clear()
        tap()
        pad.touch(351, 1, 20f, 20f)
        pad.touch(360, 1, 30f, 20f)
        pad.lift(370)
        assertEquals(listOf(Down(1), Up(1), Move(40, 0)), events)
    }

    @Test
    fun systemCancelAndExtraFingerBothReleaseAnActiveDragWithoutClickingAgain() {
        for (system in listOf(true, false)) {
            events.clear()
            tap()
            pad.touch(100, 1, 20f, 20f)
            pad.touch(120, 1, 20f, 28f)
            assertFalse(pad.accessibleClick(1))
            if (system) pad.cancel()
            else {
                pad.touch(130, 2, 50f, 50f)
                pad.touch(140, 1, 10f, 10f)
            }
            pad.lift(650)
            pad.cancel()
            assertEquals(listOf(Down(1), Up(1), Down(1), Move(0, 24), Cancel), events)
        }
    }

    @Test
    fun twoFingersScrollFromTheirCenterWithoutJumpOrTapOnLift() {
        pad.touch(0, 1, 20f, 30f)
        pad.touch(30, 2, 60f, 80f)
        assertNull(pad.holdAt)
        pad.touch(50, 2, 20f, 40f)
        pad.touch(70, 2, 40f, 60f)
        pad.touch(100, 1, 70f, 80f)
        pad.touch(130, 1, 90f, 90f)
        pad.lift(150)
        assertEquals(listOf(Wheel(120, -120), Wheel(-60, 60)), events)
    }

    @Test
    fun thirdFingerCancelsScrollAndIgnoresRemainingContactsUntilAllLift() {
        pad.touch(0, 1, 10f, 20f)
        pad.touch(10, 2, 30f, 30f)
        pad.touch(20, 3, 60f, 70f)
        pad.touch(30, 2, 40f, 60f)
        pad.touch(40, 1, 20f, 20f)
        pad.lift(60)
        assertEquals(listOf(Cancel), events)
        assertTrue(pad.accessibleClick(1))
        assertTrue(pad.accessibleClick(2))
        assertEquals(listOf(Cancel, Down(1), Up(1), Down(2), Up(2)), events)
    }
}
