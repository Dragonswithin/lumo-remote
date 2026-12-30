/**
 * Owns the visible touchpad on main. A serial worker keeps screen checks, pointer writes,
 * releases and Bluetooth priority changes in order. Discovery lasts for the remote visit.
 * Only an open pad checks the current screen. Lost replies start a new visit, refusals also
 * suspend input until a fresh read. No saved state or gesture history.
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

    fun status(): PointerStatus {
        priority(true)
        return tv.pointerStatus()
    }

    // A Bluetooth read shares the key channel. Give it more time between idle checks.
    fun pollDelay() = if (bluetooth.route(tv.peer)?.viaBluetooth == true) 3000L else 2000L

    fun send(batch: PointerBatch) {
        // The route may have appeared since the pad opened or changed after a handover.
        priority(true)
        tv.put(POINTER_PATH, batch.body())
    }
}

internal class PointerModel(private val padChanged: (Boolean) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = RemoteWorker.POINTER.executor
    private val wake = Runnable { drain() }
    private val poll = Runnable { refresh() }
    private var offer by mutableStateOf<PointerTarget?>(null)
    private var active: PointerTarget? = null
    private var stream: PointerStream? = null
    private var busy = false
    private var readNeeded = false
    private val afterRelease = mutableListOf<() -> Unit>()
    val supported get() = offer != null
    var closing by mutableStateOf(false)
        private set
    var open by mutableStateOf(false)
        private set
    var unavailable by mutableStateOf(false)
        private set

    // A gesture cancelled by Compose after the next visit starts still belongs to the old one.
    var input by mutableStateOf<((PointerEvent) -> Unit)?>(null)
        private set
    val available get() = input != null

    fun offer(target: PointerTarget?) {
        if (target == null) close()
        offer = target
    }

    fun toggle() {
        if (open) return close()
        if (closing) return
        active = offer ?: return
        open = true
        padChanged(true)
        refresh()
    }

    /** Keep one trailing read if the screen may have changed during a request. */
    fun refresh() {
        if (!open) return
        main.removeCallbacks(poll)
        // A key or input change can replace the object being dragged. End the hold
        // before a potentially slow GET can block its release on the shared stream.
        if (stream?.holding == true) suspendInput()
        readNeeded = true
        drain()
    }

    private fun suspendInput() {
        input = null
        main.removeCallbacks(wake)
        stream?.takeUnless { it.closing }?.close()
    }

    fun close() {
        if (!open) return
        open = false
        padChanged(false)
        closing = true
        unavailable = false
        main.removeCallbacks(poll)
        readNeeded = false
        suspendInput()
        drain()
    }

    /** Do not invalidate the route while a pending write still owns the channel ahead of X. */
    fun release(then: () -> Unit) {
        close()
        if (active == null) then() else afterRelease.add(then)
    }

    private fun read(tv: PointerTarget) {
        readNeeded = false
        busy = true
        worker.execute {
            val status = try {
                tv.status()
            } catch (_: Exception) {
                null
            }
            val delay = tv.pollDelay()
            main.post {
                busy = false
                // Closing keeps the old target until the worker has returned its priority.
                if (open && !readNeeded) received(status, delay)
                drain()
            }
        }
    }

    private fun received(status: PointerStatus?, delay: Long) {
        when (status) {
            PointerStatus.UNSUPPORTED -> offer(null)
            PointerStatus.AVAILABLE -> {
                unavailable = false
                if (available) return
                val visit = PointerStream()
                stream = visit
                input = { event ->
                    if (stream === visit && !visit.closing) {
                        visit.add(event)
                        drain()
                    }
                }
            }
            PointerStatus.UNAVAILABLE, null -> {
                // Silence cannot establish a change of screen. Retain the last answer.
                if (status == PointerStatus.UNAVAILABLE) {
                    unavailable = true
                    suspendInput()
                }
                main.postDelayed(poll, delay)
            }
        }
    }

    private fun drain() {
        if (busy) return
        val tv = active ?: return
        main.removeCallbacks(wake)
        if (stream?.finished == true) stream = null
        val queue = stream
        if (queue == null && closing) {
            busy = true
            worker.execute {
                tv.priority(false)
                main.post {
                    active = null
                    closing = false
                    busy = false
                    val callbacks = afterRelease.toList()
                    afterRelease.clear()
                    callbacks.forEach { it() }
                }
            }
            return
        }
        if (readNeeded && queue?.closing != true) return read(tv)
        if (queue == null) return
        val batch = queue.next(SystemClock.uptimeMillis())
        if (batch == null) {
            queue.wakeAt()?.let { main.postAtTime(wake, it) }
            return
        }
        busy = true
        worker.execute {
            val sentAt = SystemClock.uptimeMillis()
            val error = try {
                tv.send(batch)
                null
            } catch (failure: Exception) {
                failure
            }
            main.post {
                busy = false
                queue.answered(error == null, sentAt)
                if (error is RemoteException && !queue.closing) {
                    // Discard queued gestures. A rejected X is itself the release attempt.
                    if (batch.events.singleOrNull() == PointerEvent.Cancel) stream = null
                    suspendInput()
                    refresh()
                } else drain()
            }
        }
    }
}
