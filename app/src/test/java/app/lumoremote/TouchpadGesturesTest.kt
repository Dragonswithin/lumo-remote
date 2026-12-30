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
import kotlin.math.hypot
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
    fun gainIsSmoothAtBothEndsAndIndependentOfDirection() {
        assertEquals(2f, pointerGain(10f, 0f, 200), 0f)
        assertEquals(2f, pointerGain(10f, 0f, 0), 0f)
        assertEquals(10f, pointerGain(130f, 0f, 200), 0f)
        assertEquals(6f, pointerGain(34f, 0f, 100), .0001f)
        for (speed in 1..800) {
            val dp = speed.toFloat()
            val gain = pointerGain(dp, 0f, 1000)
            assertEquals(gain, pointerGain(0f, -dp, 1000), .0001f)
            assertEquals(gain, pointerGain(-.6f * dp, .8f * dp, 1000), .0001f)
            val difference = gain - pointerGain(dp - 1, 0f, 1000)
            assertTrue(difference in 0f..0.024f)
        }
    }

    @Test
    fun slowTenDpOfFractionalTravelGiveTwentyPixels() {
        val fine = TouchpadGestures(0f, 500, 300) { events.add(it) }
        for (i in 0..160) fine.touch(i * 3L, 1, 100f - i / 16f, 20f)
        fine.lift(500)
        assertEquals(List(20) { Move(-1, 0) }, events)
    }

    @Test
    fun fastStrokeFitsOnTheSmallPadAndCoversHalfAFullHdScreenAfterSlop() {
        for ((dx, dy) in listOf(130 to 0, 0 to -130, -78 to 104)) {
            events.clear()
            val small = TouchpadGestures(8f, 500, 300) { events.add(it) }
            for (i in 0..20) small.touch(i * 10L, 1, dx * i / 20f, dy * i / 20f)
            small.lift(200)
            val moves = events.filterIsInstance<Move>()
            val x = moves.sumOf { it.dx }
            val y = moves.sumOf { it.dy }
            assertEquals(dx * 1250f / 130f, x.toFloat(), .5f)
            assertEquals(dy * 1250f / 130f, y.toFloat(), .5f)
            assertTrue(hypot(x.toFloat(), y.toFloat()) >= 960f)
        }
    }

    @Test
    fun slowSlideMovesBeforeTheShortAndroidHoldDeadline() {
        val small = TouchpadGestures(8f, 400, 300) { events.add(it) }
        for (i in 0..10) {
            small.touch(50L * i, 1, 30f, 60f + i)
            small.hold(50L * i)
        }
        small.lift(500)
        assertTrue(events.all { it is Move })
        assertEquals(10, events.filterIsInstance<Move>().sumOf { it.dy })
    }

    @Test
    fun oneFastSampleDoesNotAccelerateTheFullStroke() {
        val fine = TouchpadGestures(0f, 500, 300) { events.add(it) }
        fine.touch(0, 1, 0f, 0f)
        fine.touch(20, 1, 1f, 0f)
        fine.touch(40, 1, 2f, 0f)
        fine.touch(50, 1, 10f, 0f)
        assertEquals(listOf(Move(2, 0), Move(2, 0), Move(25, 0)), events)
    }

    @Test
    fun motionIsRelativeAndKeepsFractionalTravelWithoutSendingZeroOrClicking() {
        pad.touch(0, 1, 100f, 20f)
        pad.touch(200, 1, 90f, 20f)
        assertNull(pad.holdAt)
        pad.touch(230, 1, 90f, 20.03125f)
        pad.touch(240, 1, 90f, 20.5f)
        pad.touch(280, 1, 91f, 19.5f)
        pad.hold(510)
        pad.lift(600)
        assertEquals(listOf(Move(-10, 0), Move(0, 1), Move(2, -2)), events)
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
        assertEquals(listOf(Down(1), Up(1), Down(1), Move(6, -2), Up(1)), events)
    }

    @Test
    fun aDistantOrLateSecondTouchCannotBeginADrag() {
        tap()
        pad.touch(100, 1, 80f, 20f)
        pad.touch(120, 1, 90f, 20f)
        pad.lift(150)
        assertEquals(listOf(Down(1), Up(1), Move(46, 0)), events)
        events.clear()
        tap()
        pad.touch(351, 1, 20f, 20f)
        pad.touch(360, 1, 30f, 20f)
        pad.lift(370)
        assertEquals(listOf(Down(1), Up(1), Move(50, 0)), events)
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
            assertEquals(listOf(Down(1), Up(1), Down(1), Move(0, 22), Cancel), events)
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
