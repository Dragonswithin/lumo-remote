/**
 * Resolves SmartCast LAN advertisements and verifies device identities on workers. Discovery
 * never sends a TV token. Only verified saved devices can update their address or identity in
 * DeviceStore. Missing or ambiguous results leave the pairing untouched.
 */
package app.lumoremote

import org.json.JSONObject

internal fun SetupNetwork.discoverDevices(kind: String) =
    discover(if (kind == "tv") "_viziocast._tcp." else "_googlecast._tcp.")

/**
 * After a failed foreground power check, look for this paired TV on a new LAN address. Ethernet
 * and Wi-Fi can have different leases. A matching name, model or address alone proves nothing.
 */
internal fun SetupNetwork.reconnectTv(
    store: DeviceStore,
    target: String,
    host: String,
    active: () -> Boolean,
): String? {
    val initial = store.snapshot()
    val row = selectedTvRecord(initial, target)
    val saved = PairedDevice.read(row)
    val peer = saved.endpoint
    val number = stableTvSerial(row.string("serial")) ?: return null
    if (peer.host != host || peer.pin.isNullOrBlank() || peer.auth.isNullOrBlank()) return null
    val epoch = row.string(BACKUP_PAIR)
    val deadline = System.nanoTime() + 20_000_000_000L
    fun current() = active() && System.nanoTime() < deadline && store.currentTv(saved, epoch)
    if (!current()) return null

    val known = initial.rows("devices").map { it.string("host") }.toSet()
    val candidates = discoverDevices("tv").map { it.host }.distinct().filter { it !in known && isLanIpv4(it) }
    var match: String? = null
    for (address in candidates) {
        if (!current()) return null
        val verified = try {
            val (device, info) = inspectDevice(peer.copy(host = address, auth = null), WifiDevice.TV)
            device.peer.pin == peer.pin && serial(info) == number
        } catch (_: Exception) {
            false
        }
        if (!verified) continue
        if (match != null) return null
        match = address
    }
    val address = match ?: return null
    if (!current()) return null
    // Device information and power can be public. Check a paired, read-only endpoint before
    // publishing the move. Never pair anew, replay a failed command or change the TV here.
    Device(this, peer.copy(host = address)).inputs()
    if (!current()) return null
    return store.update { state ->
        val live = checkedWifiRecord(state, target, WifiDevice.TV, peer, number, target)
        if (!current() || live.string("serial") != number) unavailable(Guidance(R.string.issue_pairing_changed))
        moveDeviceAddress(state, live, address, number)
        address
    }
}

/** Learn a missing model or a legacy TV's serial at its saved, pinned address. */
internal fun SetupNetwork.identify(store: DeviceStore, id: String): DeviceRoster {
    val state = store.snapshot()
    val row = state.rows("devices").find { it.string("id") == id } ?: return publicDevices(state)
    val tv = row.string("kind") == "tv"
    val needsNumber = tv && row.string("serial").isEmpty()
    if (!needsNumber && row.string("model").isNotEmpty()) return publicDevices(state)
    val device = PairedDevice.read(row).connect(this)
    val info = device.value(INFO) as JSONObject
    val name = if (tv) model(info) else barModel(info, row.getString("host"))
    val number =
        if (needsNumber && info.string("SETTINGS_ROOT") == WifiDevice.TV.root)
            stableTvSerial(serial(info))
        else null
    if (number == null && (name.isEmpty() || row.string("model").isNotEmpty())) return publicDevices(store.snapshot())
    if (number != null) device.inputs()
    return store.update { latest ->
        val saved = latest.rows("devices").find { it.string("id") == id }
        if (saved != null && saved.toString() == row.toString()) {
            if (name.isNotEmpty() && saved.string("model").isEmpty()) saved.put("model", name)
            if (number != null) saved.put("serial", number)
        }
        publicDevices(latest)
    }
}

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
