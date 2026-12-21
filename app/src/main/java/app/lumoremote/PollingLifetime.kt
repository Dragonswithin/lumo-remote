/**
 * Tracks uninterrupted ownership of automatic checks. Only the main thread changes ownership.
 * Workers check a captured lifetime before I/O. A pause without a service permanently invalidates
 * pending work, even if the app has since resumed. Nothing is persisted or scheduled here.
 */
package app.lumoremote

internal class PollingLifetime {
    @Volatile private var owner: Any? = null

    fun update(visible: Boolean, background: Boolean) {
        if (!visible && !background) owner = null
        else if (owner == null) owner = Any()
    }

    fun capture(): () -> Boolean {
        val current = owner
        return { current != null && owner === current }
    }
}
