/**
 * Requests high connection priority during a burst of keys on one Bluetooth link.
 * Key, timer and close workers serialize the short hint calls. Only the newest timer can
 * restore balanced priority. Rejected hints never fail a key. Nothing is persisted.
 */
package app.lumoremote

import java.util.concurrent.RejectedExecutionException

internal class BluetoothPriority(
    private val setHigh: (Boolean) -> Boolean,
    private val schedule: (Runnable, Long) -> Unit,
) {
    private var closed = false
    private var high = false
    private var pending: Runnable? = null

    @Synchronized
    fun key() {
        if (closed) return
        if (!high) high = request(true)
        if (!high || closed) return
        val task = object : Runnable {
            override fun run() = balance(this)
        }
        pending = task
        try {
            schedule(task, 10_000L)
        } catch (_: RejectedExecutionException) {
            balance(task)
        }
    }

    @Synchronized
    private fun balance(task: Runnable) {
        if (pending !== task) return
        pending = null
        // If the hint was refused, try again at the end of the next burst.
        if (request(false)) high = false
    }

    private fun request(value: Boolean) = try {
        setHigh(value)
    } catch (_: RuntimeException) {
        false
    }

    @Synchronized
    fun close() {
        closed = true
        pending = null
    }
}
