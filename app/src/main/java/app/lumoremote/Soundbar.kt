/**
 * Reads and modifies soundbar inputs, audio and hotspot state on workers. Firmware errors
 * propagate. Nothing is persisted here.
 */
package app.lumoremote

internal data class BarStatus(
    val input: String,
    val inputs: List<String>,
    val controls: Map<String, MenuEntry>,
)

internal data class BarWifi(val connection: WifiConnection, val hotspot: String)

internal class Soundbar(private val device: Device) {
    private fun inputs() =
        device
            .get("/menu_native/static/audio_settings/input")
            .items()
            .filter { it.string("CNAME") != "current_input" }
            .map { it.string("NAME") }
            .filter(String::isNotEmpty)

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

    fun input(label: String): Boolean {
        val names = inputs()
        val match =
            names.find { it.equals(label, true) }
                ?: error("Choose a soundbar input: ${names.joinToString()}.")
        val current = device.leaf(BAR_INPUT)
        if (current.opt("VALUE") != match) device.modify(BAR_INPUT, current, match)
        val observed = device.value(BAR_INPUT)
        return observed == match
    }

    fun wifiStatus() =
        BarWifi(
            DeviceWifi(device, WifiDevice.SOUNDBAR).connection(),
            device.value(BAR_AUDIO + "cast/soft_ap_status").toString().lowercase().takeIf {
                it in listOf("on", "off")
            } ?: "unknown",
        )

    fun hotspot(action: String): BarWifi {
        device.wifiAction(
            BAR_AUDIO +
                when (action) {
                    "hotspot-on" -> "cast/start_soft_ap"
                    "hotspot-off" -> "cast/stop_soft_ap"
                    else -> error("Unknown soundbar Wi-Fi control.")
                }
        )
        repeat(6) {
            val status = wifiStatus()
            if (status.hotspot == action.removePrefix("hotspot-")) return status
            if (it < 5) Thread.sleep(500)
        }
        error("The soundbar did not report the requested hotspot state.")
    }
}
