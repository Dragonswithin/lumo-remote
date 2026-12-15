/**
 * Reads and modifies soundbar inputs, audio and hotspot state on workers. Firmware errors
 * propagate. Nothing is persisted here.
 */
package app.lumoremote

internal data class BarInput(val id: String, val source: String, val name: String) {
    val label = if (name.isBlank() || name == source) source else "$name · $source"
}

internal data class BarStatus(
    val input: String,
    val inputs: List<BarInput>,
    val controls: Map<String, MenuEntry>,
) {
    val selected = inputs.singleOrNull { it.source == input } ?: inputs.singleOrNull { it.name == input && input != "" }
    val inputLabel = selected?.label ?: input
}

internal data class BarWifi(val hotspot: Boolean?, val connection: WifiConnection?)

internal class Soundbar(private val device: Device) {
    private fun inputs(): List<BarInput> {
        fun read(path: String) = device.get(path).items().mapNotNull {
            val id = it.string("CNAME")
            val source = it.string("NAME")
            if (id.isEmpty() || id == "current_input" || !safeDeviceText(source)) return@mapNotNull null
            val name = it.optJSONObject("VALUE")?.string("NAME")?.takeIf(::safeDeviceText).orEmpty()
            BarInput(id, source, name)
        }
        val live = try {
            read(BAR_AUDIO + "input")
        } catch (_: RemoteException) {
            emptyList()
        }
        return live.ifEmpty { read("/menu_native/static/audio_settings/input") }
    }

    fun status(): BarStatus {
        val menu = Menus(device, "soundbar")
        val controls =
            menu
                .items("audio")
                .mapNotNull { (name, item) ->
                    if (name !in barSettings || item.live == null) return@mapNotNull null
                    val desc =
                        menu.describe("audio", name, item)
                            ?: MenuEntry(
                                name,
                                item.wire.string("NAME").ifEmpty { name },
                                writable(item.wire),
                                ControlKind.INFO,
                                item.wire.string("VALUE").takeIf(String::isNotEmpty),
                            )
                    name to desc
                }
                .toMap()
        return BarStatus(device.value(BAR_INPUT).toString(), inputs(), controls)
    }

    fun input(id: String): Boolean {
        // Selecting a port uses its original firmware label even when the user renamed it.
        val match = inputs().singleOrNull { it.id == id }?.source ?: unavailable(Guidance(R.string.issue_bar_input))
        val current = device.leaf(BAR_INPUT)
        if (current.opt("VALUE") != match) device.modify(BAR_INPUT, current, match)
        val observed = device.value(BAR_INPUT)
        return observed == match
    }

    private fun hotspot() = when (device.value(BAR_AUDIO + "cast/soft_ap_status").toString().lowercase()) {
        "on" -> true
        "off" -> false
        else -> null
    }

    private fun wifiStatus(active: Boolean?) =
        BarWifi(active, runCatching { DeviceWifi(device, WifiDevice.SOUNDBAR).connection() }.getOrNull())

    fun wifiStatus() = wifiStatus(hotspot())

    fun setHotspot(enabled: Boolean): BarWifi {
        // The broadcast can expire while the confirmation is open. Never toggle a stale value.
        val current = requireInputValue(hotspot()) { Guidance(R.string.label_wifi_unknown) }
        if (current == enabled) return wifiStatus(current)
        device.wifiAction(BAR_AUDIO + if (enabled) "cast/start_soft_ap" else "cast/stop_soft_ap")
        repeat(6) {
            if (hotspot() == enabled) return wifiStatus(enabled)
            if (it < 5) Thread.sleep(500)
        }
        unavailable(Guidance(R.string.issue_hotspot_unconfirmed))
    }
}
