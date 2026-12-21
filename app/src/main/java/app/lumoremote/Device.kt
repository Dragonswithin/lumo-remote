/**
 * Device identities and SmartCast wire requests. Calls block on a worker and propagate transport or
 * device errors. No state is persisted here.
 */
package app.lumoremote

import java.util.concurrent.CancellationException
import org.json.JSONObject

data class Endpoint(
    val host: String,
    val port: Int,
    val pin: String? = null,
    val auth: String? = null,
)

data class DeviceReply(val data: JSONObject, val pin: String)

internal fun interface DeviceTransport {
    fun exchange(device: Endpoint, method: String, path: String, body: JSONObject?): DeviceReply
}

/** A read already on the wire may finish. The next exchange must still belong to this screen or job. */
internal fun DeviceTransport.whileActive(active: () -> Boolean) = DeviceTransport { peer, method, path, body ->
    if (!active()) throw CancellationException()
    exchange(peer, method, path, body)
}

internal enum class DevicePower {
    ON,
    OFF,
    UNKNOWN,
}

internal class Device(private val network: DeviceTransport, val peer: Endpoint) {
    fun whileActive(active: () -> Boolean) = Device(network.whileActive(active), peer)

    fun get(path: String) = network.exchange(peer, "GET", path, null).data

    fun put(path: String, body: JSONObject) = network.exchange(peer, "PUT", path, body).data

    fun leaf(path: String) = get(path).firstItem()

    fun value(path: String) = leaf(path).get("VALUE")

    fun modify(path: String, item: JSONObject, value: Any, request: String = "MODIFY") =
        put(path, json("REQUEST" to request, "HASHVAL" to item.get("HASHVAL"), "VALUE" to value))

    @JvmOverloads
    fun requirePower(type: WifiDevice = WifiDevice.TV) {
        val tv = type == WifiDevice.TV
        when (power()) {
            DevicePower.ON -> Unit
            DevicePower.OFF -> unavailable(Guidance(if (tv) R.string.issue_tv_off else R.string.bar_standby))
            DevicePower.UNKNOWN ->
                unavailable(Guidance(if (tv) R.string.issue_tv_power else R.string.bar_unknown_power))
        }
    }

    fun power() =
        when (
            get("/state/device/power_mode")
                .items()
                .find { it.string("CNAME") == "power_mode" }
                ?.string("VALUE")
        ) {
            "0" -> DevicePower.OFF
            "1" -> DevicePower.ON
            else -> DevicePower.UNKNOWN
        }
}

internal data class PairedDevice(
    val id: String,
    val kind: String,
    val model: String,
    val endpoint: Endpoint,
) {
    fun connect(transport: DeviceTransport): Device {
        requireInput(
            !endpoint.pin.isNullOrBlank() && (kind != "tv" || !endpoint.auth.isNullOrBlank())
        ) {
            Guidance(R.string.issue_pair_device)
        }
        return Device(transport, endpoint)
    }

    companion object {
        fun read(row: JSONObject): PairedDevice {
            val kind = row.getString("kind")
            requireInput(kind in setOf("tv", "soundbar")) {
                Guidance(R.string.issue_unknown_device)
            }
            return PairedDevice(
                row.getString("id"),
                kind,
                row.string("model"),
                Endpoint(
                    row.getString("host"),
                    row.optInt("port", if (kind == "tv") 7345 else 9000),
                    row.string("pin").ifEmpty { null },
                    if (kind == "tv") row.string("auth").ifEmpty { null } else null,
                ),
            )
        }
    }
}
