/**
 * Coordinates expiring setup sessions on workers. Hotspot provisioning stays on the selected Wi-Fi.
 * TV pairing checks terms and seeds the Home input when needed. Only a saved, powered-on new TV
 * can receive settings chosen before PIN entry. DeviceStore saves verified home LAN pairings. Model-specific setup
 * guidance stays in the pairing session.
 * Moving a saved device preserves its ID and volume routes.
 * [SamsungSetup] handles Samsung announcements directly and manual addresses with no SmartCast answer.
 * Expired sessions, certificate changes and firmware errors reach the setup screen.
 */
package app.lumoremote

import android.os.SystemClock
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import org.json.JSONObject

internal class DeviceSetup(
    private val net: SetupNetwork,
    private val store: DeviceStore,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private data class Television(
        val peer: Endpoint,
        val model: String,
        val guide: TvSetupGuide?,
        val serial: String,
        val phoneName: String,
        val phoneId: String,
    ) {
        fun identity() = json("DEVICE_ID" to phoneId, "DEVICE_NAME" to phoneName)

        fun record() =
            json(
                "host" to peer.host,
                "port" to peer.port,
                "pin" to peer.pin,
                "model" to model,
                "serial" to serial,
                "name" to phoneName,
                "device_id" to phoneId,
            )
    }

    private data class TvSession(
        val token: String,
        val details: Television,
        val hotspot: SetupHotspot?,
        var auth: String? = null,
        var adjustSettings: Boolean = false,
        val previous: String?,
        val challengeType: Any,
        val challengeToken: Any,
        val expires: Long,
    )

    private data class Completed(val token: String, val id: String, val expires: Long)

    private data class WifiSession(
        val token: String,
        val device: Device,
        val serial: String,
        val model: String,
        val hotspot: SetupHotspot?,
        val pairing: TvSession?,
        var expires: Long,
        var ssid: String? = null,
        val type: WifiDevice = WifiDevice.TV,
        val savedId: String? = null,
        val selectedAtOpen: String? = savedId,
        val addingSoundbar: Boolean = false,
    )

    private var tv: TvSession? = null
    private var completed: Completed? = null
    private var wireless: WifiSession? = null
    private val samsung = SamsungSetup(net, store, now)

    /** Null when no SmartCast TV answers at [host]. */
    private fun inspectTv(host: String, modelHint: String, fallbackName: String, wifi: SetupHotspot?): Television? {
        for (port in listOf(SmartCastProtocol.TV_PORT, 9000)) {
            val (device, info) =
                try {
                    (wifi?.transport ?: net).inspectDevice(Endpoint(host, port), WifiDevice.TV)
                } catch (_: Exception) {
                    continue
                }
            val number = reportedModel(info, modelHint)
            return Television(
                device.peer,
                number.ifEmpty { model(info, fallbackName) },
                TvSetupGuide.forModel(number),
                serial(info),
                net.deviceName(),
                store.deviceId(),
            )
        }
        return null
    }

    fun startTv(host: String, modelHint: String, fallbackName: String = "", maker: DeviceMaker? = null) =
        startTv(net.lanAddress(host), modelHint, fallbackName, null, maker)

    fun startHotspotTv(wifi: SetupHotspot = net.setupHotspot()) = startTv(wifi.host, "", "", wifi, DeviceMaker.VIZIO)

    @Synchronized
    private fun startTv(
        host: String,
        modelHint: String,
        fallbackName: String,
        wifi: SetupHotspot?,
        maker: DeviceMaker?,
    ): PairingPrompt {
        expireWifi()
        requireInput(wireless == null) { Guidance(R.string.issue_setup_in_progress) }
        requireInput((tv?.expires ?: 0) <= now()) { Guidance(R.string.pairing_in_progress) }
        // A listing only chooses which protocol to check. A name or model never decides the pairing.
        val knownSamsung = maker == null && store.snapshot().rows("devices").any {
            it.string("host") == host && it.string("maker") == DeviceMaker.SAMSUNG.saved
        }
        if (knownSamsung) samsung.inspect(host)?.let { return it }
        val details = if (maker == DeviceMaker.SAMSUNG) null else inspectTv(host, modelHint, fallbackName, wifi)
        if (details == null) {
            // A TV on its own setup Wi-Fi is always SmartCast. On the home network it may be a Samsung.
            if (wifi != null) unavailable(Guidance(R.string.issue_tv_setup_unresponsive))
            if (maker != DeviceMaker.VIZIO && !knownSamsung) samsung.inspect(host)?.let { return it }
            unavailable(Guidance(R.string.issue_tv_not_found))
        }
        val identity = details.record()
        if (wifi != null) identity.remove("host")
        val previous = matching(store.snapshot(), "tv", identity)?.toString()
        return requestChallenge(details, wifi, previous)
    }

    private fun requestChallenge(
        details: Television,
        wifi: SetupHotspot?,
        previous: String?,
    ): PairingPrompt {
        val device = Device(wifi?.transport ?: net, details.peer)
        val reply =
            try {
                device.put("/pairing/start", details.identity())
            } catch (e: RemoteException) {
                val reason =
                    when (e.result) {
                        "BUSY",
                        "BLOCKED",
                        "MAX_CHALLENGES_EXCEEDED" -> Guidance(R.string.pin_request_blocked)
                        "PAIRING_DENIED" -> Guidance(R.string.pin_request_declined)
                        "TOO_MANY_PAIRED_DEVICES" -> Guidance(R.string.paired_devices_full)
                        else -> throw e
                    }
                unavailable(reason)
            }
        val item = reply.optJSONObject("ITEM")
        if (item?.optString("CHALLENGE_TYPE") != "1" || item.isNull("PAIRING_REQ_TOKEN")) {
            runCatching { device.put("/pairing/cancel", details.identity()) }
            unavailable(Guidance(R.string.unsupported_pairing_type))
        }
        val session =
            TvSession(
                token = uid(),
                details = details,
                hotspot = wifi,
                previous = previous,
                challengeType = item.get("CHALLENGE_TYPE"),
                challengeToken = item.get("PAIRING_REQ_TOKEN"),
                expires = now() + 90_000,
            )
        tv = session
        completed = null
        return PairingPrompt(
            session.token,
            details.peer.host,
            details.model.ifEmpty { WifiDevice.TV.genericModel },
            wifi != null,
            session.expires,
            details.guide,
            offerDefaults = previous == null,
        )
    }

    /**
     * Waits for Allow on a Samsung TV. Not synchronized, so [cancelSamsung] can end the wait and
     * the other setup calls stay available.
     */
    fun awaitSamsung(token: String) = samsung.await(token)

    fun saveSamsung(paired: SamsungSetup.Paired) = samsung.save(paired)

    /** Ends a wait for Allow at once. It only closes a socket, so the main thread may call it. */
    fun cancelSamsung() = samsung.cancel()

    @Synchronized
    fun cancelTv(token: String) {
        if (samsung.owns(token)) return samsung.cancel()
        val session = tv?.takeIf { it.token == token } ?: return
        tv = null
        if (
            session.expires <= now() ||
                session.auth != null ||
                session.hotspot?.isConnected?.invoke() == false
        )
            return
        val details = session.details
        runCatching {
            Device(session.hotspot?.transport ?: net, details.peer)
                .put("/pairing/cancel", details.identity())
        }
    }

    @Synchronized
    fun canRetrySave(token: String): Boolean =
        tv?.let { it.token == token && it.auth != null && it.expires > now() } == true

    @Synchronized
    fun requestNewPin(token: String): PairingPrompt {
        val session =
            requireInputValue(tv?.takeIf { it.token == token }) {
                Guidance(R.string.issue_request_tv_pin)
            }
        requireInput(!canRetrySave(token)) { Guidance(R.string.issue_pin_accepted) }
        requireInput(session.hotspot?.isConnected?.invoke() != false) {
            Guidance(R.string.issue_tv_wifi_lost)
        }
        cancelTv(token)
        // Keep the pinned endpoint available for another attempt if the firmware is still busy.
        // An old code must never be submitted after its request has been cancelled.
        tv = session.copy(auth = null, expires = 0)
        return requestChallenge(session.details, session.hotspot, session.previous)
    }

    private fun authenticateTv(token: String, code: String, hotspot: Boolean, adjustSettings: Boolean): TvSession {
        val session =
            tv?.takeIf { it.token == token && it.expires > now() }
                ?: unavailable(Guidance(R.string.issue_pairing_expired))
        requireInput((session.hotspot != null) == hotspot) {
            Guidance(R.string.issue_pairing_network)
        }
        val details = session.details
        if (session.auth == null) {
            requireInput(SmartCastProtocol.isValidPin(code)) {
                Guidance(R.string.issue_pairing_pin)
            }
            val payload =
                details
                    .identity()
                    .put("CHALLENGE_TYPE", session.challengeType)
                    .put("PAIRING_REQ_TOKEN", session.challengeToken)
                    .put("RESPONSE_VALUE", code)
            val reply =
                try {
                    Device(session.hotspot?.transport ?: net, details.peer)
                        .put("/pairing/pair", payload)
                } catch (_: RemoteException) {
                    unavailable(Guidance(R.string.issue_pin_rejected))
                }
            val auth = reply.getJSONObject("ITEM").get("AUTH_TOKEN")
            requireInput(auth is String && auth.isNotEmpty()) {
                Guidance(R.string.issue_pairing_token)
            }
            // Preserve the choice made with the accepted PIN across save retries and the Wi-Fi handoff.
            session.adjustSettings = adjustSettings && session.previous == null
            session.auth = auth
        }
        return session
    }

    @Synchronized
    fun pairTvForWifi(token: String, code: String, adjustSettings: Boolean = false) {
        val session = authenticateTv(token, code, true, adjustSettings)
        val hotspot = checkNotNull(session.hotspot)
        val details = session.details
        wireless =
            WifiSession(
                token,
                Device(hotspot.transport, details.peer.copy(auth = session.auth)),
                details.serial,
                details.model,
                hotspot,
                session,
                now() + 600_000,
            )
        tv = null
    }

    @Synchronized
    fun finishTv(token: String, code: String, adjustSettings: Boolean = false): String {
        completed
            ?.takeIf { it.token == token && it.expires > now() }
            ?.let {
                return it.id
            }
        val session = authenticateTv(token, code, false, adjustSettings)
        val id = saveTv(session, session.details, session.previous)
        completed = Completed(token, id, session.expires)
        tv = null
        return id
    }

    private fun saveTv(
        session: TvSession,
        details: Television,
        previous: String?,
        budget: DiscoveryBudget? = null,
    ): String {
        val transport = budget?.probes(net) ?: net
        val device = Device(transport, details.peer.copy(auth = session.auth))
        val row = details.record().put("auth", session.auth).put(BACKUP_PAIR, uid())
        val inputs = device.inputs()
        requireInput(matching(store.snapshot(), "tv", row)?.toString() == previous) {
            Guidance(R.string.issue_active_pairing_changed)
        }
        // Pair only never schedules a later write. Repeat pairing only reads the current choices.
        val adjust = previous == null && session.adjustSettings
        if (adjust) row.put("privacy_setup", json("deferred" to true))
        else if (previous != null) row.put("privacy_setup", device.setupPrivacy(false))
        val terms = device.readTvTerms()
        val saved = store.update { state ->
            requireInput(budget?.current() != false && matching(state, "tv", row)?.toString() == previous) {
                Guidance(R.string.issue_active_pairing_changed)
            }
            remember(state, "tv", row).also { id ->
                state
                    .rows("devices")
                    .first { it.string("id") == id }
                    .apply {
                        recordTvTerms(terms)
                        if (optBoolean(TV_TERMS_PENDING)) startHomeInput(inputs)
                        if (previous == null) startWithTvAppsOff()
                    }
            }
        }
        if (adjust) {
            // A failed status write leaves the saved pairing and explicit retry intact.
            runCatching {
                applySetupDefaults(store, transport, saved, row.string(BACKUP_PAIR)) { budget?.current() != false }
            }
        }
        return saved
    }

    private fun expireWifi() {
        if ((wireless?.expires ?: 0) <= now()) wireless = null
    }

    @Synchronized
    fun openSavedTvWifi(id: String): String {
        expireWifi()
        requireInput(wireless == null && tv == null) { Guidance(R.string.issue_setup_open) }
        val row = selectedDeviceRecord(store.snapshot(), id)
        val saved = PairedDevice.read(row)
        val device = saved.connect(net)
        val (verified, info) = net.inspectDevice(saved.endpoint.copy(auth = null), WifiDevice.TV)
        val identity = serial(info)
        requireInput(
            verified.peer.pin == saved.endpoint.pin &&
                (row.savedSerial() == null || row.savedSerial() == identity)
        ) { Guidance(R.string.issue_pairing_changed) }
        val token = uid()
        wireless =
            WifiSession(
                token, device, identity, saved.model, null, null, now() + 600_000, savedId = id
            )
        return token
    }

    private fun WifiSession.savedRow(state: JSONObject) =
        checkedWifiRecord(state, checkNotNull(savedId), type, device.peer, serial, selectedAtOpen)

    @Synchronized
    fun openBar(
        address: String,
        modelHint: String,
        hotspot: Boolean,
        joined: SetupHotspot? = null,
        expectedId: String? = null,
    ): SoundbarPrompt {
        expireWifi()
        requireInput(wireless == null) { Guidance(R.string.issue_setup_open) }
        val wifi = if (hotspot) joined ?: net.setupHotspot() else null
        val host = wifi?.host ?: net.lanAddress(address)
        val state = store.snapshot()
        val saved =
            state.rows("devices").find {
                it.string("kind") == "soundbar" && it.string("host") == host
            }
        if (expectedId != null)
            requireInput(!hotspot && saved?.string("id") == expectedId && state.string("selected") == expectedId) {
                Guidance(R.string.issue_soundbar_changed)
            }
        val (device, info) =
            try {
                (wifi?.transport ?: net).inspectDevice(
                    Endpoint(host, 9000, saved?.getString("pin")),
                    WifiDevice.SOUNDBAR,
                )
            } catch (e: IOException) {
                if (!hotspot || e !is SocketTimeoutException && e !is ConnectException) throw e
                throw ConnectionProblem(Guidance(R.string.soundbar_setup_unresponsive), e)
            }
        if (saved != null && !hotspot)
            matching(
                store.snapshot(),
                "soundbar",
                json("host" to host, "pin" to device.peer.pin, "serial" to serial(info)),
            )
        val session =
            WifiSession(
                uid(),
                device,
                serial(info),
                if (hotspot) model(info, modelHint) else net.barModel(info, host, modelHint),
                wifi,
                null,
                now() + 600_000,
                type = WifiDevice.SOUNDBAR,
                savedId = if (hotspot) null else saved?.string("id"),
                selectedAtOpen = state.string("selected"),
                addingSoundbar = expectedId == null,
            )
        val connection = if (hotspot) null else DeviceWifi(device, WifiDevice.SOUNDBAR).connection()
        wireless = session
        return SoundbarPrompt(
            session.token,
            session.model.ifEmpty { WifiDevice.SOUNDBAR.genericModel },
            host,
            hotspot,
            connection,
        )
    }

    private fun activeWifi(token: String): WifiSession {
        expireWifi()
        val session =
            requireInputValue(wireless?.takeIf { it.token == token }) {
                Guidance(R.string.issue_wifi_expired)
            }
        session.expires = now() + 600_000
        if (session.savedId != null) session.savedRow(store.snapshot())
        return session
    }

    private fun availableWifi(token: String) =
        activeWifi(token).also {
            requireInput(it.ssid == null) { Guidance(R.string.issue_wifi_pending) }
        }

    @Synchronized
    fun scanNetworks(token: String): List<HomeNetwork> {
        val session = availableWifi(token)
        return DeviceWifi(session.device, session.type).scan()
    }

    @Synchronized
    fun joinNetwork(token: String, ssid: String, password: String) {
        val session = availableWifi(token)
        DeviceWifi(session.device, session.type).join(ssid, password)
        session.ssid = ssid
    }

    @Synchronized
    fun verifyDevice(
        token: String,
        manual: String,
        save: Boolean,
        budget: DiscoveryBudget = DiscoveryBudget(),
    ): VerifiedDevice {
        val probes = budget.probes(net)
        fun checkSearch() = requireInput(budget.current()) { Guidance(R.string.issue_discovery_failed) }
        checkSearch()
        val session = activeWifi(token)
        val type = session.type
        requireInput((session.hotspot == null && type == WifiDevice.SOUNDBAR) || session.ssid != null) {
            guidance(R.string.issue_join_home_wifi, type.label)
        }
        requireInput(session.hotspot?.isConnected?.invoke() != true) {
            Guidance(R.string.issue_reconnect_wifi)
        }
        val original = session.device.peer
        val hosts =
            when {
                manual.isNotEmpty() -> listOf(net.lanAddress(manual))
                session.hotspot == null && session.ssid == null -> listOf(original.host)
                else ->
                    net.discover(type, budget)
                        .map { it.host }
                        .filter { session.savedId == null || isLanIpv4(it) } +
                        if (session.hotspot != null) emptyList() else listOf(original.host)
            }
        val matches =
            hosts.distinct().mapNotNull { host ->
                checkSearch()
                try {
                    val peer = original.copy(host = host, auth = null)
                    val (verified, info) = probes.inspectDevice(peer, type)
                    if (verified.peer.pin != original.pin) return@mapNotNull null
                    if (session.serial.isNotEmpty() && serial(info) != session.serial)
                        return@mapNotNull null
                    val device =
                        if (original.auth == null) verified
                        else Device(probes, peer.copy(auth = original.auth))
                    val status = DeviceWifi(device, type).connection()
                    if (
                        session.ssid != null &&
                            (status.ssid != session.ssid ||
                                !status.status.equals("connected", true))
                    )
                        null
                    else Triple(host, info, status)
                } catch (_: Exception) {
                    null
                }
            }
        checkSearch()
        requireInput(matches.size == 1) {
            if (matches.isEmpty()) guidance(R.string.not_on_home_network, type.label)
            else guidance(R.string.issue_ambiguous_device, type.label)
        }
        val (host, info, status) = matches.single()
        val name = model(info, session.model).ifEmpty { type.genericModel }
        if (save) {
            val pairing = session.pairing
            if (session.savedId != null) {
                store.update { state ->
                    checkSearch()
                    val row = session.savedRow(state)
                    moveDeviceAddress(state, row, host, serial(info))
                    if (type == WifiDevice.SOUNDBAR) {
                        if (session.addingSoundbar) row.put(BACKUP_PAIR, uid())
                        selectDevice(state, session.savedId)
                    }
                }
            } else if (pairing != null) {
                val details =
                    pairing.details.copy(
                        peer = original.copy(host = host),
                        model = name,
                        serial = serial(info),
                    )
                val previous = matching(store.snapshot(), "tv", details.record())?.toString()
                requireInput(pairing.previous == null || previous == pairing.previous) {
                    Guidance(R.string.issue_pairing_changed)
                }
                saveTv(pairing, details, previous, budget)
            } else
                store.update {
                    checkSearch()
                    remember(
                        it,
                        "soundbar",
                        json(
                            "host" to host,
                            "pin" to original.pin,
                            "model" to name,
                            "serial" to serial(info),
                            BACKUP_PAIR to uid(),
                        ),
                    )
                }
            wireless = null
        }
        return VerifiedDevice(host, name, status)
    }

    @Synchronized
    fun close() {
        samsung.cancel()
        tv?.let { cancelTv(it.token) }
        wireless = null
    }
}
