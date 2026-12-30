/**
 * Maps virtual display capture times onto the same monotonic origin as audio and sender reports.
 * The media worker drops expired H.264 references and their dependents until a fresh key frame.
 * No blocking or persistence. A stalled recovery lets the caller end the session with a message.
 */
package app.lumoremote

internal class CastVideoClock(startNs: Long) {
    private val startUs = startNs / 1000
    private var last = -1L
    private var waitingSince: Long? = null
    val needsKeyFrame get() = waitingSince != null

    fun stalled(nowNs: Long) = waitingSince?.let { nowNs - it >= 7_000_000_000L } == true

    fun timestamp(capturedUs: Long, nowNs: Long, key: Boolean): Long? {
        // Surface timestamps survive an encoder swap. A slow first key must never shift the
        // entire clock, and a backlog must never acquire the time at which it was drained.
        val ticks = (capturedUs - startUs) * 9 / 100
        val ageUs = nowNs / 1000 - capturedUs
        // Encoder latency and A/V skew are distinct. Allow half the playout delay for
        // encoding, leaving the rest for transport and decode on the original timeline.
        val expired = ageUs !in -20_000L..CAST_ENCODER_BUDGET_US
        if (expired || ticks <= last || (!key && (needsKeyFrame || last < 0))) {
            if (!needsKeyFrame) waitingSince = nowNs
            return null
        }
        waitingSince = null
        last = ticks
        return ticks
    }
}
