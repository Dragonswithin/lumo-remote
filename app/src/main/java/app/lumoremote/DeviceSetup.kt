/**
 * Coordinates expiring setup sessions on workers. DeviceStore saves verified pairings.
 * Expired sessions, certificate changes and firmware errors reach the setup screen.
 */
package app.lumoremote

import android.os.SystemClock
import org.json.JSONObject

internal const val INFO = "/state/device/deviceinfo"

internal interface SetupNetwork : DeviceTransport {
    fun deviceName(): String

    fun wifiGateway(): String

    fun discover(type: String): List<DiscoveredDevice>

    fun lanAddress(input: String): String
}

internal data class DiscoveredDevice(val host: String, val name: String)

internal data class PairingPrompt(val session: String, val host: String, val model: String)

internal data class SoundbarPrompt(
    val session: String,
    val name: String,
    val host: String,
    val hotspot: Boolean,
    val connection: BarConnection?,
)

internal data class VerifiedSoundbar(
    val host: String,
    val name: String,
    val connection: BarConnection,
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
        var auth: String? = null,
        val previous: String?,
        val challengeType: Any,
        val challengeToken: Any,
        val expires: Long,
    )

    private data class Completed(val token: String, val id: String, val expires: Long)

    private data class BarSession(
        val token: String,
        val device: Device,
        val serial: String,
        val model: String,
        val hotspot: Boolean,
        var expires: Long,
        var ssid: String? = null,
    )

    private var tv: TvSession? = null
    private var completed: Completed? = null
    private var bar: BarSession? = null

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

    private fun inspectTv(host: String, hint: String): Television {
        for (port in listOf(7345, 9000)) {
            val reply =
                try {
                    net.exchange(Endpoint(host, port), "GET", INFO, null)
                } catch (_: Exception) {
                    continue
                }
            val info =
                reply.data.optJSONArray("ITEMS")?.optJSONObject(0)?.optJSONObject("VALUE")
                    ?: continue
            if (info.string("SETTINGS_ROOT") == "tv_settings")
                return Television(
                    Endpoint(host, port, reply.pin),
                    model(info, hint),
                    serial(info),
                    net.deviceName(),
                    store.deviceId(),
                )
        }
        error(
            "Could not find a SmartCast TV at that address. Check its power and network connection."
        )
    }

    private fun expireTv() {
        if ((tv?.expires ?: 0) <= now()) tv = null
        if ((completed?.expires ?: 0) <= now()) completed = null
    }

    @Synchronized
    fun startTv(host: String, modelHint: String): PairingPrompt {
        expireTv()
        require(tv == null) {
            "A TV pairing is already open. Cancel it or wait for the PIN to expire."
        }
        val details = inspectTv(net.lanAddress(host), modelHint)
        val previous = matching(store.snapshot(), "tv", details.record())?.toString()
        val reply =
            try {
                Device(net, details.peer).put("/pairing/start", details.identity())
            } catch (e: RemoteException) {
                if (e.message == "Device returned BLOCKED.")
                    error(
                        "The TV is busy. Wait for the PIN on its screen to close, then try again."
                    )
                throw e
            }
        val item = reply.getJSONObject("ITEM")
        val session =
            TvSession(
                token = uid(),
                details = details,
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
        )
    }

    @Synchronized
    fun cancelTv(token: String) {
        expireTv()
        val session = tv?.takeIf { it.token == token } ?: return
        tv = null
        val details = session.details
        runCatching { Device(net, details.peer).put("/pairing/cancel", details.identity()) }
    }

    @Synchronized
    fun finishTv(token: String, code: String): String {
        expireTv()
        completed
            ?.takeIf { it.token == token }
            ?.let {
                return it.id
            }
        val session =
            tv?.takeIf { it.token == token }
                ?: error("The pairing session expired. Request a new PIN on the TV.")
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
                    Device(net, details.peer).put("/pairing/pair", payload)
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
        }
        val device = Device(net, details.peer.copy(auth = session.auth))
        val row = details.record().put("auth", session.auth)
        device.leaf(INPUT + "s").getJSONArray("VALUE")
        if (session.previous == null && matching(store.snapshot(), "tv", row) == null)
            row.put("privacy_setup", device.privacyDefaults())
        val id =
            store.update { state ->
                require(matching(state, "tv", row)?.toString() == session.previous) {
                    "The active TV pairing changed during setup. Choose the TV again."
                }
                remember(state, "tv", row)
            }
        completed = Completed(token, id, session.expires)
        tv = null
        return id
    }

    private fun inspectBar(host: String, pin: String?): Pair<Device, JSONObject> {
        val peer = Endpoint(host, 9000, pin)
        val reply = net.exchange(peer, "GET", INFO, null)
        val info = reply.data.firstItem().getJSONObject("VALUE")
        require(info.string("SETTINGS_ROOT") == "audio_settings") {
            "The selected device did not identify as a SmartCast audio device."
        }
        return Device(net, peer.copy(pin = reply.pin)) to info
    }

    private fun expireBar() {
        if ((bar?.expires ?: 0) <= now()) bar = null
    }

    @Synchronized
    fun openBar(address: String, modelHint: String, hotspot: Boolean): SoundbarPrompt {
        expireBar()
        require(bar == null) { "Setup is already open. Close it or wait ten minutes." }
        val host = net.lanAddress(if (hotspot) net.wifiGateway() else address)
        val saved =
            store.snapshot().rows("devices").find {
                it.string("kind") == "soundbar" && it.string("host") == host
            }
        val (device, info) = inspectBar(host, saved?.getString("pin"))
        val session =
            BarSession(
                uid(),
                device,
                serial(info),
                barModel(info, host, modelHint),
                hotspot,
                now() + 600_000,
            )
        val connection = if (hotspot) null else Soundbar(device).connection()
        bar = session
        return SoundbarPrompt(
            session.token,
            session.model.ifEmpty { "SmartCast soundbar" },
            host,
            hotspot,
            connection,
        )
    }

    private fun activeBar(token: String): BarSession {
        expireBar()
        val session =
            requireNotNull(bar?.takeIf { it.token == token }) {
                "The setup session expired. Choose the soundbar again."
            }
        session.expires = now() + 600_000
        return session
    }

    private fun availableBar(token: String) =
        activeBar(token).also {
            require(it.ssid == null) { "Check the pending Wi-Fi connection first." }
        }

    @Synchronized fun scanBar(token: String) = Soundbar(availableBar(token).device).scan()

    @Synchronized
    fun joinBar(token: String, ssid: String, password: String) {
        val session = availableBar(token)
        Soundbar(session.device).join(ssid, password)
        session.ssid = ssid
    }

    @Synchronized
    fun verifyBar(token: String, manual: String, save: Boolean): VerifiedSoundbar {
        val session = activeBar(token)
        require(!session.hotspot || session.ssid != null) {
            "Join the home Wi-Fi before saving this soundbar."
        }
        val original = session.device.peer
        val hosts =
            when {
                manual.isNotEmpty() -> listOf(net.lanAddress(manual))
                !session.hotspot && session.ssid == null -> listOf(original.host)
                else ->
                    discover("soundbar").map { it.host } +
                        if (session.hotspot) emptyList() else listOf(original.host)
            }
        val matches =
            hosts.distinct().mapNotNull { host ->
                try {
                    val (verified, info) = inspectBar(host, original.pin)
                    val status = Soundbar(verified).connection()
                    if (
                        session.serial.isNotEmpty() && serial(info) != session.serial ||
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
                "Soundbar not verified on the home LAN yet. Retry, or enter its new LAN address."
            else "More than one soundbar matches. Enter its home-network IP address."
        }
        val (host, info, status) = matches.single()
        val name = model(info, session.model).ifEmpty { "SmartCast soundbar" }
        if (save) {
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
            bar = null
        }
        return VerifiedSoundbar(host, name, status)
    }

    @Synchronized
    fun close() {
        tv?.let { cancelTv(it.token) }
        bar = null
    }
}
