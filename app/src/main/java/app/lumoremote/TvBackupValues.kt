/**
 * Defines TV settings that can be copied and how a verified TV relates to a local backup.
 * Pure rules for worker use. No I/O or persistence. Rejects unsafe paths, invalid menu values
 * and ambiguous model matches before they can be saved or submitted to a device.
 */
package app.lumoremote

import org.json.JSONObject

internal const val BACKUP_PAIR = "settings_pair"
internal const val BACKUP_MODE = "picture/picture_mode"
internal const val MAX_TV_VALUES = 512

private val menuKey = Regex("[a-z0-9_]{1,64}")
private val sourceKey = Regex("[a-f0-9]{64}")
private val inputFolder = Regex("devices/[a-z0-9_]+")
private val calibration = "picture/color_calibration"
private val sensitive =
    Regex(
        "(^|_)(password|passcode|secret|auth|token|key|pin|ssid|wifi|network|account|parental|pairing|terms|tos)($|_)"
    )

private val transientSettings = setOf(
    "current_input", "current_inputs", "blank_screen", "screen_off", "sleep_timer", "mute", "volume",
    "factory_reset", "store_demo", "device_discovery", "cast_name", "lock_unlock_picture_mode",
    "reset_defaults", "power", "soft_ap_mode", "system_information", "mobile_devices",
)

internal fun validTvFolder(path: String): Boolean {
    if (path.isEmpty()) return true
    val parts = path.split('/')
    if (path.length > 220 || parts.size > 6 || parts.any {
            !menuKey.matches(it) || sensitive.containsMatchIn(it) || it in transientSettings
        }) return false
    return when (parts.first()) {
        "picture" -> parts.none { it in setOf("calibration_tests", "picture_mode_edit", "test_patterns") }
        "audio", "closed_captions", "accessibility", "timers", "channels", "tuner" -> true
        "devices" -> parts.size <= 2 ||
            parts.size == 3 && parts.last() in setOf("picture_size", "picture_position")
        "system" -> parts.size == 1 || parts[1] in setOf("cec", "local_time_settings", "accessibility") ||
            path == TV_ADMIN || path == "$TV_ADMIN/advertising"
        else -> false
    }
}

private fun copyable(path: String, kind: ControlKind): Boolean {
    val folder = path.substringBeforeLast('/', "")
    val name = path.substringAfterLast('/')
    if (folder.isEmpty() || !validTvFolder(folder) || !menuKey.matches(name)) return false
    if (name in transientSettings || sensitive.containsMatchIn(name)) return false
    if (kind == ControlKind.TEXT) return inputFolder.matches(folder) && name == "name_input"
    if (kind != ControlKind.CHOICE && kind != ControlKind.RANGE) return false
    if (folder == "devices/name_input" || name == "name_input") return false
    if (folder.startsWith(TV_ADMIN)) {
        return path == "$TV_ADMIN/power_indicator" || privacyControls.any { it.folder == folder && it.name == name }
    }
    if (folder == "system") {
        return name in setOf("aspect_ratio", "menu_language", "power_mode", "power_indicator", "power_on_input")
    }
    if (folder == calibration && name in setOf("picture_mode", "color_temperature")) return false
    return true
}

internal fun safeBackupText(text: String, limit: Int = 100) =
    text.length in 1..limit && text.isNotBlank() &&
        text.none { it.isISOControl() || it.category == CharCategory.FORMAT }

internal data class TvProfile(val identity: String, val model: String, val pairing: String) {
    init {
        require(sourceKey.matches(identity) && sourceKey.matches(pairing))
        require(model.isEmpty() || safeBackupText(model))
    }

    fun accepts(source: TvProfile): Boolean {
        if (identity == source.identity) return model.isEmpty() || source.model.isEmpty() || sameModel(source)
        return sameModel(source)
    }

    private fun sameModel(other: TvProfile) = model.isNotBlank() && model.equals(other.model, ignoreCase = true)

    companion object {
        fun verified(record: JSONObject, info: JSONObject): TvProfile {
            val number = serial(info)
            val saved = record.string("serial")
            requireInput(
                record.string("kind") == "tv" && info.string("SETTINGS_ROOT") == "tv_settings" &&
                    (saved.isBlank() || saved == number)
            ) { Guidance(R.string.issue_active_pairing_changed) }
            val model = sequenceOf(info, info.optJSONObject("SYSTEM_INFO"))
                .mapNotNull { it?.string("MODEL_NAME")?.trim() }
                .firstOrNull { safeBackupText(it) }
                ?.takeUnless {
                    it.lowercase() in setOf("tv", "display", "smartcast", "vizio", "vizio tv", "unknown", "n/a")
                }.orEmpty()
            val pairing = pairingKey(record)
            return TvProfile(deviceKey(number) ?: pairing, model, pairing)
        }

        fun savedIdentity(record: JSONObject) = deviceKey(record.string("serial")) ?: pairingKey(record)

        private fun pairingKey(record: JSONObject): String {
            val epoch = record.string(BACKUP_PAIR).ifBlank { record.getString("id") }
            require(epoch.isNotBlank())
            return SmartCastProtocol.sha256Hex("pair:$epoch".toByteArray())
        }

        private fun deviceKey(number: String): String? {
            // A missing or placeholder serial can never link a reset to a different device.
            val stable = number.takeIf {
                safeBackupText(it) && it.any { c -> c != '0' } &&
                    it.lowercase() !in setOf("unknown", "none", "n/a", "null")
            }
            return stable?.let { SmartCastProtocol.sha256Hex("tv:$it".toByteArray()) }
        }
    }
}

internal data class TvSettingValue(
    val path: String,
    val label: String,
    val kind: ControlKind,
    val value: String,
) {
    init {
        require(copyable(path, kind) && safeBackupText(label) && safeBackupText(value))
        if (kind == ControlKind.RANGE) require(value.toIntOrNull() != null)
        if (kind == ControlKind.TEXT) require(printableName(value) && value == value.trim())
    }

    val folder get() = path.substringBeforeLast('/')
    val name get() = path.substringAfterLast('/')
    val privacy get() = privacyControls.any { it.folder == folder && it.name == name }
    val group get() = if (privacy) "privacy" else path.substringBefore('/')
    val modeDependent get() = group == "picture" && path != BACKUP_MODE

    // Presets can reset subordinate controls. Language and power management go last.
    val order: Int get() = when (path) {
        BACKUP_MODE, "audio/equalizer/audio_mode" -> 0
        "picture/more_picture/color_temperature", "audio/tv_speakers",
        "picture/auto_brightness_control", "system/local_time_settings/automatic_time" -> 1
        "system/menu_language" -> 3
        "system/power_mode" -> 4
        else -> 2
    }

    fun sameValue(other: TvSettingValue): Boolean =
        path == other.path && kind == other.kind &&
            if (kind == ControlKind.CHOICE) value.equals(other.value, true) else value == other.value

    companion object {
        fun from(folder: String, entry: MenuEntry): TvSettingValue? {
            val path = "$folder/${entry.name}"
            if (entry.fixed || !copyable(path, entry.kind)) return null
            val raw = entry.value ?: return null
            val value = normalizeSetting(path, raw)
            if (!safeBackupText(value)) return null
            if (entry.kind == ControlKind.TEXT && (!printableName(value) || value != value.trim())) return null
            if (entry.kind == ControlKind.RANGE && value.toIntOrNull() == null) return null
            val title = entry.label.takeIf { safeBackupText(it) } ?: settingLabel(entry.name, "")
            return TvSettingValue(path, title, entry.kind, value)
        }
    }
}

private fun normalizeSetting(path: String, value: String) =
    if (path == BACKUP_MODE || path == "picture/more_picture/color_temperature") value.removeSuffix("*")
    else value

internal data class LiveTvSetting(val saved: TvSettingValue, val entry: MenuEntry, val available: Boolean) {
    fun accepts(value: TvSettingValue): Boolean {
        if (!available || entry.fixed || !entry.enabled || saved.path != value.path || saved.kind != value.kind) {
            return false
        }
        return if (value.kind == ControlKind.CHOICE)
            entry.choices.any { normalizeSetting(value.path, it).equals(value.value, ignoreCase = true) }
        else entry.inputError(value.value) == null
    }
}
