/**
 * Holds one picker reading on the UI thread. The caller reads the device on a worker. A forced
 * refresh hides stale choices until the reply. Late replies are ignored and failures clear the
 * reading. No data is persisted.
 */
package app.lumoremote

import androidx.compose.runtime.*

internal class HandsetOption {
    private var revision = 0
    var entry by mutableStateOf<MenuEntry?>(null)
        private set

    var loading by mutableStateOf(false)
        private set

    fun clear() {
        ++revision
        loading = false
        entry = null
    }

    fun request(fresh: Boolean): (MenuEntry?) -> Unit {
        val ticket = ++revision
        if (fresh) {
            entry = null
            loading = true
        }
        return {
            if (ticket == revision) {
                entry = it
                loading = false
            }
        }
    }
}
