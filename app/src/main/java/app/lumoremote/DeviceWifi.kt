/**
 * Reads and provisions SmartCast Wi-Fi on the setup worker. Credentials are sent only through the
 * supplied pinned device. Passwords are transient. Firmware and network errors reach setup.
 */
package app.lumoremote

import java.io.IOException
import javax.net.ssl.SSLException
import org.json.JSONArray

internal enum class WifiDevice(val label: String, val root: String) {
    TV("TV", "tv_settings"),
    SOUNDBAR("soundbar", "audio_settings"),
}

internal data class WifiConnection(val link: String, val status: String, val ssid: String)

internal class DeviceWifi(private val device: Device, private val type: WifiDevice) {
    private val networkPath = "/menu_native/dynamic/${type.root}/network/"

    private fun wifi(name: String) = device.value(networkPath + name)

    fun connection(): WifiConnection {
        val link = wifi("connection_type").toString()
        return WifiConnection(
            link,
            wifi("connection_status").toString(),
            if (link.equals("ethernet", true)) "" else wifi("current_ssid_name").toString(),
        )
    }

    private fun accessPoints() = (wifi("wireless_access_points") as JSONArray).rows()

    fun scan(): List<String> {
        device.wifiAction(networkPath + "start_ap_search")
        try {
            Thread.sleep(4000)
        } finally {
            device.wifiAction(networkPath + "stop_ap_search")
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
            val path = networkPath + name
            val item = device.leaf(path)
            require(item.string("CNAME") == name && !item.flag("READONLY")) {
                "This firmware does not offer this Wi-Fi setup step."
            }
            try {
                device.modify(path, item, value)
            } catch (e: IOException) {
                if (name != "set_wifi_password" || e is SSLException) throw e
            }
        }
        device.wifiAction(networkPath + "start_ap_search")
        try {
            val matches = accessPoints().filter { it.string("NAME") == ssid }
            require(matches.isNotEmpty()) {
                "The network is no longer visible to the ${type.label}."
            }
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
                error("The ${type.label} rejected Wi-Fi setup. Check the network and password.")
        } finally {
            runCatching { device.wifiAction(networkPath + "stop_ap_search") }
        }
    }
}

internal fun Device.wifiAction(endpoint: String) {
    val item = leaf(endpoint)
    require(
        item.string("CNAME") == endpoint.substringAfterLast('/') &&
            item.string("TYPE") == "T_ACTION_V1" &&
            writable(item)
    ) {
        "This device does not offer that action right now."
    }
    modify(endpoint, item, item.get("VALUE"), "ACTION")
}
