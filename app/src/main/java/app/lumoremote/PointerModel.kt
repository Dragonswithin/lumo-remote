/**
 * Owns the visible touchpad on main. A dedicated serial worker handles the paired TV and
 * Bluetooth priority without delaying keys or typing. A lost reply advances the visit.
 * Releasing the pointer outlives ordinary screen callbacks. No saved state or gesture history.
 */
package app.lumoremote

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class PointerTarget(private val tv: Device, private val bluetooth: BluetoothControl) {
    fun priority(open: Boolean) {
        bluetooth.route(tv.peer)?.pointer(open)
    }

    fun send(batch: PointerBatch) {
        // The route may have appeared since the pad opened or changed after a handover.
        priority(true)
        tv.put(POINTER_PATH, batch.body())
    }
}

internal class PointerModel {
    private val main = Handler(Looper.getMainLooper())
    private val worker = RemoteWorker.POINTER.executor
    private val wake = Runnable { drain() }
    private var offer by mutableStateOf<PointerTarget?>(null)
    private var active: PointerTarget? = null
    private var stream: PointerStream? = null
    private val afterRelease = mutableListOf<() -> Unit>()
    val available get() = offer != null
    var closing by mutableStateOf(false)
        private set
    var open by mutableStateOf(false)
        private set

    fun offer(target: PointerTarget?) {
        if (target == null) close()
        offer = target
    }

    fun toggle() {
        if (open) return close()
        val tv = offer ?: return
        if (closing) return
        active = tv
        stream = PointerStream()
        open = true
        worker.execute { tv.priority(true) }
    }

    fun send(event: PointerEvent) {
        if (!open) return
        stream?.add(event)
        drain()
    }

    fun close() {
        if (!open) return
        open = false
        closing = true
        stream?.close()
        drain()
    }

    /** Do not invalidate the route while a pending write still owns the channel ahead of X. */
    fun release(then: () -> Unit) {
        close()
        if (stream == null) then() else afterRelease.add(then)
    }

    private fun drain() {
        val queue = stream ?: return
        val tv = checkNotNull(active)
        main.removeCallbacks(wake)
        if (queue.finished) {
            worker.execute {
                tv.priority(false)
                main.post {
                    active = null
                    stream = null
                    closing = false
                    val callbacks = afterRelease.toList()
                    afterRelease.clear()
                    callbacks.forEach { it() }
                }
            }
            return
        }
        val batch = queue.next(SystemClock.uptimeMillis())
        if (batch == null) {
            queue.wakeAt()?.let { main.postAtTime(wake, it) }
            return
        }
        worker.execute {
            val sentAt = SystemClock.uptimeMillis()
            val success = try {
                tv.send(batch)
                true
            } catch (_: Exception) {
                false
            }
            main.post {
                queue.answered(success, sentAt)
                drain()
            }
        }
    }
}
