/**
 * Interprets one touchpad's contacts in dp on the UI thread. The caller supplies the monotonic
 * clock, deadlines and event sink. A short motion history sets pointer speed independently
 * of the TV's reply rate. Only the second contact of a double tap can hold a button.
 * An interruption releases the TV's pointer through Cancel. No I/O or persistence.
 */
package app.lumoremote

import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * At 80 dp/s or below a careful 10 dp adjustment is just 20 pixels. At 600 dp/s a quick
 * 130 dp stroke traverses over half a Full HD screen even after touch slop. Smoothstep has
 * zero slope at both ends. One scalar from the length of the vector keeps diagonals true.
 */
internal fun pointerGain(dx: Float, dy: Float, elapsedMs: Long): Float {
    if (elapsedMs <= 0) return 2f
    val dpPerSecond = hypot(dx, dy) * 1000f / elapsedMs
    val t = ((dpPerSecond - 80f) / (600f - 80f)).coerceIn(0f, 1f)
    return 2f + 8f * t * t * (3f - 2f * t)
}

internal class TouchpadGestures(
    slop: Float,
    private val longPressMs: Long,
    private val doubleTapMs: Long,
    private val send: (PointerEvent) -> Unit,
) {
    private enum class Mode { IDLE, TAP, MOVE, DRAG, SCROLL, FINISHED }
    private data class Sample(val x: Float, val y: Float, val time: Long)

    // At 20 dp/s Android's usual 8 dp allowance takes the entire 400 ms hold time.
    // Five dp still tolerates a shaky tap and leaves 150 ms to recognize a slow slide.
    private val slop = minOf(slop, 5f)
    private val recent = ArrayDeque<Sample>(3)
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
            origin(time, centerX, centerY)
            return
        }
        if (mode == Mode.IDLE) {
            val last = previousTap
            second = last != null && time - last in 0..doubleTapMs && hypot(centerX - x, centerY - y) <= 32f
            previousTap = null
            holdAt = time + longPressMs
            mode = Mode.TAP
            origin(time, centerX, centerY)
            return
        }
        val scrolling = mode == Mode.SCROLL
        val gain = if (scrolling) 3f else {
            // Measure before subtracting tap slop. Three intervals smooth a noisy
            // frame while letting the pointer slow down promptly near a target.
            val start = recent.first()
            if (recent.size == 3) recent.removeFirst()
            recent.add(Sample(centerX, centerY, time))
            pointerGain(centerX - start.x, centerY - start.y, time - start.time)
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
        // Two fingers drag content at a constant 120 wheel units per 40 dp.
        fractionX += dx * if (scrolling) -gain else gain
        fractionY += dy * gain
        val horizontal = fractionX.roundToInt()
        val vertical = fractionY.roundToInt()
        fractionX -= horizontal
        fractionY -= vertical
        if (horizontal != 0 || vertical != 0)
            send(if (scrolling) PointerEvent.Wheel(horizontal, vertical) else PointerEvent.Move(horizontal, vertical))
    }

    private fun origin(time: Long, centerX: Float, centerY: Float) {
        recent.clear()
        recent.add(Sample(centerX, centerY, time))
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
        recent.clear()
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
        recent.clear()
        previousTap = null
        mode = Mode.IDLE
    }
}
