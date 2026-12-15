/**
 * Reads and verifies advertised SmartCast settings on a worker. Network setup and terms are
 * read-only in menus. Writes device settings only and reports rejected readbacks.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONObject

internal const val TV_AUDIO = "/menu_native/dynamic/tv_settings/audio/"
internal const val BAR_AUDIO = "/menu_native/dynamic/audio_settings/"
internal const val INPUT = "/menu_native/dynamic/tv_settings/devices/current_input"
internal const val BAR_INPUT = BAR_AUDIO + "input/current_input"
internal const val MOBILE_DEVICES = "system/mobile_devices"
internal const val TV_ADMIN = "system/reset_and_admin"
internal const val TV_FACTORY_RESET = "factory_reset"
internal const val BAR_RESET = "system/reset_defaults"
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
            ?: unavailable(Guidance(R.string.issue_select_value))
    }
    requireInput(listOf("MINIMUM", "MAXIMUM", "INCREMENT").all(item::has)) {
        Guidance(R.string.issue_range_read_only)
    }
    val low = item.getInt("MINIMUM")
    val high = item.getInt("MAXIMUM")
    val step = item.getInt("INCREMENT")
    val n = value.toIntOrNull() ?: unavailable(Guidance(R.string.issue_integer_setting))
    requireInput(SettingRange(low, high, step).accepts(n)) {
        guidance(R.string.invalid_setting_increment, low, high, step)
    }
    return n
}

internal data class AdvertisedSetting(val wire: JSONObject, val live: JSONObject?)

internal class Menus(val device: Device, private val kind: String) {
    private val root =
        when (kind) {
            "tv" -> "tv_settings"
            "soundbar" -> "audio_settings"
            else -> unavailable(Guidance(R.string.issue_unknown_device))
        }
    private val actions = if (kind == "tv") tvActions else barActions
    private val reset = if (kind == "tv") "$TV_ADMIN/$TV_FACTORY_RESET" else BAR_RESET

    private fun folder(path: String): String {
        requireInput(path.isEmpty() || pathPattern.matches(path)) {
            Guidance(R.string.issue_settings_path)
        }
        return if (path.isEmpty()) root else "$root/$path"
    }

    private fun fixed(path: String, name: String) =
        path.substringBefore('/') == "network" ||
            "$path/$name" == TV_TERMS_PATH ||
            (kind == "soundbar" && path.substringBefore('/') == "cast")

    private fun barInput(path: String, name: String, item: JSONObject) =
        kind == "soundbar" && path == "input" && name != "current_input" &&
            Regex("[a-z0-9_]{1,64}").matches(name) && item.string("CNAME") == name &&
            item.string("TYPE") == "T_DEVICE_V1" && item.optJSONObject("VALUE")?.opt("NAME") is String &&
            !item.isNull("HASHVAL")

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
        val label = settingLabel(name, item.string("NAME"))
        val enabled = writable(item)
        if (type in listOf("T_MENU_V1", "T_MATRIX_V1", "T_ROW_V1", "T_HEADER_V1"))
            return MenuEntry(name, label, enabled, ControlKind.MENU, path = full)
        val port = setting.live?.let { barInput(path, name, it) } == true
        if (
            port && !item.flag("READONLY") ||
                type == "T_DEVICE_V1" && kind == "tv" &&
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
                allowEmpty = port,
            )
        if (type == "T_ACTION_V1") {
            val resetAction = full == reset
            val named = kind == "tv" && full in namedActions
            val prompt =
                (when {
                    resetAction -> resetActions[full]
                    named -> namedActions[full]
                    kind == "tv" && full in pictureActions -> pictureActions[full]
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
        val fixed = type in editable && (fixed(path, name) || item.flag("READONLY"))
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

    /** TvInputs owns Full UHD Color. Keep the wire item available to the input picker only. */
    fun browse(path: String) =
        items(path).mapNotNull { (name, item) ->
            if (kind == "tv" && name == "hdmi_color") null else describe(path, name, item)
        }

    fun mobileDevices(phoneId: String): List<MenuEntry> {
        val list =
            device
                .get("/menu_native/dynamic/tv_settings/$MOBILE_DEVICES")
                .items()
                .find { it.string("TYPE") == "T_LIST_PAIRED_DEVICES_V1" }
                ?.optJSONArray("VALUE") ?: unavailable(Guidance(R.string.issue_paired_devices))
        return (0 until list.length()).map { index ->
            val record = list.optJSONObject(index)
            val label = (record?.opt("DEVICE NAME") as? String)?.trim().orEmpty()
            val current = phoneId.isNotBlank() && record?.opt("DEVICE ID") == phoneId
            MenuEntry(
                "mobile_$index",
                label,
                false,
                ControlKind.INFO,
                valueLabel = if (current) R.string.mobile_current else R.string.mobile_paired,
            )
        }
    }

    @JvmOverloads
    fun change(
        path: String,
        name: String,
        value: Any,
        known: AdvertisedSetting? = null,
        beforeWrite: (Any) -> Unit = {},
    ): Any {
        requireInput(!fixed(path, name) && Regex("[a-z0-9_]+").matches(name)) {
            Guidance(R.string.issue_blocked_setting)
        }
        val setting =
            known ?: items(path)[name] ?: unavailable(Guidance(R.string.issue_missing_setting))
        val item = setting.wire
        val port = setting.live?.let { barInput(path, name, it) } == true
        if (
            port || item.string("TYPE") == "T_DEVICE_V1" && kind == "tv" &&
                (name == "name_input" || path == "devices/name_input")
        ) {
            requireInput(writable(item)) { Guidance(R.string.issue_rename_input) }
            val endpoint = if (port) BAR_AUDIO + "input/$name" else {
                val inputPath = if (path == "devices/name_input") "devices/$name" else path
                requireInput(Regex("devices/[a-z0-9_]+").matches(inputPath)) {
                    Guidance(R.string.issue_rename_input_only)
                }
                "/menu_native/dynamic/${folder(inputPath)}/name_input"
            }
            val text = value.toString().trim()
            requireInput(port && value == "" || printableName(text)) { Guidance(R.string.issue_input_name) }
            val leaf = device.leaf(endpoint)
            requireInput(writable(leaf) && (!port || barInput(path, name, leaf))) {
                Guidance(R.string.issue_name_read_only)
            }
            val previous = leaf.optJSONObject("VALUE")?.string("NAME").orEmpty()
            if (previous == text) return text
            beforeWrite(previous)
            device.modify(
                endpoint,
                leaf,
                json(
                    "NAME" to text,
                    "METADATA" to leaf.optJSONObject("VALUE")?.opt("METADATA").let { it ?: "" },
                ),
            )
            requireInput((device.value(endpoint) as? JSONObject)?.opt("NAME") == text) {
                Guidance(R.string.issue_name_unconfirmed)
            }
            return text
        }
        requireInput(kind != "soundbar" || path != "input") { Guidance(R.string.issue_rename_input) }
        requireInput(setting.live != null && (known != null || item.string("TYPE") in editable)) {
            Guidance(R.string.issue_not_editable)
        }
        val endpoint = "/menu_native/dynamic/${folder(path)}/$name"
        fun leaf() = device.get(endpoint).items().first { it.string("CNAME") == name }
        val current = leaf()
        requireInput(writable(item) && writable(current)) {
            Guidance(R.string.issue_setting_disabled)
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
        beforeWrite(current.get("VALUE"))
        device.modify(endpoint, current, target)
        val actual = leaf().get("VALUE")
        requireInput(
            actual == target ||
                marked && actual.toString().removeSuffix("*") == target.toString().removeSuffix("*")
        ) {
            Guidance(R.string.issue_readback_failed)
        }
        return actual
    }

    fun action(
        path: String,
        name: String,
        confirmation: String = "",
        valueName: String = "",
        beforeWrite: () -> Unit = {},
    ): Boolean {
        val full = listOf(path, name).filter(String::isNotEmpty).joinToString("/")
        val named = kind == "tv" && full in namedActions
        requireInput(full in actions || full == reset || named) {
            Guidance(R.string.issue_blocked_action)
        }
        requireInput(full != reset || confirmation == "RESET") {
            Guidance(R.string.issue_confirm_reset)
        }
        val text = valueName.trim()
        if (named) pictureNameError(text, emptyList())?.let(::invalidInput)
        val endpoint = "/menu_native/dynamic/${folder(path)}/$name"
        val item = device.leaf(endpoint)
        requireInput(
            item.string("CNAME") == name && item.string("TYPE") == "T_ACTION_V1" && writable(item)
        ) {
            Guidance(R.string.issue_unsupported_action)
        }
        beforeWrite()
        return try {
            device.modify(endpoint, item, if (named) text else item.get("VALUE"), "ACTION")
            true
        } catch (e: IOException) {
            false
        }
    }
}

internal fun Device.enableQuickStart(): Boolean {
    val menu = Menus(this, "tv")
    return try {
        val mode = menu.items("system")["power_mode"] ?: return false
        val quick =
            menu.describe("system", "power_mode", mode)?.choices?.find {
                it.replace(" ", "").equals("QuickStart", ignoreCase = true)
            } ?: return false
        menu.change("system", "power_mode", quick, mode) == quick
    } catch (_: Exception) {
        // Some TVs expose system settings only after the setup Wi-Fi handoff.
        false
    }
}
