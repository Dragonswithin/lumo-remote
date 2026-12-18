/**
 * Reads and provisions the selected device’s home Wi-Fi and setup broadcast on workers. Credentials
 * go only to the pinned device and are never stored here. Each action is sent at most once. A missing
 * broadcast reading disables the control until a fresh read succeeds. TV network selection checks
 * for a usable search command without starting a scan.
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

internal data class SetupWifiStatus(
    val hotspot: Boolean?,
    val connection: WifiConnection?,
    val canChange: Boolean,
    val canChangeNetwork: Boolean,
)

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
    private val startSearch = networkPath + "start_ap_search"
    private val broadcast = "/menu_native/dynamic/${type.root}/cast/"

    private fun wifi(name: String) = device.value(networkPath + name)

    fun connection(): WifiConnection {
        val link = wifi("connection_type").toString()
        return WifiConnection(
            link,
            wifi("connection_status").toString(),
            if (link.equals("ethernet", true)) "" else wifi("current_ssid_name").toString(),
        )
    }

    // Internet access and the home link do not tell us if the setup network is broadcasting.
    private fun hotspot(): Boolean? {
        val field = device.leaf(broadcast + "soft_ap_status")
        if (field.has("CNAME") && field.string("CNAME") != "soft_ap_status") return null
        return when (field.string("VALUE").trim().lowercase()) {
            "on" -> true
            "off" -> false
            else -> null
        }
    }

    private fun action(enable: Boolean) = broadcast + if (enable) "start_soft_ap" else "stop_soft_ap"

    private fun status(active: Boolean?): SetupWifiStatus {
        val supported = active != null && runCatching { device.wifiCommand(action(!active)) }.isSuccess
        // Soundbar setup starts with rediscovery. The TV wizard starts a search on this TV.
        val changeNetwork = type == WifiDevice.SOUNDBAR || runCatching { device.wifiCommand(startSearch) }.isSuccess
        return SetupWifiStatus(active, runCatching { connection() }.getOrNull(), supported, changeNetwork)
    }

    fun wifiStatus() = status(runCatching { hotspot() }.getOrNull())

    /** One status read per check. Refresh the available action only when the state changes. */
    fun checkBroadcast(previous: SetupWifiStatus): SetupWifiStatus {
        val active = runCatching { hotspot() }.getOrNull()
        return when (active) {
            previous.hotspot -> previous
            null -> previous.copy(hotspot = null, canChange = false)
            else -> status(active)
        }
    }

    fun setHotspot(enabled: Boolean): SetupWifiStatus {
        // The broadcast may have expired during confirmation. Never toggle or resend a request.
        val current = requireInputValue(hotspot()) { Guidance(R.string.label_wifi_unknown) }
        if (current == enabled) return status(current)
        device.wifiAction(action(enabled), canDisconnect = true)
        return wifiStatus()
    }

    private fun accessPoints() = (wifi("wireless_access_points") as JSONArray).rows()

    fun scan(): List<HomeNetwork> {
        device.wifiAction(startSearch)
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
        device.wifiAction(startSearch)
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

private fun Device.wifiCommand(endpoint: String): org.json.JSONObject {
    val item = leaf(endpoint)
    requireInput(
        item.string("CNAME") == endpoint.substringAfterLast('/') &&
            item.string("TYPE") == "T_ACTION_V1" &&
            writable(item) && !item.isNull("HASHVAL") && !item.isNull("VALUE")
    ) {
        Guidance(R.string.issue_unsupported_device_action)
    }
    return item
}

private fun Device.wifiAction(endpoint: String, canDisconnect: Boolean = false) {
    val item = wifiCommand(endpoint)
    try {
        modify(endpoint, item, item.get("VALUE"), "ACTION")
    } catch (e: IOException) {
        // A setup broadcast can disappear before the reply. Only read back from here.
        if (!canDisconnect || e is SSLException) throw e
    }
}
