/**
 * Device identities and SmartCast wire requests. Calls block on a worker and propagate transport or
 * device errors. No state is persisted here.
 */
package app.lumoremote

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

internal class Device(private val network: DeviceTransport, val peer: Endpoint) {
    fun get(path: String) = network.exchange(peer, "GET", path, null).data

    fun put(path: String, body: JSONObject) = network.exchange(peer, "PUT", path, body).data

    fun leaf(path: String) = get(path).firstItem()

    fun value(path: String) = leaf(path).get("VALUE")

    fun modify(path: String, item: JSONObject, value: Any, request: String = "MODIFY") =
        put(path, json("REQUEST" to request, "HASHVAL" to item.get("HASHVAL"), "VALUE" to value))

    fun requirePower() {
        require(!runCatching { power() == "off" }.getOrDefault(false)) {
            "The TV is off. Turn it on first."
        }
    }

    fun power() =
        when (
            get("/state/device/power_mode")
                .items()
                .find { it.string("CNAME") == "power_mode" }
                ?.string("VALUE")
        ) {
            "0" -> "off"
            "1" -> "on"
            else -> "unknown"
        }
}

internal data class PairedDevice(
    val id: String,
    val kind: String,
    val model: String,
    val endpoint: Endpoint,
) {
    fun connect(transport: DeviceTransport): Device {
        require(!endpoint.pin.isNullOrBlank() && (kind != "tv" || !endpoint.auth.isNullOrBlank())) {
            "Pair this device before sending a command."
        }
        return Device(transport, endpoint)
    }

    companion object {
        fun read(row: JSONObject): PairedDevice {
            val kind = row.getString("kind")
            require(kind in setOf("tv", "soundbar")) { "Unknown device." }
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
