/**
 * Presents one visible TV's transport and its opt-in. Lifecycle and Compose state run on
 * main. Workers own permissions checks, connection attempts and DeviceStore writes.
 * Failures produce fixed guidance. Leaving invalidates even an outstanding probe.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal data class BluetoothState(
    val id: String,
    val lumo: Boolean,
    val enabled: Boolean,
    val status: BluetoothStatus,
    val busy: Boolean = false,
    val message: String = "",
)

internal class BluetoothModel(app: Application) : RemoteScreenModel(app) {
    var state by mutableStateOf<BluetoothState?>(null)
        private set

    private var visit: BluetoothVisit? = null
    private var detail = false
    private var pending = false
    private val poll = Runnable { refresh() }

    fun enter(id: String, page: String) {
        if (visit?.id != id || visit?.ended == true) {
            leave()
            visit = BluetoothVisit(id)
            state = BluetoothState(id, false, false, BluetoothStatus.CHECKING)
        }
        detail = page == "settings"
        refresh()
    }

    private fun refresh(enable: Boolean = false) {
        val request = visit ?: return
        if (pending || request.ended) return
        main.removeCallbacks(poll)
        pending = true
        val settings = detail
        run(RemoteWorker.BLUETOOTH, { bluetooth.select(request, enable) }, ::failed) {
            run(RemoteWorker.READ, { bluetooth.refresh(request, settings, enable) }, ::failed) {
                complete(it)
                if (settings != detail) refresh()
            }
        }
    }

    private fun failed(failure: Throwable) {
        val current = state ?: return
        complete(current.copy(
            status = BluetoothStatus.UNAVAILABLE,
            busy = false,
            message = display(failure.userMessage()),
        ))
    }

    private fun complete(result: BluetoothState) {
        pending = false
        state = result
        if (detail || result.enabled || result.status == BluetoothStatus.UNAVAILABLE)
            main.postDelayed(poll, if (result.enabled) 500L else 2000L)
    }

    fun change(id: String, enabled: Boolean) {
        val request = visit?.takeIf { it.id == id && !it.ended } ?: return
        val current = state?.takeIf { it.id == id && !it.busy && it.enabled != enabled } ?: return
        state = current.copy(busy = true, message = "")
        // Supersede a periodic read. Turning off must not wait behind a stalled radio.
        super.leave()
        pending = false
        if (enabled) {
            refresh(enable = true)
        } else {
            request.ended = true
            run(
                RemoteWorker.BLUETOOTH,
                { bluetooth.disable(request) },
                { failure ->
                    enter(id, "settings")
                    state = current.copy(message = display(failure.userMessage()))
                },
            ) { enter(id, "settings") }
        }
    }

    override fun leave() {
        super.leave()
        visit?.let { request ->
            request.ended = true
            run(RemoteWorker.BLUETOOTH, { bluetooth.close(request) }, {})
        }
        pending = false
        visit = null
        state = null
    }
}
