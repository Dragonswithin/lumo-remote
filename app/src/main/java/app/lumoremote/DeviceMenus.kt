/**
 * Reads and verifies advertised SmartCast settings on a worker. Writes device settings only and
 * reports rejected readbacks.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONObject

internal const val TV_AUDIO = "/menu_native/dynamic/tv_settings/audio/"
internal const val BAR_AUDIO = "/menu_native/dynamic/audio_settings/"
internal const val INPUT = "/menu_native/dynamic/tv_settings/devices/current_input"
internal const val BAR_INPUT = BAR_AUDIO + "input/current_input"
internal const val MOBILE_DEVICES = "system/mobile_devices"
internal val barSettings =
    listOf("volume", "mute", "eq", "bass", "treble", "subwoofer", "trusurround", "truvolume")
internal val editable = setOf("T_LIST_V1", "T_LIST_X_V1", "T_VALUE_V1", "T_VALUE_ABS_V1")
private val pathPattern = Regex("[a-z0-9_]+(/[a-z0-9_]+)*")

internal fun printableName(value: String) =
    value.codePointCount(0, value.length) in 1..24 &&
        value.codePoints().noneMatch {
            Character.isISOControl(it) ||
                (it != 32 &&
                    Character.getType(it) in
                        listOf(
                            Character.UNASSIGNED.toInt(),
                            Character.PRIVATE_USE.toInt(),
                            Character.FORMAT.toInt(),
                            Character.SPACE_SEPARATOR.toInt(),
                            Character.LINE_SEPARATOR.toInt(),
                            Character.PARAGRAPH_SEPARATOR.toInt(),
                            Character.SURROGATE.toInt(),
                        ))
        }

internal fun writable(item: JSONObject) =
    !item.string("ENABLED").equals("false", true) && !item.flag("READONLY")

internal fun settingValue(value: String, item: JSONObject): Any {
    item.optJSONArray("ELEMENTS")?.values()?.let { options ->
        return options.filterIsInstance<String>().find { it.equals(value, true) }
            ?: error("Choose one of the advertised values: ${options.joinToString()}.")
    }
    require(listOf("MINIMUM", "MAXIMUM", "INCREMENT").all(item::has)) {
        "The device did not advertise a writable range."
    }
    val low = item.getInt("MINIMUM")
    val high = item.getInt("MAXIMUM")
    val step = item.getInt("INCREMENT")
    val n = value.toIntOrNull() ?: error("This setting takes an integer.")
    require(step > 0 && n in low..high && (n.toLong() - low) % step == 0L) {
        "Choose a value from $low through $high in steps of $step."
    }
    return n
}

internal data class AdvertisedSetting(val wire: JSONObject, val live: JSONObject?)

internal class Menus(val device: Device, private val kind: String) {
    private val root =
        when (kind) {
            "tv" -> "tv_settings"
            "soundbar" -> "audio_settings"
            else -> error("Unknown device.")
        }
    private val actions = if (kind == "tv") tvActions else barActions
    private val reset =
        if (kind == "tv") "system/reset_and_admin/factory_reset" else "system/reset_defaults"

    private fun folder(path: String): String {
        require(path.isEmpty() || pathPattern.matches(path)) { "Invalid settings path." }
        return if (path.isEmpty()) root else "$root/$path"
    }

    private fun fixed(path: String) =
        path.substringBefore('/') == "network" ||
            (kind == "soundbar" && path.substringBefore('/') == "cast")

    fun items(path: String): Map<String, AdvertisedSetting> {
        val folder = folder(path)
        fun listing(view: String) =
            device
                .get("/menu_native/$view/$folder")
                .items()
                .filter { it.has("CNAME") }
                .associateBy { it.getString("CNAME") }
        val static = listing("static")
        val live = listing("dynamic")
        return (static.keys + live.keys).associateWith { key ->
            val current = live[key]
            AdvertisedSetting((static[key] ?: JSONObject()).merge(current ?: JSONObject()), current)
        }
    }

    fun describe(
        path: String,
        name: String,
        setting: AdvertisedSetting,
        rawValue: Any? = setting.wire.opt("VALUE"),
    ): MenuEntry? {
        val item = setting.wire
        if (name == "set_wifi_password") return null
        val type = item.string("TYPE")
        val full = listOf(path, name).filter(String::isNotEmpty).joinToString("/")
        val label = item.string("NAME").ifEmpty { name }
        val enabled = writable(item)
        if (type in listOf("T_MENU_V1", "T_MATRIX_V1", "T_ROW_V1", "T_HEADER_V1"))
            return MenuEntry(name, label, enabled, ControlKind.MENU, path = full)
        if (
            type == "T_DEVICE_V1" &&
                kind == "tv" &&
                (path == "devices/name_input" && !item.flag("READONLY") ||
                    name == "name_input" && Regex("devices/[a-z0-9_]+").matches(path))
        )
            return MenuEntry(
                name,
                label,
                enabled,
                ControlKind.TEXT,
                value = item.optJSONObject("VALUE")?.string("NAME").orEmpty(),
                max = 24,
            )
        if (type == "T_ACTION_V1") {
            val resetAction = full == reset
            val named = kind == "tv" && full in namedActions
            val prompt =
                (when {
                    resetAction -> resetActions[full]
                    named -> namedActions[full]
                    else -> actions[full]
                }) ?: return null
            return MenuEntry(
                name,
                label,
                enabled,
                ControlKind.ACTION,
                confirm = prompt,
                typed = if (resetAction) "RESET" else null,
                named = if (named) 24 else null,
            )
        }
        if (setting.live == null) return null
        val value = rawValue?.takeUnless { it == JSONObject.NULL }?.toString()
        val fixed = type in editable && (fixed(path) || item.flag("READONLY"))
        if (type in editable) {
            item.optJSONArray("ELEMENTS")?.let {
                return MenuEntry(
                    name,
                    label,
                    enabled && !fixed,
                    ControlKind.CHOICE,
                    value = value,
                    choices = it.values().map(Any::toString),
                    fixed = fixed,
                )
            }
            if (listOf("MINIMUM", "MAXIMUM", "INCREMENT").all(item::has))
                return MenuEntry(
                    name,
                    label,
                    enabled && !fixed,
                    ControlKind.RANGE,
                    value = value,
                    min = item.getInt("MINIMUM"),
                    max = item.getInt("MAXIMUM"),
                    step = item.getInt("INCREMENT"),
                    fixed = fixed,
                )
        }
        if (
            (type in editable ||
                type in
                    listOf(
                        "T_STRING_V1",
                        "T_IP_ADDRESS_V1",
                        "T_DATE_V1",
                        "T_MAC_ADDRESS_V1",
                        "T_IETF_2822_STRING_V1",
                    )) && (rawValue is Number || rawValue is String && rawValue.isNotEmpty())
        )
            return MenuEntry(name, label, enabled && !fixed, ControlKind.INFO, value, fixed = fixed)
        return null
    }

    fun browse(path: String) = items(path).mapNotNull { (name, item) -> describe(path, name, item) }

    fun mobileDevices(phoneId: String): List<MenuEntry> {
        val list =
            device
                .get("/menu_native/dynamic/tv_settings/$MOBILE_DEVICES")
                .items()
                .find { it.string("TYPE") == "T_LIST_PAIRED_DEVICES_V1" }
                ?.optJSONArray("VALUE") ?: error("The TV did not report its paired mobile devices.")
        return (0 until list.length()).map { index ->
            val record = list.optJSONObject(index)
            val label = (record?.opt("DEVICE NAME") as? String)?.trim().orEmpty()
            val current = phoneId.isNotBlank() && record?.opt("DEVICE ID") == phoneId
            MenuEntry(
                "mobile_$index",
                label.ifEmpty { "Unnamed device" },
                false,
                ControlKind.INFO,
                if (current) "This phone" else "Paired",
            )
        }
    }

    fun change(path: String, name: String, value: Any, known: AdvertisedSetting? = null): Any {
        require(!fixed(path) && Regex("[a-z0-9_]+").matches(name)) {
            "This setting cannot be changed from the remote."
        }
        val setting =
            known ?: items(path)[name] ?: error("The device did not advertise that setting.")
        val item = setting.wire
        if (
            item.string("TYPE") == "T_DEVICE_V1" &&
                kind == "tv" &&
                (name == "name_input" || path == "devices/name_input")
        ) {
            require(!item.flag("READONLY")) { "This input cannot be renamed." }
            val inputPath = if (path == "devices/name_input") "devices/$name" else path
            require(Regex("devices/[a-z0-9_]+").matches(inputPath)) {
                "Only TV inputs can be renamed."
            }
            val text = value.toString().trim()
            require(printableName(text)) { "Use 1 to 24 printable characters." }
            val endpoint = "/menu_native/dynamic/${folder(inputPath)}/name_input"
            val leaf = device.leaf(endpoint)
            require(writable(leaf)) { "The TV marks this input's name read-only." }
            device.modify(
                endpoint,
                leaf,
                json(
                    "NAME" to text,
                    "METADATA" to leaf.optJSONObject("VALUE")?.opt("METADATA").let { it ?: "" },
                ),
            )
            require((device.value(endpoint) as? JSONObject)?.string("NAME") == text) {
                "The TV did not confirm the new name."
            }
            return text
        }
        require(setting.live != null && (known != null || item.string("TYPE") in editable)) {
            "The device did not advertise an editable setting."
        }
        val endpoint = "/menu_native/dynamic/${folder(path)}/$name"
        fun leaf() = device.get(endpoint).items().first { it.string("CNAME") == name }
        val current = leaf()
        require(writable(item) && writable(current)) {
            "The TV marks this setting disabled or read-only."
        }
        val marked =
            path.startsWith("picture") && name in listOf("color_temperature", "picture_mode")
        val merged = item.copyJson().merge(current)
        val wanted =
            if (marked)
                merged.optJSONArray("ELEMENTS")?.values()?.find {
                    it.toString().removeSuffix("*") == value.toString().removeSuffix("*")
                } ?: value
            else value
        val target = settingValue(wanted.toString(), merged)
        if (current.get("VALUE") == target) return target
        device.modify(endpoint, current, target)
        val actual = leaf().get("VALUE")
        require(
            actual == target ||
                marked && actual.toString().removeSuffix("*") == target.toString().removeSuffix("*")
        ) {
            "TV acknowledged the request but reported $actual on readback."
        }
        return actual
    }

    fun action(
        path: String,
        name: String,
        confirmation: String = "",
        valueName: String = "",
    ): Boolean {
        val full = listOf(path, name).filter(String::isNotEmpty).joinToString("/")
        val named = kind == "tv" && full in namedActions
        require(full in actions || full == reset || named) {
            "This action is not available from the remote."
        }
        require(full != reset || confirmation == "RESET") { "Type RESET to confirm this reset." }
        val text = valueName.trim()
        require(!named || printableName(text)) { "Use 1 to 24 printable characters for the name." }
        val endpoint = "/menu_native/dynamic/${folder(path)}/$name"
        val item = device.leaf(endpoint)
        require(
            item.string("CNAME") == name && item.string("TYPE") == "T_ACTION_V1" && writable(item)
        ) {
            "The device does not offer that action right now."
        }
        return try {
            device.modify(endpoint, item, if (named) text else item.get("VALUE"), "ACTION")
            true
        } catch (e: IOException) {
            false
        }
    }
}
