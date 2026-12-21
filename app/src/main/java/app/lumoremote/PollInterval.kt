/**
 * Backs off failed automatic reads on their owner's thread. A fresh selection or successful read
 * restores the normal cadence. This in-memory calculation performs no I/O and schedules no work.
 */
package app.lumoremote

internal class PollInterval(private val normal: Long) {
    private var interval = normal
    var retryAt = 0L
        private set

    fun reset() {
        interval = normal
        retryAt = 0
    }

    fun next(reachable: Boolean): Long {
        interval = if (reachable) normal else minOf(interval * 2, 30_000L)
        return interval
    }

    /** Reads sharing another timer skip its ticks until this device can be checked again. */
    fun record(now: Long, reachable: Boolean) {
        if (reachable) reset() else retryAt = now + next(false)
    }
}
