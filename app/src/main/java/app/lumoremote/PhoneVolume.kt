/**
 * Resolves the phone's hardware volume buttons to a unique paired TV and its exact output.
 * Worker-only calls never persist inputs. Every poll fetches the TV's own full list. Missing
 * routes yield no target. Bluetooth uses the TV's keys and meter. Stale commands and readings
 * are rejected before further I/O, including when the link changes.
 */
package app.lumoremote

import org.json.JSONObject

internal data class PhoneVolumeTarget(
    val tv: PairedDevice,
    val bar: PairedDevice?,
    val route: VolumeRoute,
    val group: DeviceGroup?,
    val tvPairing: String,
    val barPairing: String?,
    val bluetooth: Boolean = false,
) {
    override fun toString() = "PhoneVolumeTarget"
}

internal fun DeviceRoster.phoneRoute(): VolumeRoute? {
    val tv = activeTv ?: return null
    val route = tv.volume ?: return null
    if (route.output == VolumeOutput.TV) return route
    val bar = devices.singleOrNull { it.id == route.activeBarId && it.kind == "soundbar" } ?: return null
    if (groupTarget?.members?.contains(bar.id) == false) return null
    // Continuous sync only runs on the individual TV remote. In a group, step both selected outputs.
    return if (groupTarget != null && route.sync) route.copy(sync = false) else route
}

internal class PhoneVolume(
    private val store: DeviceStore,
    private val network: DeviceTransport,
    private val controls: VolumeControls,
    private val viaBluetooth: (Endpoint) -> Boolean = { false },
) {
    fun target(state: JSONObject = store.snapshot()): PhoneVolumeTarget? {
        val roster = publicDevices(state)
        val id = roster.activeTv?.id ?: return null
        fun record(id: String): JSONObject = state.rows("devices").single { it.string("id") == id }
        val tv = record(id)
        val paired = PairedDevice.read(tv)
        val bluetooth = viaBluetooth(paired.endpoint)
        val route = roster.phoneRoute()?.forControl(bluetooth) ?: return null
        val bar = route.activeBarId?.let(::record)
        return PhoneVolumeTarget(
            paired, bar?.let(PairedDevice::read), route, roster.groupTarget,
            tv.string(BACKUP_PAIR), bar?.string(BACKUP_PAIR), bluetooth,
        )
    }

    fun showingApp(expected: PhoneVolumeTarget, transport: DeviceTransport = network): Boolean {
        val revision = store.revision
        if (target() != expected) return false
        val tv = expected.tv.connect(transport)
        val power = tv.power()
        return power == DevicePower.ON && revision == store.revision &&
            volumeKeysApply(power, tv.inputs()) && revision == store.revision &&
            expected.bluetooth == viaBluetooth(expected.tv.endpoint)
    }

    private fun checked(expected: PhoneVolumeTarget, active: () -> Boolean) =
        DeviceTransport { peer, method, path, body ->
            requireInput(active() && target() == expected) { Guidance(R.string.issue_remote_changed) }
            network.exchange(peer, method, path, body)
        }

    fun press(expected: PhoneVolumeTarget, action: String, active: () -> Boolean): VolumeResult {
        val net = checked(expected, active)
        return controls.adjust(action, expected.tv.connect(net), expected.bar?.connect(net), false, expected.route)
    }

    fun level(expected: PhoneVolumeTarget, active: () -> Boolean): VolumeReading? {
        val reading = (expected.bar ?: expected.tv).readVolume(checked(expected, active))
        return if (active() && target() == expected) reading else null
    }
}
