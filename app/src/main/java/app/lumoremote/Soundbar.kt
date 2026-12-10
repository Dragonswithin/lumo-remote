/**
 * Reads and modifies soundbar inputs, audio and Wi-Fi on workers. Firmware errors propagate.
 * Passwords are transient.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray

internal data class BarConnection(val link: String, val status: String, val ssid: String)

internal data class BarStatus(
    val input: String,
    val inputs: List<String>,
    val controls: Map<String, MenuEntry>,
)

internal data class BarWifi(val connection: BarConnection, val hotspot: String)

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

    private fun wifi(name: String) = device.value(BAR_AUDIO + "network/" + name)

    fun connection(): BarConnection {
        val link = wifi("connection_type").toString()
        return BarConnection(
            link,
            wifi("connection_status").toString(),
            if (link.equals("ethernet", true)) "" else wifi("current_ssid_name").toString(),
        )
    }

    fun wifiStatus() =
        BarWifi(
            connection(),
            device.value(BAR_AUDIO + "cast/soft_ap_status").toString().lowercase().takeIf {
                it in listOf("on", "off")
            } ?: "unknown",
        )

    private fun wifiAction(path: String) {
        val endpoint = BAR_AUDIO + path
        val item = device.leaf(endpoint)
        require(
            item.string("CNAME") == path.substringAfterLast('/') &&
                item.string("TYPE") == "T_ACTION_V1" &&
                writable(item)
        ) {
            "The soundbar does not offer that action right now."
        }
        device.modify(endpoint, item, item.get("VALUE"), "ACTION")
    }

    fun hotspot(action: String): BarWifi {
        wifiAction(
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

    private fun accessPoints() = (wifi("wireless_access_points") as JSONArray).rows()

    fun scan(): List<String> {
        wifiAction("network/start_ap_search")
        try {
            Thread.sleep(4000)
        } finally {
            wifiAction("network/stop_ap_search")
        }
        return accessPoints()
            .map { it.string("NAME") }
            .filter(String::isNotEmpty)
            .distinct()
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    fun join(ssid: String, password: String) {
        require(ssid.toByteArray().size in 1..32 && password.toByteArray().size <= 128) {
            "Check the Wi-Fi network name and password."
        }
        fun modify(name: String, value: Any) {
            val path = BAR_AUDIO + "network/" + name
            val item = device.leaf(path)
            require(item.string("CNAME") == name && !item.flag("READONLY")) {
                "This firmware does not offer this Wi-Fi setup step."
            }
            try {
                device.modify(path, item, value)
            } catch (e: IOException) {
                if (name != "set_wifi_password") throw e
            }
        }
        wifiAction("network/start_ap_search")
        try {
            val matches = accessPoints().filter { it.string("NAME") == ssid }
            require(matches.isNotEmpty()) { "The network is no longer visible to the soundbar." }
            val security = matches.map { it.string("EM").uppercase() }.toSet()
            val open = setOf("NONE", "WEP/NONE")
            require(security.size == 1 || security.intersect(open).isEmpty()) {
                "Both open and secured networks use this name. Choose a distinct network."
            }
            require(password.isEmpty() == security.all { it in open }) {
                "Check the network password. Open networks use a blank password."
            }
            modify("current_access_point", JSONArray().put(json("NAME" to ssid)))
            modify("set_wifi_password", password)
        } catch (e: RemoteException) {
            if (e.message != "Device returned NET_WIFI_ALREADY_CONNECTED.")
                error("Soundbar rejected Wi-Fi setup. Check the network and password.")
        } finally {
            runCatching { wifiAction("network/stop_ap_search") }
        }
    }
}
