/**
 * Requests high connection priority while the touchpad is open or keys are arriving.
 * Workers serialize short hints on one Bluetooth link. Outside the touchpad only the newest
 * key timer can restore balanced priority. Rejections never fail a command. No persistence.
 */
package app.lumoremote

import java.util.concurrent.RejectedExecutionException

internal class BluetoothPriority(
    private val setHigh: (Boolean) -> Boolean,
    private val schedule: (Runnable, Long) -> Unit,
) {
    private var closed = false
    private var high = false
    private var pointing = false
    private var pending: Runnable? = null

    @Synchronized
    fun pointer(open: Boolean) {
        if (closed || pointing == open) return
        pointing = open
        pending = null
        if (high != open && request(open)) high = open
    }

    @Synchronized
    fun key() {
        if (closed) return
        if (!high) high = request(true)
        if (!high || closed || pointing) return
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
