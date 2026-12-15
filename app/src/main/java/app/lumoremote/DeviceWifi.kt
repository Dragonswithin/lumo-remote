/**
 * Reads and provisions SmartCast Wi-Fi on the setup worker. Credentials are sent only through the
 * supplied pinned device. Passwords are transient. Firmware and network errors reach setup.
 */
package app.lumoremote

import java.io.IOException
import javax.net.ssl.SSLException
import org.json.JSONArray

internal enum class WifiDevice(val kind: String, val label: Guidance, val root: String, val genericModel: String) {
    TV("tv", Guidance(R.string.device_tv), "tv_settings", "SmartCast TV"),
    SOUNDBAR("soundbar", Guidance(R.string.nearby_soundbar), "audio_settings", "SmartCast soundbar"),
}

internal data class WifiConnection(val link: String, val status: String, val ssid: String)

internal enum class WifiSecurity {
    OPEN,
    SECURED,
    UNKNOWN,
    CONFLICT,
}

internal data class HomeNetwork(val name: String, val security: WifiSecurity)

internal fun homeNetworks(points: List<org.json.JSONObject>): List<HomeNetwork> =
    points
        .groupBy { it.string("NAME") }
        .filterKeys { it.isNotBlank() && it.toByteArray().size <= 32 }
        .map { (name, radios) ->
            val modes = radios.map { it.string("EM").uppercase() }.toSet()
            val open = modes.count { it == "NONE" || it == "WEP/NONE" }
            val security =
                when {
                    open == modes.size -> WifiSecurity.OPEN
                    open > 0 -> WifiSecurity.CONFLICT
                    "" in modes -> WifiSecurity.UNKNOWN
                    else -> WifiSecurity.SECURED
                }
            HomeNetwork(name, security)
        }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

internal fun HomeNetwork.checkPassword(password: String) {
    requireInput(password.toByteArray().size <= 128) {
        Guidance(R.string.issue_wifi_password_length)
    }
    when (security) {
        WifiSecurity.CONFLICT -> invalidInput(Guidance(R.string.issue_ambiguous_wifi))
        WifiSecurity.OPEN ->
            requireInput(password.isEmpty()) { Guidance(R.string.issue_wifi_now_open) }
        WifiSecurity.SECURED ->
            requireInput(password.isNotEmpty()) { Guidance(R.string.issue_wifi_password) }
        WifiSecurity.UNKNOWN -> Unit
    }
}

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

    fun scan(): List<HomeNetwork> {
        device.wifiAction(networkPath + "start_ap_search")
        try {
            Thread.sleep(4000)
        } finally {
            device.wifiAction(networkPath + "stop_ap_search")
        }
        return homeNetworks(accessPoints().toList())
    }

    fun join(ssid: String, password: String) {
        requireInput(ssid.toByteArray().size in 1..32 && password.toByteArray().size <= 128) {
            Guidance(R.string.issue_wifi_credentials)
        }
        fun modify(name: String, value: Any) {
            val path = networkPath + name
            val item = device.leaf(path)
            requireInput(item.string("CNAME") == name && !item.flag("READONLY")) {
                Guidance(R.string.issue_unsupported_wifi)
            }
            try {
                device.modify(path, item, value)
            } catch (e: IOException) {
                if (name != "set_wifi_password" || e is SSLException) throw e
            }
        }
        device.wifiAction(networkPath + "start_ap_search")
        try {
            val network =
                homeNetworks(accessPoints().toList()).singleOrNull { it.name == ssid }
                    ?: unavailable(guidance(R.string.issue_network_missing, type.label))
            network.checkPassword(password)
            modify("current_access_point", JSONArray().put(json("NAME" to ssid)))
            modify("set_wifi_password", password)
        } catch (e: RemoteException) {
            if (e.result != "NET_WIFI_ALREADY_CONNECTED")
                unavailable(guidance(R.string.issue_wifi_rejected, type.label))
        } finally {
            runCatching { device.wifiAction(networkPath + "stop_ap_search") }
        }
    }
}

internal fun Device.wifiAction(endpoint: String) {
    val item = leaf(endpoint)
    requireInput(
        item.string("CNAME") == endpoint.substringAfterLast('/') &&
            item.string("TYPE") == "T_ACTION_V1" &&
            writable(item)
    ) {
        Guidance(R.string.issue_unsupported_device_action)
    }
    modify(endpoint, item, item.get("VALUE"), "ACTION")
}
