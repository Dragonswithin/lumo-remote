/**
 * Defines the messages of a Samsung TV's remote channel on the home network: the channel address
 * with the phone's name and token, key, typing and app commands, the events the TV sends back,
 * which of them answer a connection request, what the TV says about itself and its apps, and the
 * wake-up packet. In memory, and only the wait for that answer can block. The values follow
 * published open-source clients and are not yet confirmed on a TV. Unreadable or oversized input
 * raises [RemoteException] or [IllegalArgumentException]. Nothing is saved or logged, and the token
 * never leaves the caller.
 */
package app.lumoremote

import java.net.SocketTimeoutException
import java.util.Base64
import org.json.JSONException
import org.json.JSONObject

/** One app a TV may have. Web apps start from a deep link, and the TV's own apps do not. */
internal data class SamsungApp(val id: String, val name: String, val deepLink: Boolean)

/** What a TV says about one app. An INSTALLED app may be open: some TVs do not say. */
internal enum class SamsungAppState { MISSING, INSTALLED, HIDDEN, SHOWN }

/** An absent power reading is distinct from standby. The token flag is a hint, never proof of approval. */
internal data class SamsungInfo(
    val name: String,
    val model: String,
    val mac: String?,
    val power: DevicePower? = null,
    val advertisesToken: Boolean = false,
)

internal enum class SamsungKeyAction(val wire: String) {
    CLICK("Click"),
    PRESS("Press"),
    RELEASE("Release"),
}

internal sealed interface SamsungEvent {
    /** The TV accepted the phone. A token arrives the first time, after Allow on the TV. */
    data class Connected(val token: String?) : SamsungEvent

    /** The TV's owner chose Deny, or removed this phone from the TV's list. */
    data object Unauthorized : SamsungEvent

    /** The TV ended the request itself: nobody chose Allow, it is asleep, or it takes no phone remotes. */
    data object TimedOut : SamsungEvent

    data class Failed(val message: String) : SamsungEvent

    data class Apps(val apps: List<SamsungApp>) : SamsungEvent

    /** An event Lumo has no use for, such as another remote joining. */
    data class Other(val name: String) : SamsungEvent
}

internal object SamsungProtocol {
    /** The TV's encrypted port. The unencrypted port of older TVs is not used. */
    const val PORT = 8002
    private const val CHANNEL = "/api/v2/channels/samsung.remote.control"
    private const val MAX_APPS = 500
    private const val MAX_EVENTS_BEFORE_ANSWER = 16
    private const val MAX_NAME_CHARS = 200
    private val TOKEN = Regex("[0-9A-Za-z_-]{1,128}")
    private val APP_ID = Regex("[0-9A-Za-z._-]{1,128}")
    private val MAC = Regex("[0-9A-Fa-f]{2}([:-][0-9A-Fa-f]{2}){5}")

    private val keys =
        mapOf(
            "up" to "KEY_UP",
            "down" to "KEY_DOWN",
            "left" to "KEY_LEFT",
            "right" to "KEY_RIGHT",
            "ok" to "KEY_ENTER",
            "back" to "KEY_RETURN",
            "exit" to "KEY_EXIT",
            "home" to "KEY_HOME",
            "menu" to "KEY_MENU",
            "info" to "KEY_INFO",
            "source" to "KEY_SOURCE",
            "guide" to "KEY_GUIDE",
            "tools" to "KEY_TOOLS",
            "volume-up" to "KEY_VOLUP",
            "volume-down" to "KEY_VOLDOWN",
            "mute" to "KEY_MUTE",
            // The TV has one power key. Turning it on from standby needs the wake-up packet.
            "power-off" to "KEY_POWER",
            "seek-forward" to "KEY_FF",
            "seek-back" to "KEY_REWIND",
            "pause" to "KEY_PAUSE",
            "play" to "KEY_PLAY",
            "stop" to "KEY_STOP",
            "channel-up" to "KEY_CHUP",
            "channel-down" to "KEY_CHDOWN",
            "channel-list" to "KEY_CH_LIST",
            "prev" to "KEY_PRECH",
        )

    /** The name is what the TV shows in its Allow prompt and its list of phones. */
    fun channelPath(name: String, token: String?): String {
        require(name.isNotBlank() && name.length <= 64)
        require(token == null || TOKEN.matches(token))
        // Published clients send standard Base64, whose "+", "/" and "=" need escaping in a query.
        val encoded = Base64.getEncoder().encodeToString(name.toByteArray())
        val query = "name=" + encoded.replace("+", "%2B").replace("/", "%2F").replace("=", "%3D")
        return CHANNEL + "?" + query + (token?.let { "&token=$it" } ?: "")
    }

    /** Samsung's name for one of Lumo's remote keys, or null when the TV has no such key. */
    fun keyName(key: String): String? =
        if (key.length == 1 && key[0] in '0'..'9') "KEY_$key" else keys[key]

    fun key(name: String, action: SamsungKeyAction = SamsungKeyAction.CLICK): String {
        require(Regex("KEY_[A-Z0-9_]{1,32}").matches(name))
        return remote("Cmd" to action.wire, "DataOfCmd" to name, "Option" to "false", "TypeOfRemote" to "SendRemoteKey")
    }

    /** Some TVs wait for a channel notification. It must never contain the field itself. */
    fun textStart(): String = emit(json("event" to "custom.remote.textReceived", "to" to "broadcast"))

    /** The remote channel takes UTF-8. Reject line breaks, control codes and incomplete characters. */
    fun typingError(text: String): Guidance? = when {
        text.length > MAX_TYPED_CHARS -> Guidance(R.string.typing_length)
        text.codePoints().anyMatch {
            Character.isISOControl(it) || it in 0xd800..0xdfff || it == 0x2028 || it == 0x2029
        } -> Guidance(R.string.samsung_typing_characters)
        else -> null
    }

    /** Replaces the text in the field the TV is editing. Send [textEnd] to close its keyboard. */
    fun text(text: String): String {
        require(typingError(text) == null)
        val encoded = Base64.getEncoder().encodeToString(text.toByteArray())
        return remote("Cmd" to encoded, "DataOfCmd" to "base64", "TypeOfRemote" to "SendInputString")
    }

    fun textEnd(): String = remote("TypeOfRemote" to "SendInputEnd")

    fun installedApps(): String = emit(json("event" to "ed.installedApp.get", "to" to "host"))

    private fun validId(id: String) = APP_ID.matches(id) && id != "." && id != ".."

    fun validApp(app: SamsungApp) = validId(app.id) && safeDeviceText(app.name) && app.name == app.name.trim()

    fun launch(app: SamsungApp): String {
        require(validApp(app))
        val data =
            json(
                "action_type" to if (app.deepLink) "DEEP_LINK" else "NATIVE_LAUNCH",
                "appId" to app.id,
                "metaTag" to "",
            )
        return emit(json("event" to "ed.apps.launch", "to" to "host", "data" to data))
    }

    /** The address of one app on the TV. A GET describes the app and a POST opens it. */
    fun appPath(id: String): String {
        require(validId(id))
        return "/api/v2/applications/$id"
    }

    /** Reads the TV's answer about one app. Null means that the answer says nothing useful. */
    fun appState(status: Int, reply: String): SamsungAppState? {
        if (status == 404) return SamsungAppState.MISSING
        if (status != 200) return null
        val app =
            try {
                JSONObject(reply)
            } catch (_: JSONException) {
                return null
            }
        // An app can keep running behind another one, so "visible" is the better sign.
        val sign = listOf("visible", "running").firstOrNull(app::has) ?: return SamsungAppState.INSTALLED
        return if (app.optBoolean(sign)) SamsungAppState.SHOWN else SamsungAppState.HIDDEN
    }

    fun event(message: String): SamsungEvent {
        val reply =
            try {
                JSONObject(message)
            } catch (_: JSONException) {
                throw RemoteException("Device sent an unreadable message.")
            }
        val data = reply.optJSONObject("data")
        return when (val name = reply.optString("event")) {
            "ms.channel.connect" ->
                SamsungEvent.Connected(data?.string("token")?.takeIf(TOKEN::matches))
            "ms.channel.unauthorized" -> SamsungEvent.Unauthorized
            "ms.channel.timeOut" -> SamsungEvent.TimedOut
            "ms.error" -> SamsungEvent.Failed(data?.optString("message").orEmpty().take(MAX_NAME_CHARS))
            "ed.installedApp.get" -> SamsungEvent.Apps(apps(data))
            else -> SamsungEvent.Other(name.take(64))
        }
    }

    /**
     * Reads messages until the TV accepts this phone. The TV may first report other remotes or its
     * own state. The result code UNANSWERED means that the TV was reached and let nobody in.
     */
    fun awaitAccepted(receive: () -> String?): SamsungEvent.Connected {
        repeat(MAX_EVENTS_BEFORE_ANSWER) {
            val text =
                try {
                    receive() ?: throw RemoteException("Device closed the connection.")
                } catch (_: SocketTimeoutException) {
                    throw RemoteException("Device did not answer the connection request.", "UNANSWERED")
                }
            when (val event = event(text)) {
                is SamsungEvent.Connected -> return event
                SamsungEvent.Unauthorized -> throw RemoteException("Device refused this phone.", "UNAUTHORIZED")
                SamsungEvent.TimedOut -> throw RemoteException("Device ended the connection request.", "UNANSWERED")
                is SamsungEvent.Failed -> throw RemoteException("Device reported an error.")
                is SamsungEvent.Apps,
                is SamsungEvent.Other -> Unit
            }
        }
        throw RemoteException("Device did not answer the connection request.")
    }

    /** Reads the TV's own description. Anything without a Samsung model number is refused. */
    fun info(reply: String): SamsungInfo {
        val device =
            try {
                JSONObject(reply).optJSONObject("device")
            } catch (_: JSONException) {
                null
            }
        val model = (device?.opt("modelName") as? String).orEmpty().trim()
        if (device == null || !safeDeviceText(model) || !device.optString("type").equals("Samsung SmartTV", true)) {
            throw RemoteException("Device is not a Samsung TV.")
        }
        return SamsungInfo(
            device.string("name").trim().takeIf(::safeDeviceText).orEmpty(),
            model,
            mac(device.string("wifiMac")),
            when (device.string("PowerState").trim().lowercase()) {
                "on" -> DevicePower.ON
                "off", "standby" -> DevicePower.OFF
                "" -> null
                else -> DevicePower.UNKNOWN
            },
            device.flag("TokenAuthSupport"),
        )
    }

    /** Only a unicast address can identify a TV. Some TVs report a placeholder when wired. */
    fun mac(value: String): String? {
        if (!MAC.matches(value) || value.take(2).toInt(16) and 1 != 0) return null
        return value.lowercase().replace('-', ':').takeUnless { it == "00:00:00:00:00:00" }
    }

    /** Let the owner copy the TV's address with or without separators. For wake packets only. */
    fun wakeAddress(input: String): String? {
        if (input.length != 12 && input.length != 17 || ':' in input && '-' in input) return null
        val address = if (input.length == 12) input.chunked(2).joinToString(":") else input
        return mac(address)
    }

    /** Six bytes of 0xFF, then the TV's hardware address sixteen times. */
    fun wakePacket(value: String): ByteArray {
        val address = requireNotNull(mac(value)).split(':').map { it.toInt(16).toByte() }.toByteArray()
        return ByteArray(6) { 0xFF.toByte() } + List(16) { address }.reduce(ByteArray::plus)
    }

    private fun apps(data: JSONObject?): List<SamsungApp> {
        val rows = data?.optJSONArray("data") ?: return emptyList()
        if (rows.length() > MAX_APPS) throw RemoteException("Device reply exceeded expected size.")
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val id = row.string("appId")
            val name = (row.opt("name") as? String)?.trim() ?: return@mapNotNull null
            SamsungApp(id, name, row.optInt("app_type") == 2).takeIf(::validApp)
        }
    }

    private fun remote(vararg params: Pair<String, String>) =
        json("method" to "ms.remote.control", "params" to json(*params)).toString()

    private fun emit(params: JSONObject) = json("method" to "ms.channel.emit", "params" to params).toString()
}
