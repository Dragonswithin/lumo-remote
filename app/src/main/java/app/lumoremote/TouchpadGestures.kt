/**
 * Interprets one touchpad's contacts in dp on the UI thread. The caller supplies the monotonic
 * clock, deadlines and event sink. Only the second contact of a double tap can hold a button.
 * An interruption releases the TV's pointer through Cancel. No I/O or persistence.
 */
package app.lumoremote

import kotlin.math.hypot
import kotlin.math.roundToInt

internal class TouchpadGestures(
    private val slop: Float,
    private val longPressMs: Long,
    private val doubleTapMs: Long,
    private val send: (PointerEvent) -> Unit,
) {
    private enum class Mode { IDLE, TAP, MOVE, DRAG, SCROLL, FINISHED }

    private var mode = Mode.IDLE
    private var x = 0f
    private var y = 0f
    private var fractionX = 0f
    private var fractionY = 0f
    private var previousTap: Long? = null
    private var second = false
    var holdAt: Long? = null
        private set

    /** One sample per frame. With two fingers use their center, never the newest finger alone. */
    fun touch(time: Long, count: Int, centerX: Float, centerY: Float) {
        if (mode == Mode.FINISHED) return
        if (count !in 1..2 || !centerX.isFinite() || !centerY.isFinite()) {
            interrupt()
            return
        }
        if (mode == Mode.SCROLL && count == 1) {
            // Wait for both fingers to lift. The remaining finger cannot move or click.
            mode = Mode.FINISHED
            return
        }
        if (count == 2 && mode != Mode.SCROLL) {
            if (mode == Mode.DRAG) {
                interrupt()
                return
            }
            previousTap = null
            holdAt = null
            mode = Mode.SCROLL
            origin(centerX, centerY)
            return
        }
        if (mode == Mode.IDLE) {
            val last = previousTap
            second = last != null && time - last in 0..doubleTapMs && hypot(centerX - x, centerY - y) <= 32f
            previousTap = null
            holdAt = time + longPressMs
            mode = Mode.TAP
            origin(centerX, centerY)
            return
        }
        var dx = centerX - x
        var dy = centerY - y
        if (mode == Mode.TAP) {
            val distance = hypot(dx, dy)
            if (distance <= slop) return
            holdAt = null
            if (second) drag() else mode = Mode.MOVE
            // The initial allowance for shaky taps must not become a jump when motion starts.
            dx *= (distance - slop) / distance
            dy *= (distance - slop) / distance
        }
        x = centerX
        y = centerY
        val scrolling = mode == Mode.SCROLL
        // Eight TV pixels per dp. Drag content with both fingers, 120 wheel units per 40 dp.
        fractionX += dx * if (scrolling) -3f else 8f
        fractionY += dy * if (scrolling) 3f else 8f
        val horizontal = fractionX.roundToInt()
        val vertical = fractionY.roundToInt()
        fractionX -= horizontal
        fractionY -= vertical
        if (horizontal != 0 || vertical != 0)
            send(if (scrolling) PointerEvent.Wheel(horizontal, vertical) else PointerEvent.Move(horizontal, vertical))
    }

    private fun origin(centerX: Float, centerY: Float) {
        x = centerX
        y = centerY
        fractionX = 0f
        fractionY = 0f
    }

    private fun drag() {
        mode = Mode.DRAG
        send(PointerEvent.Down(1))
    }

    /** Called even if the finger stays still, or on release if the UI thread was delayed. */
    fun hold(time: Long) {
        if (time < (holdAt ?: return)) return
        holdAt = null
        if (second) drag()
        else {
            mode = Mode.FINISHED
            click(2)
        }
    }

    fun lift(time: Long) {
        hold(time)
        when (mode) {
            Mode.TAP -> {
                click(1)
                previousTap = time
            }
            Mode.DRAG -> send(PointerEvent.Up(1))
            else -> Unit
        }
        mode = Mode.IDLE
        holdAt = null
    }

    fun accessibleClick(button: Int): Boolean {
        if (mode != Mode.IDLE) return false
        previousTap = null
        click(button)
        return true
    }

    private fun click(button: Int) {
        send(PointerEvent.Down(button))
        send(PointerEvent.Up(button))
    }

    private fun interrupt() {
        holdAt = null
        previousTap = null
        mode = Mode.FINISHED
        send(PointerEvent.Cancel)
    }

    fun cancel() {
        if (mode != Mode.IDLE && mode != Mode.FINISHED) interrupt()
        previousTap = null
        mode = Mode.IDLE
    }
}
