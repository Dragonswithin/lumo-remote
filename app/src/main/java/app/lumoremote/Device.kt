/**
 * Device identities for every maker, and SmartCast wire requests. A TV of another maker is refused
 * a SmartCast connection. Calls block on a worker and propagate transport or device errors. No
 * state is persisted here.
 */
package app.lumoremote

import java.util.concurrent.CancellationException
import org.json.JSONObject

/** Whose protocol a device speaks. It is saved as [saved], and a missing value means Vizio. */
enum class DeviceMaker(val saved: String) {
    VIZIO("vizio"),
    SAMSUNG("samsung");

    companion object {
        fun saved(value: String) = entries.firstOrNull { it.saved == value.ifEmpty { VIZIO.saved } }
    }
}

data class Endpoint(
    val host: String,
    val port: Int,
    val pin: String? = null,
    val auth: String? = null,
    val maker: DeviceMaker = DeviceMaker.VIZIO,
)

/**
 * The saved host of a TV that was set up over Bluetooth and has not been met on the home network.
 * A blank host would make earlier app versions reject every saved remote. They accept this one,
 * find no route to it and can still learn the real address from the certificate and serial number.
 */
internal const val NO_ADDRESS = "0.0.0.0"

/** Bluetooth needs no network address, but a saved one must belong to a home network. */
internal fun Endpoint.reachesLumo() = maker == DeviceMaker.VIZIO && (host == NO_ADDRESS || isLanIpv4(host))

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
    val maker
        get() = endpoint.maker

    /**
     * A SmartCast connection. Another maker's TV gets an error here, so a control that was never
     * taught about it fails visibly and sends nothing.
     */
    fun connect(transport: DeviceTransport): Device {
        if (maker != DeviceMaker.VIZIO) unavailable(Guidance(R.string.issue_needs_smartcast))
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
            val maker = DeviceMaker.saved(row.string("maker"))
            requireInput(maker != null && (kind == "tv" || maker == DeviceMaker.VIZIO)) {
                Guidance(R.string.issue_unknown_device)
            }
            return PairedDevice(
                row.getString("id"),
                kind,
                row.string("model"),
                Endpoint(
                    row.getString("host"),
                    row.optInt(
                        "port",
                        when {
                            kind == "soundbar" -> 9000
                            maker == DeviceMaker.SAMSUNG -> SamsungProtocol.PORT
                            else -> 7345
                        },
                    ),
                    row.string("pin").ifEmpty { null },
                    if (kind == "tv") row.string("auth").ifEmpty { null } else null,
                    maker,
                ),
            )
        }
    }
}
