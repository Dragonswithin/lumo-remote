/**
 * Holds one picker reading on the UI thread. The caller reads the device on a worker. A forced
 * refresh discards choices from a different source. Reopening the same menu keeps its buttons
 * usable during a read. Late replies and failed checks leave newer readings alone. No persistence.
 */
package app.lumoremote

import androidx.compose.runtime.*

internal class HandsetOption {
    private var revision = 0
    var entry by mutableStateOf<MenuEntry?>(null)
        private set

    var reading by mutableStateOf(false)
        private set

    val loading get() = entry == null && reading

    fun clear() {
        ++revision
        reading = false
        entry = null
    }

    fun request(fresh: Boolean): (MenuEntry?) -> Unit {
        val ticket = ++revision
        if (fresh) entry = null
        reading = true
        return {
            if (ticket == revision) {
                entry = it
                reading = false
            }
        }
    }
}
