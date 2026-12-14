/**
 * Resolves LAN setup candidates and inspects device identity on workers. Reads a snapshot only.
 * Discovery never sends a TV token. Unverified candidates can be paired, but never open a saved
 * remote directly. Explicit device checks propagate network, certificate and device errors.
 */
package app.lumoremote

import org.json.JSONObject

internal fun SetupNetwork.discoverDevices(kind: String) =
    discover(if (kind == "tv") "_viziocast._tcp." else "_googlecast._tcp.")

/** Check a saved certificate and device identity without sending a TV token or starting pairing. */
internal fun SetupNetwork.nearby(kind: String, state: JSONObject): List<SetupCandidate> {
    val saved = state.rows("devices").filter { it.string("kind") == kind }
    val type = if (kind == "tv") WifiDevice.TV else WifiDevice.SOUNDBAR
    return discoverDevices(kind)
        .filter { isLanIpv4(it.host) }
        .map { found ->
            val row = saved.singleOrNull { it.string("host") == found.host }
            val verified =
                row?.let {
                    runCatching {
                            val endpoint = PairedDevice.read(row).endpoint.copy(auth = null)
                            require(!endpoint.pin.isNullOrBlank())
                            val (peer, info) = inspectDevice(endpoint, type)
                            val identity =
                                json(
                                    "host" to found.host,
                                    "pin" to peer.peer.pin,
                                    "serial" to serial(info),
                                )
                            matching(state, kind, identity)?.getString("id")
                        }
                        .getOrNull()
                }
            SetupCandidate(found.host, found.name, verified)
        }
}

internal fun SetupNetwork.barModel(info: JSONObject, host: String, hint: String = ""): String {
    val advertised =
        if (
            hint.isEmpty() &&
                info.string("MODEL_NAME").isEmpty() &&
                info.optJSONObject("SYSTEM_INFO")?.string("MODEL_NAME").isNullOrEmpty()
        )
            runCatching { discoverDevices("soundbar").find { it.host == host }?.name }
                .getOrNull()
                .orEmpty()
        else hint
    return model(info, advertised)
}

internal fun DeviceTransport.inspectDevice(
    peer: Endpoint,
    type: WifiDevice,
): Pair<Device, JSONObject> {
    val reply = exchange(peer, "GET", INFO, null)
    val info = reply.data.firstItem().getJSONObject("VALUE")
    requireInput(info.string("SETTINGS_ROOT") == type.root) {
        guidance(R.string.issue_device_kind, type.label)
    }
    return Device(this, peer.copy(pin = reply.pin)) to info
}
