/**
 * Tracks the next TV playback button on the UI thread. A held key allows one outstanding command at
 * a time. The key worker checks for cancellation before sending a repeat. No I/O or persistence. A
 * failed repeat stops the hold and leaves error reporting to the remote model.
 */
package app.lumoremote

internal fun showPauseAfterKey(showPause: Boolean, key: String) =
    when (key) {
        "play" -> true
        "pause",
        "back",
        "exit",
        "home" -> false
        else -> showPause
    }

/** Each long press owns a separate hold so a new press cannot revive an old repeat. */
internal class SeekHold {
    @Volatile
    var active = true
        private set

    private var pending = false

    fun begin(): Boolean {
        if (!active || pending) return false
        pending = true
        return true
    }

    fun complete() {
        pending = false
    }

    fun cancel() {
        active = false
    }
}
