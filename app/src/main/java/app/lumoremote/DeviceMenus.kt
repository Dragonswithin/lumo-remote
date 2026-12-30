/**
 * Reads and verifies advertised SmartCast settings on a worker. Network setup uses dedicated
 * device adapters. TV controls require a live entry and respect hidden flags. A hidden HDMI
 * color value stays readable. Terms stay read-only. No persistence. Reports rejected readbacks.
 * Refuses to turn Game Low Latency off where the rule in LowLatency.kt needs it.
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
internal const val PICTURE_LOCK = "lock_unlock_picture_mode"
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

private fun JSONObject.allows(key: String, expected: Boolean) =
    !has(key) || when (string(key).trim().lowercase()) {
        "1", "true" -> expected
        "0", "false" -> !expected
        else -> false
    }

internal fun settingEnabled(item: JSONObject) = item.allows("ENABLED", true)

internal fun writable(item: JSONObject) =
    settingEnabled(item) && item.allows("READONLY", false) && item.allows("HIDDEN", false)

private fun excludedField(path: String, name: String) =
    name == PICTURE_LOCK || path == "network/hidden_network_info" ||
        name.substringAfterLast('_') in setOf("password", "pin")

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
        excludedField(path, name) || path.substringBefore('/') == "network" ||
            path.startsWith("system/system_information") ||
            path.substringBefore('/') == "cast" && deviceNameType(kind, path, name) == null

    private fun barInput(path: String, name: String, item: JSONObject) =
        kind == "soundbar" && path == "input" && name != "current_input" &&
            Regex("[a-z0-9_]{1,64}").matches(name) && item.string("CNAME") == name &&
            item.string("TYPE") == "T_DEVICE_V1" && item.optJSONObject("VALUE")?.opt("NAME") is String &&
            !item.isNull("HASHVAL")

    private fun listing(view: String, path: String) =
        device.get("/menu_native/$view/${folder(path)}")
            .items()
            .filter { it.has("CNAME") }
            .associateBy { it.getString("CNAME") }

    fun liveItems(path: String) = listing("dynamic", path)

    fun items(path: String): Map<String, AdvertisedSetting> {
        val static = listing("static", path)
        val live = liveItems(path)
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
        if (excludedField(path, name)) return null
        // The static port menu includes a factory default even if the port is unavailable.
        if (kind == "tv" && name == "hdmi_color" && setting.live?.string("VALUE").isNullOrBlank()) return null
        val type = item.string("TYPE")
        val full = listOf(path, name).filter(String::isNotEmpty).joinToString("/")
        val label = settingLabel(name, item.string("NAME"))
        val enabled = writable(item)
        if (path == "network" && name == MANUAL_SETUP) {
            val ip = setting.live?.let(IpSettings::read) ?: return null
            if (!enabled) return null
            return MenuEntry(name, label, true, ControlKind.IP, ip = ip)
        }
        if (type == "T_TEST_CONNECTION_V1" && full == "network/test_connection/test_connection_results") {
            val results = setting.live?.optJSONArray("VALUE")?.connectionResults() ?: return null
            return MenuEntry(
                name, label, false, ControlKind.INFO, results,
                valueLabel = if (results.isEmpty()) R.string.no_test_results else null,
            )
        }
        if (kind == "tv" && type == "T_LIST_CEC_DEVICE_V1" && full == "system/cec/device_discovery") {
            val devices = setting.live?.optJSONArray("VALUE")?.cecNames() ?: return null
            return MenuEntry(
                name, label, false, ControlKind.INFO, devices,
                valueLabel = if (devices.isEmpty()) R.string.no_cec_devices else null,
            )
        }
        val nameType = deviceNameType(kind, path, name)
        if (nameType != null && type == nameType && setting.live?.deviceNameField(name, nameType) == true) {
            return MenuEntry(
                name,
                label,
                enabled,
                ControlKind.TEXT,
                value = setting.live.getString("VALUE"),
                max = 24,
                fixed = !item.allows("READONLY", false),
                confirm = R.string.confirm_device_name,
            )
        }
        if (type in listOf("T_MENU_V1", "T_MATRIX_V1", "T_ROW_V1", "T_HEADER_V1"))
            return MenuEntry(name, label, enabled, ControlKind.MENU, path = full)
        val port = setting.live?.let { barInput(path, name, it) } == true
        if (port && item.allows("READONLY", false) || tvInput(path, name, item) &&
            (path != "devices/name_input" || item.allows("READONLY", false))
        )
            return MenuEntry(
                name,
                label,
                enabled && setting.live != null,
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
                enabled && setting.live != null,
                ControlKind.ACTION,
                confirm = prompt,
                typed = if (resetAction) "RESET" else null,
                named = if (named) 24 else null,
            )
        }
        if (setting.live == null) return null
        val value = rawValue?.takeUnless { it == JSONObject.NULL }?.toString()
        val fixed = type in editable && (fixed(path, name) || !item.allows("READONLY", false) || nameType != null)
        if (type in editable) {
            item.settingChoices()?.let {
                return MenuEntry(
                    name,
                    label,
                    enabled && !fixed && it.isNotEmpty() &&
                        !(setting.live.isNull("VALUE") && setting.live.isNull("HASHVAL")),
                    ControlKind.CHOICE,
                    value = value,
                    choices = it,
                    fixed = fixed,
                )
            }
            item.settingRange()?.let { range ->
                return MenuEntry(
                    name,
                    label,
                    enabled && !fixed && range.lastIndex > 0L,
                    ControlKind.RANGE,
                    value = value,
                    min = range.low,
                    max = range.high,
                    step = range.step,
                    fixed = fixed,
                )
            }
        }
        if (
            (type in editable ||
                type in
                    listOf(
                        "T_STRING_V1",
                        "T_TEXT_ENTRY_V1",
                        "T_IP_ADDRESS_V1",
                        "T_DATE_V1",
                        "T_MAC_ADDRESS_V1",
                        "T_IETF_2822_STRING_V1",
                    )) && (rawValue is Number || rawValue is String && rawValue.isNotEmpty())
        )
            return MenuEntry(name, label, enabled && !fixed, ControlKind.INFO, value, fixed = fixed)
        return null
    }

    fun browse(path: String, entries: Map<String, AdvertisedSetting> = items(path)) =
        entries.mapNotNull { (name, item) ->
            val entry = describe(path, name, item) ?: return@mapNotNull null
            // A static folder can lead to live children. A factory action alone proves no support.
            when {
                kind != "tv" -> entry
                name != "hdmi_color" && !item.wire.allows("HIDDEN", false) -> null
                item.live == null && entry.kind != ControlKind.MENU -> null
                else -> entry
            }
        }

    private fun tvInput(path: String, name: String, item: JSONObject) =
        kind == "tv" && item.string("TYPE") == "T_DEVICE_V1" && item.string("CNAME") == name &&
            item.optJSONObject("VALUE")?.opt("NAME") is String && !item.isNull("HASHVAL") &&
            (path == "devices/name_input" || name == "name_input" && Regex("devices/[a-z0-9_]+").matches(path))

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
        val nameType = deviceNameType(kind, path, name)
        if (nameType != null) {
            val text = value.toString().trim()
            requireInput(value is String && printableName(text)) { Guidance(R.string.issue_input_name) }
            val endpoint = "/menu_native/dynamic/${folder(path)}/$name"
            requireInput(writable(item) && setting.live?.deviceNameField(name, nameType) == true) {
                Guidance(R.string.issue_setting_disabled)
            }
            val current = device.leaf(endpoint)
            requireInput(writable(current) && current.deviceNameField(name, nameType)) {
                Guidance(R.string.issue_setting_disabled)
            }
            val previous = current.getString("VALUE")
            if (previous == text) return text
            beforeWrite(previous)
            device.modify(endpoint, current, text)
            val actual = device.leaf(endpoint)
            requireInput(actual.deviceNameField(name, nameType) && actual.opt("VALUE") == text) {
                Guidance(R.string.issue_readback_failed)
            }
            return text
        }
        val port = setting.live?.let { barInput(path, name, it) } == true
        if (port || setting.live?.let { tvInput(path, name, it) } == true) {
            requireInput(writable(item)) { Guidance(R.string.issue_rename_input) }
            val inputPath = if (path == "devices/name_input") "devices/$name" else path
            val endpoint = if (port) BAR_AUDIO + "input/$name"
                else "/menu_native/dynamic/${folder(inputPath)}/name_input"
            fun matches(leaf: JSONObject) =
                if (port) barInput(path, name, leaf) else tvInput(inputPath, "name_input", leaf)
            val text = value.toString().trim()
            requireInput(port && value == "" || printableName(text)) { Guidance(R.string.issue_input_name) }
            val leaf = device.leaf(endpoint)
            requireInput(writable(leaf) && matches(leaf)) {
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
            val actual = device.leaf(endpoint)
            requireInput(matches(actual) && actual.optJSONObject("VALUE")?.opt("NAME") == text) {
                Guidance(R.string.issue_name_unconfirmed)
            }
            return text
        }
        requireInput(kind != "soundbar" || path != "input") { Guidance(R.string.issue_rename_input) }
        requireInput(setting.live != null && item.string("CNAME") == name && item.string("TYPE") in editable) {
            Guidance(R.string.issue_not_editable)
        }
        val endpoint = "/menu_native/dynamic/${folder(path)}/$name"
        fun leaf() = requireInputValue(device.get(endpoint).items().singleOrNull { it.string("CNAME") == name }) {
            Guidance(R.string.issue_missing_setting)
        }
        val current = leaf()
        requireInput(writable(item) && writable(current) && !current.isNull("HASHVAL") && !current.isNull("VALUE") &&
            (!current.has("TYPE") || current.string("TYPE") == item.string("TYPE"))
        ) {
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
        if (kind == "tv" && path == MORE_PICTURE && name == LOW_LATENCY && target.toString().equals("Off", true)) {
            requireInput(!device.needsLowLatency(device.picturePreset())) { Guidance(R.string.locked_low_latency) }
        }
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
            item.string("CNAME") == name && item.string("TYPE") == "T_ACTION_V1" && writable(item) &&
                !item.isNull("HASHVAL") && (named || !item.isNull("VALUE"))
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

internal fun Device.enableQuickStart(): QuickStartState {
    val menu = Menus(this, "tv")
    return try {
        val mode = menu.items("system")["power_mode"] ?: return QuickStartState.UNAVAILABLE
        if (mode.live == null) return QuickStartState.UNVERIFIED
        val quick =
            menu.describe("system", "power_mode", mode)?.choices?.find {
                it.replace(" ", "").equals("QuickStart", ignoreCase = true)
            } ?: return QuickStartState.UNAVAILABLE
        if (menu.change("system", "power_mode", quick, mode) == quick) QuickStartState.VERIFIED
        else QuickStartState.UNVERIFIED
    } catch (_: Exception) {
        QuickStartState.UNVERIFIED
    }
}
