/**
 * Interprets the selected device's setting constraints. Pure JSON boundary helpers perform no
 * I/O and persist nothing. Reject unsupported fields and malformed ranges.
 */
package app.lumoremote

import org.json.JSONArray
import org.json.JSONObject

internal fun JSONObject.settingRange(): SettingRange? {
    val low = string("MINIMUM").toIntOrNull() ?: return null
    val high = string("MAXIMUM").toIntOrNull() ?: return null
    val step = string("INCREMENT").toIntOrNull() ?: return null
    if (step <= 0 || high < low) return null
    return SettingRange(low, high, step)
}

internal fun JSONObject.settingChoices() =
    optJSONArray("ELEMENTS")?.values()?.filterIsInstance<String>()?.filter(::safeDeviceText)?.distinct()

internal fun settingValue(value: String, item: JSONObject): Any {
    item.settingChoices()?.let { options ->
        return options.find { it == value } ?: options.singleOrNull { it.equals(value, true) }
            ?: unavailable(Guidance(R.string.issue_select_value))
    }
    val range = requireInputValue(item.settingRange()) { Guidance(R.string.issue_range_read_only) }
    val n = value.toIntOrNull() ?: unavailable(Guidance(R.string.issue_integer_setting))
    requireInput(range.accepts(n)) {
        guidance(R.string.invalid_setting_increment, range.low, range.high, range.step)
    }
    return n
}

/** Only the friendly names are user text. Never treat IDs, PINs, terms or passwords as names. */
internal fun deviceNameType(kind: String, path: String, name: String): String? = when {
    kind !in setOf("tv", "soundbar") -> null
    kind == "tv" && path == "system" && name == "cast_name" -> "T_TEXT_ENTRY_V1"
    path == "cast" && (name == "device_name" || kind == "soundbar" && name == "receiver_name") -> "T_STRING_V1"
    else -> null
}

internal fun JSONObject.deviceNameField(name: String, type: String) =
    string("CNAME") == name && string("TYPE") == type && opt("VALUE") is String && !isNull("HASHVAL")

/** A switch must be able to represent all the advertised values and the current state. */
internal fun MenuEntry.switchChoices(): Pair<String, String>? {
    if (kind != ControlKind.CHOICE || choices.size != 2) return null
    val off = choices.singleOrNull { it.equals("Off", true) } ?: return null
    val on = choices.singleOrNull { it.equals("On", true) } ?: return null
    return if (value.equals(off, true) || value.equals(on, true)) off to on else null
}

/** Only consume recognized result fields. Never display a raw firmware object or arbitrary keys. */
internal fun JSONArray.connectionResults(): String {
    val fields = listOf(
        "DHCP", "LAN", "ETHERNET", "WIRELESS", "GATEWAY", "DNS", "NETWORK",
        "INTERNET", "DOWNLOAD_SPEED", "SPEED", "CONNECTION", "STATUS", "RESULT",
    )
    return rows().take(20).flatMap { row ->
        fields.mapNotNull { key ->
            val value = (row.opt(key) as? String)?.takeIf(::safeDeviceText) ?: return@mapNotNull null
            val label = if (key in setOf("DHCP", "LAN", "DNS")) key else settingLabel(key.lowercase(), "")
            "$label · $value"
        }
    }.distinct().take(16).joinToString("\n")
}

internal fun JSONArray.cecNames() = values().take(32).mapNotNull { row ->
    when (row) {
        is String -> row.takeIf(::safeDeviceText)
        is JSONObject -> listOf("NAME", "DEVICE_NAME", "OSD_NAME").firstNotNullOfOrNull {
            (row.opt(it) as? String)?.takeIf(::safeDeviceText)
        }
        else -> null
    }
}.joinToString("\n")
