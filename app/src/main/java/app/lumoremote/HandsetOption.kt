/**
 * Holds one picker reading on the UI thread. The caller reads the device on a worker. A forced
 * refresh discards choices from a different source. Reopening the same menu keeps its buttons
 * usable during a read. A fresh read interrupted by a socket error can be retried once on the next
 * successful TV poll. Late replies leave newer readings alone. No persistence.
 */
package app.lumoremote

import androidx.compose.runtime.*
import java.net.SocketException
import java.net.SocketTimeoutException

internal class HandsetOption {
    private var revision = 0
    var entry by mutableStateOf<MenuEntry?>(null)
        private set

    var reading by mutableStateOf(false)
        private set

    val loading get() = entry == null && reading
    var retryOnPoll = false
        private set

    fun clear() {
        ++revision
        reading = false
        retryOnPoll = false
        entry = null
    }

    fun request(fresh: Boolean): Reading {
        if (fresh) entry = null
        reading = true
        retryOnPoll = false
        return Reading(++revision, fresh)
    }

    inner class Reading(private val ticket: Int, private val fresh: Boolean) {
        operator fun invoke(value: MenuEntry?) {
            if (ticket != revision || !reading) return
            entry = value
            reading = false
        }

        fun failed(error: Throwable) {
            if (ticket != revision || !reading) return
            reading = false
            retryOnPoll = fresh && (error is SocketTimeoutException || error is SocketException)
        }
    }
}
