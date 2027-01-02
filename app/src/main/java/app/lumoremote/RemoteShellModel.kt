/**
 * Resolves remote changes from the current selection on the main thread. Workers load and save
 * DeviceStore pairing and handset preferences. TV shortcuts respect the local switch and wait for
 * a terms check. Missing firmware support retains the last known state. The same check reads the
 * TV's Google privacy opt-in, which casting needs. An unreachable remote or linked volume soundbar
 * gets a foreground address check. The TV's software identity is read for this visit only.
 * The shell reports storage errors.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.runtime.*
import java.util.concurrent.atomic.AtomicBoolean

internal class RemoteShellModel(app: Application) : RemoteScreenModel(app) {
    var roster by mutableStateOf<DeviceRoster?>(null)
        private set

    var switching by mutableStateOf(false)
        private set

    private var termsRequest = 0
    private var checkedTv by mutableStateOf<String?>(null)
    private var castRead by mutableStateOf<CastReading?>(null)
    private var softwareTicket = 0
    private var softwareChecked = false
    var lumoTv by mutableStateOf(false)
        private set

    /** A paired TV can switch back to its original firmware. Never save this with its model. */
    fun checkSoftware(tvId: String) {
        if (softwareChecked) return
        val ticket = ++softwareTicket
        softwareChecked = true
        run(RemoteWorker.READ, { device(tvId, "tv").reportsLumoTv() }, failed = {
            if (ticket == softwareTicket) softwareChecked = false
        }) {
            if (ticket == softwareTicket && roster?.selected == tvId) lumoTv = it
        }
    }

    private fun resetChecks() {
        termsRequest++
        checkedTv = null
        castRead = null
        softwareTicket++
        softwareChecked = false
        lumoTv = false
    }

    fun appsAvailable(tv: RemoteDevice) = checkedTv == tv.id && tv.appsAllowed

    /** Null until this TV has answered, so a page never reports a choice it hasn't read. */
    fun castReading(tv: RemoteDevice) = castRead?.takeIf { it.tv == tv.id }

    fun checkTerms(tvId: String) {
        val ticket = ++termsRequest
        run(
            RemoteWorker.READ,
            {
                val terms = tvApps.check(tvId)
                val cast = runCatching { CastReading(tvId, castSetup(tvId, terms).googleOptIn) }.getOrNull()
                val current = roster()
                val tv = current.activeTv
                val seen = if (tv?.id == tvId && !tv.appsAllowed && tv.homeInput == null) {
                    runCatching { tvHome.inputs(tvId) }
                    roster()
                } else current
                seen to cast
            },
            { if (ticket == termsRequest) message = display(it.userMessage()) },
        ) { (saved, cast) ->
            if (ticket == termsRequest && roster?.activeTv?.id == tvId) {
                if (cast != null) castRead = cast
                updateTerms(saved)
            }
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

    fun resume(ready: () -> Unit) {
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
        if (saved.selected != roster?.selected || saved.groupTarget != roster?.groupTarget) resetChecks()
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

    fun setPlacement(choice: RemotePlacement) {
        val current = roster ?: return
        if (current.placement != choice) updateRoster { placement(choice) }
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

    fun setShowChannels(show: Boolean) {
        val current = roster ?: return
        if (current.showChannels != show) updateRoster { channels(show) }
    }

    fun setPowerOnOpen(id: String, enabled: Boolean) {
        val current = roster?.current ?: return
        if (current.id == id && current.canEditPowerOnOpen && current.powerOnOpen != enabled)
            updateRoster { powerOnOpen(id, enabled) }
    }

    fun validWakeAddress(input: String) = SamsungProtocol.wakeAddress(input) != null

    fun setWakeAllowed(id: String, allowed: Boolean) {
        val current = roster?.current ?: return
        if (current.id != id || current.maker != DeviceMaker.SAMSUNG || current.wakeAllowed == allowed) return
        if (allowed && current.samsungWake == SamsungWake.MISSING) return
        updateRoster { allowSamsungWake(id, allowed) }
    }

    fun setWakeAddress(id: String, input: String?, saved: () -> Unit) {
        val current = roster?.current ?: return
        if (current.id != id || current.maker != DeviceMaker.SAMSUNG || current.samsungWake == SamsungWake.FROM_TV)
            return
        if (input != null && !validWakeAddress(input)) return
        updateRoster(saved) { saveSamsungWake(id, input) }
    }

    fun setPowerPartner(id: String, partner: String, linked: Boolean) {
        val current = roster?.current ?: return
        if (current.id == id && partner in current.powerWith != linked)
            updateRoster { powerPartner(id, partner, linked) }
    }

    /** The remote's own power checks show the result, so a device that stays off needs no message. */
    fun openDevices() {
        if (roster?.devices.orEmpty().any { it.powerOnOpen }) run(RemoteWorker.MUTATION, { openDevices() }, {})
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
        resetChecks()
        switching = false
    }
}
