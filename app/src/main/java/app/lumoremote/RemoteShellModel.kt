/**
 * Resolves remote changes from the current selection on the main thread. Workers load and save
 * DeviceStore pairing and handset preferences and refresh the catalog while visible. TV shortcuts
 * respect the local switch and wait for a terms check. Missing firmware support retains the last
 * known state. An unreachable selected TV gets a foreground address check. The shell reports
 * storage errors.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.runtime.*
import java.util.concurrent.atomic.AtomicBoolean

internal class RemoteShellModel(app: Application) : RemoteScreenModel(app) {
    var roster by mutableStateOf<DeviceRoster?>(null)
        private set

    var artworkVersion by mutableStateOf<Double?>(null)
        private set

    var switching by mutableStateOf(false)
        private set

    private var termsRequest = 0
    private var checkedTv by mutableStateOf<String?>(null)

    fun appsAvailable(tv: RemoteDevice) = checkedTv == tv.id && tv.appsAllowed

    fun checkTerms(tvId: String) {
        val ticket = ++termsRequest
        run(
            RemoteWorker.READ,
            {
                tvApps.check(tvId)
                val current = roster()
                val tv = current.activeTv
                if (tv?.id == tvId && !tv.appsAllowed && tv.homeInput == null) {
                    runCatching { tvHome.inputs(tvId) }
                    roster()
                } else current
            },
            { if (ticket == termsRequest) message = display(it.userMessage()) },
        ) { saved ->
            if (ticket == termsRequest && roster?.activeTv?.id == tvId) updateTerms(saved)
        }
    }

    fun updateTerms(saved: DeviceRoster) {
        val current = roster ?: return
        val tv = saved.activeTv ?: return
        if (current.activeTv?.id != tv.id) return
        termsRequest++
        checkedTv = tv.id
        roster =
            current.copy(
                devices =
                    current.devices.map {
                        if (it.id == tv.id)
                            it.copy(
                                termsPending = tv.termsPending,
                                homeInput = tv.homeInput,
                                homePrefersInput = tv.homePrefersInput,
                            )
                        else it
                    }
            )
    }

    private val identified = mutableSetOf<String>()
    private var visible = false
    private var catalogPending = false

    fun resume(ready: () -> Unit) {
        visible = true
        dismiss()
        run(
            RemoteWorker.MUTATION,
            { roster() },
            { message = display(Guidance(R.string.saved_remotes_unreadable)) },
        ) {
            accept(it)
            ready()
        }
    }

    fun accept(saved: DeviceRoster) {
        if (saved.selected != roster?.selected) {
            termsRequest++
            checkedTv = null
        }
        roster = saved
        val row = saved.devices.find { it.id == saved.selected && it.needsIdentity }
        if (row != null && identified.add(row.id))
            run(RemoteWorker.READ, { identify(row.id) }, {}) {
                if (roster?.selected == row.id) roster = it
            }
        if (saved.devices.any { it.kind == "tv" } && !catalogPending) sync()
    }

    fun findMovedTv(tv: RemoteDevice, connected: () -> Unit): AutoCloseable {
        val active = AtomicBoolean(true)
        var attempts = 0
        fun search() {
            if (!active.get()) return
            fun retry() {
                // A TV can drop Wi-Fi several seconds before its Ethernet lease is ready.
                val delay = when (attempts++) {
                    0 -> 3000L
                    1 -> 8000L
                    else -> 30_000L
                }
                if (active.get()) main.postDelayed(::search, delay)
            }
            run(
                RemoteWorker.SETUP,
                { reconnectTv(tv.id, tv.host, active::get) },
                { retry() },
            ) { host ->
                val current = roster ?: return@run
                if (!active.get() || current.selected != tv.id || current.current?.host != tv.host) return@run
                if (host == null) {
                    retry()
                    return@run
                }
                val devices = current.devices.map { if (it.id == tv.id) it.copy(host = host) else it }
                roster = current.copy(devices = devices)
                connected()
            }
        }
        search()
        return AutoCloseable { active.set(false) }
    }

    private fun sync() {
        if (!visible || roster?.devices?.any { it.kind == "tv" } != true) {
            catalogPending = false
            return
        }
        catalogPending = true
        run(RemoteWorker.CATALOG, { catalog.refresh(false) }) {
            if (artworkVersion != it.fetched) RemoteMonitor.changed()
            artworkVersion = it.fetched
            val delay =
                if (it.updateFailed) 900000L
                else
                    (((it.fetched ?: 0.0) * 1000).toLong() + 86400000L - System.currentTimeMillis())
                        .coerceIn(1000L, 86400000L)
            main.postDelayed({ sync() }, delay)
        }
    }

    fun selectDevice(id: String) = updateRoster { select(id) }

    fun cycleRemote(next: Boolean) {
        // A gesture callback can outlive the roster that was shown when it was composed.
        roster?.adjacentRemote(next)?.let(::selectDevice)
    }

    fun setAutoDim(enabled: Boolean) {
        val current = roster ?: return
        if (current.autoDim != enabled) updateRoster { autoDim(enabled) }
    }

    fun setAutoDimLevel(level: Int) {
        val current = roster ?: return
        if (level in DarkRoom.LEVELS && current.autoDimLevel != level)
            updateRoster { autoDimLevel(level) }
    }

    fun setFullScreen(enabled: Boolean) {
        val current = roster ?: return
        if (current.fullScreen != enabled) updateRoster { fullScreen(enabled) }
    }

    fun setTvApps(id: String, enabled: Boolean) {
        val current = roster?.current ?: return
        if (current.id != id || current.kind != "tv" || current.appsEnabled == enabled) return
        updateRoster { tvApps.setEnabled(id, enabled) }
    }

    fun setChannels(id: String, show: Boolean) {
        val current = roster?.current ?: return
        if (current.id != id || current.kind != "tv" || current.showChannels == show) return
        updateRoster { channels(id, show) }
    }

    private fun updateRoster(action: RemoteBackend.() -> DeviceRoster) {
        if (switching) return
        dismiss()
        switching = true
        run(
            RemoteWorker.MUTATION,
            action,
            {
                switching = false
                message =
                    if (it is java.io.IOException) uiString(R.string.handset_save_failed)
                    else display(it.userMessage())
            },
        ) {
            switching = false
            accept(it)
        }
    }

    override fun leave() {
        super.leave()
        visible = false
        checkedTv = null
        catalogPending = false
        switching = false
    }
}
