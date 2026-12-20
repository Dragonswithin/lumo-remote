/**
 * Resolves SmartCast LAN advertisements and verifies device identities on workers. Discovery
 * never sends a TV token. Setup keeps the advertised model separate from user labels and prefers
 * a saved TV's own report after verification. Only verified devices can update their address or identity in
 * DeviceStore. Missing or ambiguous results leave the pairing untouched.
 */
package app.lumoremote

import org.json.JSONObject

/** Only a hint for discovery. The saved certificate and firmware identity decide any move. */
internal enum class RemoteService(val type: String) {
    DISPLAY("_viziocast._tcp"),
    SOUNDBAR("_viziocast._tcp"),
    CAST_AUDIO("_googlecast._tcp");

    fun label(port: Int, txt: Map<String, String>, fallback: String): String? =
        when (this) {
            DISPLAY ->
                if (port in listOf(7345, 9000) && (txt["dt"] == "0" || "dt" !in txt && "mdl" in txt))
                    txt["mdl"] ?: fallback
                else null
            SOUNDBAR ->
                if (port == 9000 && txt["dt"] == "2")
                    txt["mdl"] ?: txt["name"]?.takeIf(::safeDeviceText) ?: fallback
                else null
            CAST_AUDIO -> txt["md"]?.takeIf(barModel::containsMatchIn)
        }

    // Service names and "name" are user-editable. Only model attributes can identify a product.
    fun advertisedModel(txt: Map<String, String>): String {
        val field = if (this == CAST_AUDIO) "md" else "mdl"
        return txt[field]?.trim()?.takeIf { safeDeviceText(it) && it.any(Char::isDigit) }.orEmpty()
    }

    companion object {
        private val barModel = Regex("""sound\s*bar|\bSB\d""", RegexOption.IGNORE_CASE)

        fun forDevice(device: WifiDevice) =
            if (device == WifiDevice.TV) listOf(DISPLAY) else listOf(SOUNDBAR, CAST_AUDIO)
    }
}

/**
 * Look for the visible remote or its volume soundbar after a failed foreground read.
 * Ethernet and Wi-Fi can have different leases. A name, model or address alone proves nothing.
 */
internal fun SetupNetwork.reconnectDevice(
    store: DeviceStore,
    target: String,
    host: String,
    selected: String,
    active: () -> Boolean,
): String? {
    val version = store.revision
    val initial = store.snapshot()
    val roster = publicDevices(initial)
    if (roster.selected != selected || target != selected && roster.volumeBar?.id != target) return null
    val rows = initial.rows("devices")
    val row = rows.singleOrNull { it.string("id") == target } ?: return null
    val saved = PairedDevice.read(row)
    val peer = saved.endpoint
    val type = if (saved.kind == "tv") WifiDevice.TV else WifiDevice.SOUNDBAR
    val number = stableDeviceSerial(row.string("serial")) ?: return null
    if (peer.host != host || peer.pin.isNullOrBlank() || type == WifiDevice.TV && peer.auth.isNullOrBlank())
        return null
    // Discard late results even if the user changed a route or pairing and then changed it back.
    val budget = DiscoveryBudget { active() && store.revision == version }
    val probes = budget.probes(this)
    fun current() = budget.current()
    if (!current()) return null

    val known = rows.filter { it.string("kind") == saved.kind }.map { it.string("host") }.toSet()
    val candidates = discover(type, budget).map { it.host }.distinct()
        .filter { it !in known && isLanIpv4(it) }
    var match: String? = null
    for (address in candidates) {
        if (!current()) return null
        val verified = try {
            val (device, info) = probes.inspectDevice(peer.copy(host = address, auth = null), type)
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
    // Check a read-only control before publishing the move. Only the verified TV gets its
    // token. Soundbars use pinned HTTPS without a token. Never replay a failed command.
    val device = Device(probes, peer.copy(host = address))
    if (type == WifiDevice.TV) device.inputs() else if (device.power() == DevicePower.UNKNOWN) return null
    if (!current()) return null
    return store.update { state ->
        val live = checkedWifiRecord(state, target, type, peer, number, selected)
        if (!current() || live.savedSerial() != number) unavailable(Guidance(R.string.issue_pairing_changed))
        moveDeviceAddress(state, live, address, number)
        address
    }
}

/** Learn a missing model or serial at the device's existing, pinned address. */
internal fun SetupNetwork.identify(store: DeviceStore, id: String): DeviceRoster {
    val state = store.snapshot()
    val row = state.rows("devices").find { it.string("id") == id } ?: return publicDevices(state)
    val tv = row.string("kind") == "tv"
    val needsNumber = row.savedSerial() == null
    if (!needsNumber && row.string("model").isNotEmpty()) return publicDevices(state)
    val type = if (tv) WifiDevice.TV else WifiDevice.SOUNDBAR
    val saved = PairedDevice.read(row).connect(this)
    val (device, info) = inspectDevice(saved.peer, type)
    val name = row.string("model").ifEmpty { if (tv) model(info) else barModel(info, row.getString("host")) }
    val number = if (needsNumber) stableDeviceSerial(serial(info)) else null
    if (number == null && (name.isEmpty() || row.string("model").isNotEmpty())) return publicDevices(store.snapshot())
    if (tv && number != null) device.inputs()
    return store.update { latest ->
        val saved = latest.rows("devices").find { it.string("id") == id }
        if (saved != null && saved.toString() == row.toString()) {
            if (name.isNotEmpty() && saved.string("model").isEmpty()) saved.put("model", name)
            if (number != null && latest.rows("devices").none {
                    it.string("kind") == row.string("kind") && it.string("id") != id && it.savedSerial() == number
                }) saved.put("serial", number)
        }
        publicDevices(latest)
    }
}

/** Check a saved certificate and device identity without sending a TV token or starting pairing. */
internal fun SetupNetwork.nearby(kind: String, state: JSONObject): List<SetupCandidate> {
    val saved = state.rows("devices").filter { it.string("kind") == kind }
    val type = if (kind == "tv") WifiDevice.TV else WifiDevice.SOUNDBAR
    val budget = DiscoveryBudget()
    val probes = budget.probes(this)
    return discover(type, budget)
        .filter { isLanIpv4(it.host) }
        .map { found ->
            if (!budget.current()) return emptyList()
            val row = saved.singleOrNull { it.string("host") == found.host }
            var tvModel = if (type == WifiDevice.TV) found.model else ""
            val verified =
                row?.let {
                    runCatching {
                            val endpoint = PairedDevice.read(row).endpoint.copy(auth = null)
                            require(!endpoint.pin.isNullOrBlank())
                            val (peer, info) = probes.inspectDevice(endpoint, type)
                            val identity =
                                json(
                                    "host" to found.host,
                                    "pin" to peer.peer.pin,
                                    "serial" to serial(info),
                                )
                            val id = matching(state, kind, identity)?.getString("id")
                            if (id != null && type == WifiDevice.TV) tvModel = reportedModel(info, tvModel)
                            id
                        }
                        .getOrNull()
                }
            SetupCandidate(found.host, found.name, verified, tvModel)
        }
}

internal fun SetupNetwork.barModel(info: JSONObject, host: String, hint: String = ""): String {
    val advertised =
        if (
            hint.isEmpty() &&
                info.string("MODEL_NAME").isEmpty() &&
                info.optJSONObject("SYSTEM_INFO")?.string("MODEL_NAME").isNullOrEmpty()
        )
            runCatching { discover(WifiDevice.SOUNDBAR).find { it.host == host }?.name }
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
    requireInput(peer.pin == null || peer.pin == reply.pin) { Guidance(R.string.issue_certificate_changed) }
    val info = reply.data.firstItem().getJSONObject("VALUE")
    requireInput(info.string("SETTINGS_ROOT") == type.root) {
        guidance(R.string.issue_device_kind, type.label)
    }
    val device = Device(this, peer.copy(pin = reply.pin))
    // Some soundbars expose their serial only in Speaker Information. Query that optional
    // field only on a pinned connection, after confirming the device type.
    if (type == WifiDevice.SOUNDBAR && !peer.pin.isNullOrBlank() && serial(info).isEmpty()) {
        val path = BAR_AUDIO + "system/system_information/speaker_information/serial_number"
        val number = runCatching { device.value(path) as? String }.getOrNull()?.trim()
        if (number != null && stableDeviceSerial(number) != null) info.put("SERIAL_NUMBER", number)
    }
    return device to info
}
