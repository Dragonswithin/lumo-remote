/**
 * Maps display capture timestamps to the monotonic clock shared with sound. The media worker
 * discards late references and their dependents, adapting to persistent encoder delay. A missing
 * key can request one new surface. Only silence during recovery times out. No I/O or persistence.
 */
package app.lumoremote

/** Normally leave half the target playout delay for the network and decoder. */
internal const val CAST_ENCODER_BUDGET_US = CAST_DELAY * 1000L / 2

internal class CastVideoClock(startNs: Long) {
    private val startUs = startNs / 1000
    private var lastCapture = startUs - 1
    private var last = -1L
    private var waitingSince: Long? = null
    private var redrawAt: Long? = null
    private var lateSince: Long? = null
    private var minimum = Long.MAX_VALUE
    private var budget = CAST_ENCODER_BUDGET_US
    private var shift = 0L
    val needsKeyFrame get() = waitingSince != null || last < 0

    /** A new codec must start with a key. Reopening it cannot renew an existing deadline. */
    fun starting(nowNs: Long) {
        if (waitingSince == null) waitingSince = nowNs
    }

    /** Idle pages can outlive their encoder's finite supply of still repeats. Repaint once. */
    fun redraw(nowNs: Long): Boolean {
        val since = waitingSince ?: return false
        if (redrawAt != null || nowNs - since < 500_000_000L) return false
        redrawAt = nowNs / 1000
        return true
    }

    fun stalled(nowNs: Long) = waitingSince?.let { nowNs - it >= 7_000_000_000L } == true

    fun timestamp(capturedUs: Long, nowNs: Long, key: Boolean): Long? {
        val age = nowNs / 1000 - capturedUs
        if (capturedUs <= lastCapture || age < -20_000L) {
            starting(nowNs)
            return null
        }
        // Any advancing output, even a discarded dependent, proves the codec is alive.
        lastCapture = capturedUs
        val repaint = key && redrawAt?.let { capturedUs >= it } == true
        adapt(age, nowNs, key)
        val allowance = if (repaint) MAX_BUDGET else budget
        // A requested redraw may be the last picture on a static page. It is known to be new.
        val offset = if (repaint) maxOf(shift, age - MAX_BUDGET) else shift
        if (age > allowance + offset || !key && needsKeyFrame) {
            waitingSince = nowNs
            return null
        }
        // Remove any compensation as soon as the encoder catches up. Never rewind RTP or
        // give an outlier the time at which the sender happened to drain the codec.
        val ticks = (capturedUs - startUs + offset) * 9 / 100
        last = maxOf(last + 1, ticks)
        waitingSince = null
        redrawAt = null
        return last
    }

    private fun adapt(age: Long, nowNs: Long, key: Boolean) {
        if (age <= CAST_ENCODER_BUDGET_US) {
            // Timely dependents cannot rescue a stream whose key frames always arrive late.
            if (!needsKeyFrame || key) {
                budget = CAST_ENCODER_BUDGET_US
                shift = 0
                resetSample()
            }
            return
        }
        shift = minOf(shift, maxOf(0L, age - RESIDUAL))
        // Isolated late pictures separated by long periods of stillness do not form a backlog.
        if (waitingSince?.let { nowNs - it >= 500_000_000L } == true) resetSample()
        val since = lateSince ?: nowNs.also { lateSince = it }
        minimum = minOf(minimum, age)
        if (nowNs - since < 1_000_000_000L) return
        budget = minOf(MAX_BUDGET, budget + STEP)
        // Compensate only the common delay. A larger backlog on an individual frame still
        // causes a drop. Keep one step of jitter room within the 200 ms ceiling.
        if (budget == MAX_BUDGET && minimum > budget) shift = minimum - RESIDUAL
        resetSample()
    }

    private fun resetSample() {
        lateSince = null
        minimum = Long.MAX_VALUE
    }

    private companion object {
        const val STEP = 25_000L
        const val MAX_BUDGET = 200_000L
        const val RESIDUAL = MAX_BUDGET - STEP
    }
}
