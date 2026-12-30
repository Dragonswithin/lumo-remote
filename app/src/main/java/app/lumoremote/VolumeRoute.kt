/**
 * Validates and reads each TV’s volume destination. Existing rows without a choice use the sole
 * soundbar if available. Bluetooth temporarily uses the TV's own keys and meter. Sync requires
 * an explicit per-TV opt-in. In-memory JSON adapters only.
 * DeviceStore saves accepted changes and rejects stale device selections.
 */
package app.lumoremote

import java.util.concurrent.CancellationException
import org.json.JSONObject

internal enum class VolumeOutput {
    TV,
    SOUNDBAR,
    BOTH,
}

internal data class VolumeRoute(
    val output: VolumeOutput = VolumeOutput.TV,
    val barId: String? = null,
    val sync: Boolean = false,
    val share: Int = 50,
    val bluetooth: BluetoothVolume? = null,
) {
    val activeBarId
        get() = barId.takeUnless { output == VolumeOutput.TV }

    val keyOutput get() = if (bluetooth == BluetoothVolume.SOUNDBAR) VolumeOutput.SOUNDBAR else output
    val meterOutput get() = if (keyOutput == VolumeOutput.BOTH) VolumeOutput.SOUNDBAR else keyOutput
    val adjustable get() = bluetooth?.adjustable != false

    /** Only the paired TV receives Bluetooth keys. A CEC bar is reached through that TV. */
    fun forControl(viaBluetooth: Boolean, target: BluetoothVolume, pairedBar: String? = barId): VolumeRoute =
        if (viaBluetooth) VolumeRoute(
            barId = pairedBar.takeIf { target == BluetoothVolume.NONE },
            share = share,
            bluetooth = target,
        ) else this

    /** Keep every leg of a press, meter read or sync correction on its original transport.
     * A relative key already on its way to the TV follows the output playing at delivery. */
    fun transport(tv: Endpoint, current: () -> BluetoothRoute?, lan: DeviceTransport) =
        DeviceTransport { peer, method, path, body ->
            val control = current()
            if (bluetooth == null) {
                if (control?.viaBluetooth == true || control?.volumePending == true) throw CancellationException()
                lan.exchange(peer, method, path, body)
            } else {
                if (peer != tv || control == null || !adjustable || control.volume != bluetooth)
                    throw CancellationException()
                control.volumeExchange(method, path, body)
            }
        }
}

internal fun volumeRoute(state: JSONObject, tv: JSONObject): VolumeRoute {
    val bars = state.rows("devices").filter { it.string("kind") == "soundbar" }
    val share = tv.optInt("volume_share", state.optInt("tv_balance", 50)).coerceIn(0, 100)
    val choice = tv.string("volume_output")
    val selected =
        if (choice.isEmpty()) bars.singleOrNull()
        else bars.find { it.string("id") == tv.string("volume_bar") }
    val output =
        when {
            selected == null -> VolumeOutput.TV
            choice.isEmpty() -> VolumeOutput.SOUNDBAR
            else -> VolumeOutput.entries.find { it.name == choice } ?: VolumeOutput.TV
        }
    return VolumeRoute(
        output,
        selected?.getString("id"),
        output == VolumeOutput.BOTH && tv.optBoolean("volume_sync"),
        share,
    )
}

internal fun saveVolumeRoute(state: JSONObject, id: String, route: VolumeRoute) {
    val devices = state.rows("devices")
    val tv = devices.find { it.string("kind") == "tv" && it.string("id") == id }
    requireInput(tv != null) { Guidance(R.string.issue_select_tv) }
    requireInput(
        route.bluetooth == null && route.share in 0..100 && (!route.sync || route.output == VolumeOutput.BOTH)
    ) {
        Guidance(R.string.issue_sync_route)
    }
    requireInput(
        if (route.barId == null) route.output == VolumeOutput.TV
        else devices.any { it.string("kind") == "soundbar" && it.string("id") == route.barId }
    ) {
        Guidance(R.string.issue_volume_bar)
    }
    tv.put("volume_output", route.output.name)
        .put("volume_bar", route.barId)
        .put("volume_sync", route.sync)
        .put("volume_share", route.share)
    state.put("linked_volume", false)
}

/** Freeze a sole-bar default before a second bar makes its identity ambiguous. */
internal fun retainVolumeRoutes(state: JSONObject) {
    val rows = state.rows("devices")
    if (rows.count { it.string("kind") == "soundbar" } != 1) return
    for (tv in rows.filter { it.string("kind") == "tv" && !it.has("volume_output") }) {
        saveVolumeRoute(state, tv.getString("id"), volumeRoute(state, tv))
    }
}

internal fun clearVolumeRoutes(state: JSONObject, removedId: String) {
    val rows = state.rows("devices")
    val bars = rows.filter { it.string("kind") == "soundbar" }
    if (bars.none { it.string("id") == removedId }) return
    for (tv in rows.filter { it.string("kind") == "tv" }) {
        val route = volumeRoute(state, tv)
        val wouldAdoptRemainingBar = bars.size == 2 && tv.string("volume_output").isEmpty()
        if (route.barId != removedId && !wouldAdoptRemainingBar) continue
        // Never silently transfer a TV’s volume buttons to another room after removal.
        saveVolumeRoute(state, tv.getString("id"), VolumeRoute(share = route.share))
    }
}

internal data class SyncPreview(
    val television: VolumeReading,
    val bar: VolumeReading,
    val speakersOn: Boolean,
) {
    fun target(share: Int): Int? {
        val level = bar.level ?: return null
        if (!speakersOn || television.level == null) return null
        return volumeTarget(level, share, bar.maximum, television.maximum)
    }
}
