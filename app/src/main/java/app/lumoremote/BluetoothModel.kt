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
    val volume: BluetoothVolume = BluetoothVolume.CHECKING,
)

internal class BluetoothModel(app: Application) : RemoteScreenModel(app) {
    var state by mutableStateOf<BluetoothState?>(null)
        private set

    private var visit: BluetoothVisit? = null
    private var pending = false
    private val poll = Runnable { refresh() }

    fun enter(id: String, page: String) {
        if (visit?.id != id || visit?.ended == true) {
            leave()
            visit = BluetoothVisit(id)
            state = BluetoothState(id, false, false, BluetoothStatus.CHECKING)
        }
        val request = checkNotNull(visit)
        val previous = request.settings
        request.showSettings(page == "settings")
        if (previous !== request.settings && state?.enabled == false && state?.busy == false)
            state = BluetoothState(id, false, false, BluetoothStatus.CHECKING)
        refresh()
    }

    private fun refresh(enable: Boolean = false) {
        val request = visit ?: return
        if (pending || request.ended) return
        main.removeCallbacks(poll)
        pending = true
        val opening = request.settings
        fun failed(failure: Throwable) {
            val current = state ?: return
            complete(opening, current.copy(
                status = BluetoothStatus.UNAVAILABLE,
                busy = false,
                message = display(failure.userMessage()),
            ))
        }
        run(RemoteWorker.BLUETOOTH, { bluetooth.select(request, enable) }, ::failed) {
            run(RemoteWorker.READ, { bluetooth.refresh(request, opening != null, enable) }, ::failed) {
                complete(opening, it)
            }
        }
    }

    private fun complete(opening: BluetoothDiscovery.Opening?, result: BluetoothState) {
        pending = false
        // Settings can close and reopen during a single LAN read. Never publish the old answer.
        if (opening !== visit?.settings) {
            refresh()
            return
        }
        state = result
        if (result.enabled || result.status == BluetoothStatus.UNAVAILABLE ||
            opening != null && result.status != BluetoothStatus.UNSUPPORTED
        )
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
