/**
 * Tells a real opening of Lumo from a return that must not turn devices on. Rotating the phone,
 * a short visit to another app and unlocking a phone that still shows Lumo are returns: the user may
 * have just turned the TV off. Main thread only. MainActivity keeps [left] and [locked] in its saved
 * state, so a process that Android restarted answers the same way. No I/O.
 */
package app.lumoremote

/** Coming back sooner than this continues the same visit. */
internal const val SAME_VISIT_MS = 60_000L

/** [clock] is milliseconds since boot, including sleep. */
internal class AppOpening(private val clock: () -> Long) {
    var left: Long? = null
        private set
    var locked = false
        private set

    fun restore(left: Long?, locked: Boolean) {
        this.left = left
        this.locked = locked
    }

    /** [screenOn] is false when the phone was locked or its screen timed out while showing Lumo. */
    fun leave(screenOn: Boolean) = restore(clock(), !screenOn)

    fun opened(): Boolean {
        val away = clock() - (left ?: return true)
        // A restart sets the clock back, so an earlier visit is over.
        return away < 0 || !locked && away >= SAME_VISIT_MS
    }
}
