/**
 * Loads the remote roster, selects devices and refreshes the catalog on workers while visible.
 * DeviceStore owns all saved selections. Read failures are shown in the shell and can be retried.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.runtime.*

internal class RemoteShellModel(app: Application) : RemoteScreenModel(app) {
    var roster by mutableStateOf<DeviceRoster?>(null)
        private set

    var artworkVersion by mutableStateOf<Double?>(null)
        private set

    var switching by mutableStateOf(false)
        private set

    private val identified = mutableSetOf<String>()
    private var visible = false
    private var catalogPending = false

    fun resume(shortcut: Boolean, ready: () -> Unit) {
        visible = true
        run(
            RemoteWorker.MUTATION,
            {
                val saved = roster()
                val tv =
                    saved.devices.find { it.kind == "tv" && it.id == saved.lastTv }
                        ?: saved.devices.find { it.kind == "tv" }
                if (
                    shortcut &&
                        tv != null &&
                        saved.devices.none { it.id == saved.selected && it.kind == "tv" }
                )
                    select(tv.id)
                else saved
            },
        ) {
            accept(it)
            ready()
        }
    }

    fun accept(saved: DeviceRoster) {
        roster = saved
        val row = saved.devices.find { it.id == saved.selected && it.needsModel }
        if (row != null && identified.add(row.id))
            run(RemoteWorker.READ, { identify(row.id) }, {}) {
                if (roster?.selected == row.id) roster = it
            }
        if (saved.devices.any { it.kind == "tv" } && !catalogPending) sync()
    }

    private fun sync() {
        if (!visible || roster?.devices?.any { it.kind == "tv" } != true) {
            catalogPending = false
            return
        }
        catalogPending = true
        run(RemoteWorker.CATALOG, { catalog.refresh(false) }) {
            artworkVersion = it.fetched
            val delay =
                if (it.updateFailed) 900000L
                else
                    (((it.fetched ?: 0.0) * 1000).toLong() + 86400000L - System.currentTimeMillis())
                        .coerceIn(1000L, 86400000L)
            main.postDelayed({ sync() }, delay)
        }
    }

    fun selectDevice(id: String) {
        if (switching) return
        switching = true
        run(
            RemoteWorker.MUTATION,
            { select(id) },
            {
                switching = false
                message = it.localizedMessage.orEmpty()
            },
        ) {
            switching = false
            accept(it)
        }
    }

    fun link(value: Boolean) = run(RemoteWorker.MUTATION, { link(value) }) { accept(it) }

    override fun leave() {
        super.leave()
        visible = false
        catalogPending = false
        switching = false
    }
}
