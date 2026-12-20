/**
 * Resolves remote changes from the current selection on the main thread. Workers load and save
 * DeviceStore pairing and handset preferences and refresh the catalog while visible. TV shortcuts
 * respect the local switch and wait for a terms check. Missing firmware support retains the last
 * known state. An unreachable remote or linked volume soundbar gets a foreground address
 * check. The shell reports storage errors.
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
        if (saved.selected != roster?.selected || saved.groupTarget != roster?.groupTarget) {
            termsRequest++
            checkedTv = null
        }
        roster = saved
        for (row in listOfNotNull(saved.current, saved.volumeBar)) {
            if (!row.needsIdentity || !identified.add(row.id)) continue
            run(RemoteWorker.READ, { identify(row.id) }, { identified.remove(row.id) }) { result ->
                val learned = result.devices.find { it.id == row.id } ?: return@run
                val current = roster ?: return@run
                // An independent lookup can finish while the other device changes address.
                roster = current.copy(devices = current.devices.map {
                    if (it == row) it.copy(model = learned.model, needsIdentity = learned.needsIdentity) else it
                })
            }
        }
        if (saved.devices.any { it.kind == "tv" } && !catalogPending) sync()
    }

    fun findMovedDevice(selected: String, row: RemoteDevice, connected: () -> Unit): AutoCloseable {
        val active = AtomicBoolean(true)
        var attempts = 0
        lateinit var search: Runnable
        search = Runnable {
            if (!active.get()) return@Runnable
            fun retry() {
                // Wi-Fi can drop several seconds before the Ethernet lease is ready.
                val delay = when (attempts++) {
                    0 -> 3000L
                    1 -> 8000L
                    else -> 30_000L
                }
                if (active.get()) main.postDelayed(search, delay)
            }
            run(
                // A slow or disconnected peer must not hold the interactive pairing queue.
                RemoteWorker.READ,
                { reconnectDevice(selected, row, active::get) },
                { retry() },
            ) { host ->
                val current = roster ?: return@run
                if (!active.get() || current.selected != selected) return@run
                if (current.devices.none { it.id == row.id && it.host == row.host }) return@run
                if (host == null) {
                    retry()
                    return@run
                }
                val devices = current.devices.map { if (it.id == row.id) it.copy(host = host) else it }
                roster = current.copy(devices = devices)
                connected()
            }
        }
        search.run()
        return AutoCloseable {
            active.set(false)
            main.removeCallbacks(search)
        }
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

    fun setAppearance(choice: RemoteAppearance) {
        val current = roster ?: return
        if (current.appearance != choice) updateRoster { appearance(choice) }
    }

    fun setShowAllDevices(enabled: Boolean) {
        val current = roster ?: return
        if (current.showAllDevices != enabled) updateRoster { showAllDevices(enabled) }
    }

    fun selectGroup(id: String) = updateRoster { changeGroups { chooseGroup(id) } }

    fun editGroup(original: DeviceGroup?, name: String, members: Set<String>, saved: () -> Unit) =
        updateRoster(saved) { changeGroups { saveGroup(original, name, members) } }

    fun removeGroup(group: DeviceGroup) = updateRoster { changeGroups { deleteGroup(group) } }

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

    fun setReturnLastInput(id: String, enabled: Boolean) {
        val current = roster?.current ?: return
        if (current.id != id || current.kind != "tv" || current.returnLastInput == enabled) return
        updateRoster { returnLastInput(id, enabled) }
    }

    private fun updateRoster(saved: () -> Unit = {}, action: RemoteBackend.() -> DeviceRoster) {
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
            saved()
        }
    }

    override fun leave() {
        super.leave()
        identified.clear()
        visible = false
        checkedTv = null
        catalogPending = false
        switching = false
    }
}
