/**
 * Coordinates expiring setup sessions on workers. Hotspot provisioning stays on the selected Wi-Fi.
 * TV pairing enables Quick Start where supported. DeviceStore saves verified home LAN pairings.
 * Expired sessions, certificate changes and firmware errors reach the setup screen.
 */
package app.lumoremote

import android.os.SystemClock
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import org.json.JSONObject

internal const val INFO = "/state/device/deviceinfo"

internal data class PairingPrompt(
    val session: String,
    val host: String,
    val model: String,
    val hotspot: Boolean,
)

internal data class SoundbarPrompt(
    val session: String,
    val name: String,
    val host: String,
    val hotspot: Boolean,
    val connection: WifiConnection?,
)

internal data class VerifiedDevice(
    val host: String,
    val name: String,
    val connection: WifiConnection,
)

internal class DeviceSetup(
    private val net: SetupNetwork,
    private val store: DeviceStore,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private data class Television(
        val peer: Endpoint,
        val model: String,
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
        var quickStartVerified: Boolean = false,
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
    )

    private var tv: TvSession? = null
    private var completed: Completed? = null
    private var wireless: WifiSession? = null

    fun discover(kind: String) =
        net.discover(if (kind == "tv") "_viziocast._tcp." else "_googlecast._tcp.")

    fun barModel(info: JSONObject, host: String, hint: String = ""): String {
        val advertised =
            if (
                hint.isEmpty() &&
                    info.string("MODEL_NAME").isEmpty() &&
                    info.optJSONObject("SYSTEM_INFO")?.string("MODEL_NAME").isNullOrEmpty()
            )
                runCatching { discover("soundbar").find { it.host == host }?.name }
                    .getOrNull()
                    .orEmpty()
            else hint
        return model(info, advertised)
    }

    private fun inspectTv(host: String, hint: String, wifi: SetupHotspot?): Television {
        for (port in listOf(SmartCastProtocol.TV_PORT, 9000)) {
            val (device, info) =
                try {
                    inspectDevice(Endpoint(host, port), WifiDevice.TV, wifi?.transport ?: net)
                } catch (_: Exception) {
                    continue
                }
            return Television(
                device.peer,
                model(info, hint),
                serial(info),
                net.deviceName(),
                store.deviceId(),
            )
        }
        error(
            if (wifi == null)
                "Could not find a SmartCast TV at that address. Check its power and network connection."
            else
                "The TV did not answer. In Android Wi-Fi settings, join the TV’s display network, " +
                    "stay connected without internet, then return here and tap Show PIN on TV."
        )
    }

    fun startTv(host: String, modelHint: String) = startTv(net.lanAddress(host), modelHint, null)

    fun startHotspotTv(wifi: SetupHotspot = net.setupHotspot()) = startTv(wifi.host, "", wifi)

    @Synchronized
    private fun startTv(host: String, modelHint: String, wifi: SetupHotspot?): PairingPrompt {
        expireWifi()
        require(wireless == null) { "Close the current Wi-Fi setup before pairing a TV." }
        require((tv?.expires ?: 0) <= now()) {
            "A TV pairing is already open. Cancel it or wait for the PIN to expire."
        }
        val details = inspectTv(host, modelHint, wifi)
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
                        "MAX_CHALLENGES_EXCEEDED" ->
                            "The TV is blocking new PIN requests. Wait about a minute for the current " +
                                "request to expire, then try again."
                        "PAIRING_DENIED" ->
                            "The TV declined the PIN request. Return to the TV’s setup screen and try again."
                        "TOO_MANY_PAIRED_DEVICES" ->
                            "The TV’s paired-device list is full. " +
                                "Remove an old remote in the TV’s Mobile Devices settings."
                        else -> throw e
                    }
                error(reason)
            }
        val item = reply.optJSONObject("ITEM")
        if (item?.optString("CHALLENGE_TYPE") != "1" || item.isNull("PAIRING_REQ_TOKEN")) {
            runCatching { device.put("/pairing/cancel", details.identity()) }
            error(
                "This TV did not offer four-digit PIN pairing. Continue setup on the TV, then try again."
            )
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
            details.model.ifEmpty { "SmartCast TV" },
            wifi != null,
        )
    }

    @Synchronized
    fun cancelTv(token: String) {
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
    fun requestNewPin(token: String): PairingPrompt {
        val session =
            requireNotNull(tv?.takeIf { it.token == token }) {
                "Choose the TV again to request a PIN."
            }
        require(session.auth == null) {
            "The TV already accepted the PIN. Continue saving the remote."
        }
        require(session.hotspot?.isConnected?.invoke() != false) {
            "The TV’s setup Wi-Fi disconnected. Choose the TV again and rejoin its display network."
        }
        cancelTv(token)
        // Keep the pinned endpoint available for another attempt if the firmware is still busy.
        // An old code must never be submitted after its request has been cancelled.
        tv = session.copy(expires = 0)
        return requestChallenge(session.details, session.hotspot, session.previous)
    }

    private fun authenticateTv(token: String, code: String, hotspot: Boolean): TvSession {
        val session =
            tv?.takeIf { it.token == token && it.expires > now() }
                ?: error("The pairing session expired. Request a new PIN on the TV.")
        require((session.hotspot != null) == hotspot) {
            "Continue pairing on the network where you requested the PIN."
        }
        val details = session.details
        if (session.auth == null) {
            require(SmartCastProtocol.isValidPin(code)) { "Enter the four digits shown on the TV." }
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
                    error(
                        "The TV declined pairing. Check its PIN or choose the TV again for a new one."
                    )
                }
            val auth = reply.getJSONObject("ITEM").get("AUTH_TOKEN")
            require(auth is String && auth.isNotEmpty()) {
                "TV did not return a valid pairing token."
            }
            session.auth = auth
            val device = Device(session.hotspot?.transport ?: net, details.peer.copy(auth = auth))
            session.quickStartVerified = enableQuickStart(device)
        }
        return session
    }

    private fun enableQuickStart(device: Device): Boolean {
        val menu = Menus(device, "tv")
        return try {
            val mode = menu.items("system")["power_mode"] ?: return false
            val quick = menu.describe("system", "power_mode", mode)?.choices?.find {
                it.replace(" ", "").equals("QuickStart", ignoreCase = true)
            } ?: return false
            menu.change("system", "power_mode", quick, mode) == quick
        } catch (_: Exception) {
            // Some TVs expose system settings only after the setup Wi-Fi handoff.
            false
        }
    }

    @Synchronized
    fun pairTvForWifi(token: String, code: String) {
        val session = authenticateTv(token, code, true)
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
    fun finishTv(token: String, code: String): String {
        completed
            ?.takeIf { it.token == token && it.expires > now() }
            ?.let {
                return it.id
            }
        val session = authenticateTv(token, code, false)
        val id = saveTv(session, session.details, session.previous)
        completed = Completed(token, id, session.expires)
        tv = null
        return id
    }

    private fun saveTv(session: TvSession, details: Television, previous: String?): String {
        val device = Device(net, details.peer.copy(auth = session.auth))
        val row = details.record().put("auth", session.auth)
        device.leaf(INPUT + "s").getJSONArray("VALUE")
        if (!session.quickStartVerified) session.quickStartVerified = enableQuickStart(device)
        if (previous == null && matching(store.snapshot(), "tv", row) == null)
            row.put("privacy_setup", device.privacyDefaults())
        return store.update { state ->
            require(matching(state, "tv", row)?.toString() == previous) {
                "The active TV pairing changed during setup. Choose the TV again."
            }
            remember(state, "tv", row)
        }
    }

    private fun inspectDevice(
        peer: Endpoint,
        type: WifiDevice,
        transport: DeviceTransport = net,
    ): Pair<Device, JSONObject> {
        val reply = transport.exchange(peer, "GET", INFO, null)
        val info = reply.data.firstItem().getJSONObject("VALUE")
        require(info.string("SETTINGS_ROOT") == type.root) {
            "The selected device did not identify as a SmartCast ${type.label}."
        }
        return Device(transport, peer.copy(pin = reply.pin)) to info
    }

    private fun expireWifi() {
        if ((wireless?.expires ?: 0) <= now()) wireless = null
    }

    @Synchronized
    fun openBar(
        address: String,
        modelHint: String,
        hotspot: Boolean,
        joined: SetupHotspot? = null,
    ): SoundbarPrompt {
        expireWifi()
        require(wireless == null) { "Setup is already open. Close it or wait ten minutes." }
        val wifi = if (hotspot) joined ?: net.setupHotspot() else null
        val host = wifi?.host ?: net.lanAddress(address)
        val saved =
            store.snapshot().rows("devices").find {
                it.string("kind") == "soundbar" && it.string("host") == host
            }
        val (device, info) =
            try {
                inspectDevice(
                    Endpoint(host, 9000, saved?.getString("pin")),
                    WifiDevice.SOUNDBAR,
                    wifi?.transport ?: net,
                )
            } catch (e: IOException) {
                if (!hotspot || e !is SocketTimeoutException && e !is ConnectException) throw e
                throw IOException(
                    "The soundbar did not answer on its setup Wi-Fi.\n\n" +
                        "1. Unplug the soundbar’s power cord. Wait 30 seconds, then plug it back in.\n" +
                        "2. If the soundbar stays off, press Power once. When its setup Wi-Fi reappears, " +
                        "reconnect your phone to it.\n" +
                        "3. Return here and tap Connect to soundbar.",
                    e,
                )
            }
        val session =
            WifiSession(
                uid(),
                device,
                serial(info),
                if (hotspot) model(info, modelHint) else barModel(info, host, modelHint),
                wifi,
                null,
                now() + 600_000,
            )
        val connection = if (hotspot) null else DeviceWifi(device, WifiDevice.SOUNDBAR).connection()
        wireless = session
        return SoundbarPrompt(
            session.token,
            session.model.ifEmpty { "SmartCast soundbar" },
            host,
            hotspot,
            connection,
        )
    }

    private fun activeWifi(token: String): WifiSession {
        expireWifi()
        val session =
            requireNotNull(wireless?.takeIf { it.token == token }) {
                "The Wi-Fi setup session expired. Choose the device again."
            }
        session.expires = now() + 600_000
        return session
    }

    private fun availableWifi(token: String) =
        activeWifi(token).also {
            require(it.ssid == null) { "Check the pending Wi-Fi connection first." }
        }

    private fun WifiSession.type() = if (pairing == null) WifiDevice.SOUNDBAR else WifiDevice.TV

    @Synchronized
    fun scanNetworks(token: String): List<String> {
        val session = availableWifi(token)
        return DeviceWifi(session.device, session.type()).scan()
    }

    @Synchronized
    fun joinNetwork(token: String, ssid: String, password: String) {
        val session = availableWifi(token)
        DeviceWifi(session.device, session.type()).join(ssid, password)
        session.ssid = ssid
    }

    @Synchronized
    fun verifyDevice(token: String, manual: String, save: Boolean): VerifiedDevice {
        val session = activeWifi(token)
        val type = session.type()
        require(session.hotspot == null || session.ssid != null) {
            "Join home Wi-Fi before saving the ${type.label}."
        }
        require(session.hotspot?.isConnected?.invoke() != true) {
            "Reconnect your phone to home Wi-Fi, then check the connection."
        }
        val original = session.device.peer
        val hosts =
            when {
                manual.isNotEmpty() -> listOf(net.lanAddress(manual))
                session.hotspot == null && session.ssid == null -> listOf(original.host)
                else ->
                    discover(if (session.pairing == null) "soundbar" else "tv").map { it.host } +
                        if (session.hotspot != null) emptyList() else listOf(original.host)
            }
        val matches =
            hosts.distinct().mapNotNull { host ->
                try {
                    val peer = original.copy(host = host, auth = null)
                    val (verified, info) = inspectDevice(peer, type)
                    if (session.serial.isNotEmpty() && serial(info) != session.serial)
                        return@mapNotNull null
                    val device =
                        if (original.auth == null) verified
                        else Device(net, peer.copy(auth = original.auth))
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
        require(matches.size == 1) {
            if (matches.isEmpty())
                "The ${type.label} has not been verified on home Wi-Fi yet. Retry, or enter its home-network address."
            else "More than one device matches. Enter the ${type.label}’s home-network IP address."
        }
        val (host, info, status) = matches.single()
        val name = model(info, session.model).ifEmpty { "SmartCast ${type.label}" }
        if (save) {
            val pairing = session.pairing
            if (pairing != null) {
                val details =
                    pairing.details.copy(
                        peer = original.copy(host = host),
                        model = name,
                        serial = serial(info),
                    )
                val previous = matching(store.snapshot(), "tv", details.record())?.toString()
                require(pairing.previous == null || previous == pairing.previous) {
                    "The saved TV pairing changed during setup. Choose the TV again."
                }
                saveTv(pairing, details, previous)
            } else
                store.update {
                    remember(
                        it,
                        "soundbar",
                        json(
                            "host" to host,
                            "pin" to original.pin,
                            "model" to name,
                            "serial" to serial(info),
                        ),
                    )
                }
            wireless = null
        }
        return VerifiedDevice(host, name, status)
    }

    @Synchronized
    fun close() {
        tv?.let { cancelTv(it.token) }
        wireless = null
    }
}
