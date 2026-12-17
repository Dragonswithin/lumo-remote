/**
 * Defines settings that can be copied and how a verified TV or soundbar relates to a local backup.
 * Pure rules for worker use. No I/O or persistence. Rejects unsafe paths, invalid menu values
 * and ambiguous model matches before they can be saved or submitted to a device.
 */
package app.lumoremote

import org.json.JSONObject

internal const val BACKUP_PAIR = "settings_pair"
internal const val BACKUP_MODE = "picture/picture_mode"
internal const val MAX_SETTINGS = 512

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
    "factory_reset", "store_demo", "device_discovery", "cast_name", PICTURE_LOCK,
    "reset_defaults", "power", "soft_ap_mode", "system_information", "mobile_devices",
)

private val barFolders = setOf("", "audio", "input", "system", "system/local_time_settings")

internal fun WifiDevice.backupFolder(path: String): Boolean {
    if (this == WifiDevice.SOUNDBAR) return path in barFolders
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

private fun WifiDevice.copyable(path: String, kind: ControlKind): Boolean {
    val folder = path.substringBeforeLast('/', "")
    val name = path.substringAfterLast('/')
    if (folder.isEmpty() || !backupFolder(folder) || !menuKey.matches(name)) return false
    if (name in transientSettings || sensitive.containsMatchIn(name)) return false
    if (this == WifiDevice.SOUNDBAR) {
        return when (path) {
            "audio/bass", "audio/treble", "audio/subwoofer" -> kind == ControlKind.RANGE
            "audio/eq", "audio/trusurround", "audio/truvolume",
            "system/menu_language", "system/country", "system/vizio_tv_remote", "system/eco_power",
            "system/local_time_settings/timezone", "system/local_time_settings/daylight_savings_time" ->
                kind == ControlKind.CHOICE
            else -> folder == "input" && kind == ControlKind.TEXT
        }
    }
    if (kind == ControlKind.TEXT) return inputFolder.matches(folder) && name == "name_input"
    if (path == BACKUP_MODE) return kind == ControlKind.CHOICE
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

internal data class BackupProfile(val type: WifiDevice, val identity: String, val model: String, val pairing: String) {
    init {
        require(sourceKey.matches(identity) && sourceKey.matches(pairing))
        require(model.isEmpty() || safeDeviceText(model))
    }

    fun accepts(source: BackupProfile): Boolean {
        if (type != source.type) return false
        if (identity == source.identity) return model.isEmpty() || source.model.isEmpty() || sameModel(source)
        return sameModel(source)
    }

    private fun sameModel(other: BackupProfile) = model.isNotBlank() && model.equals(other.model, ignoreCase = true)

    companion object {
        fun verified(
            record: JSONObject,
            info: JSONObject,
            type: WifiDevice = WifiDevice.TV,
            advertised: (String, String) -> String = { _, _ -> "" },
        ): BackupProfile {
            val number = serial(info)
            val saved = record.string("serial")
            requireInput(
                record.string("kind") == type.kind && info.string("SETTINGS_ROOT") == type.root &&
                    (saved.isBlank() || saved == number)
            ) { Guidance(R.string.issue_active_pairing_changed) }
            val pairing = pairingKey(record)
            val identity = deviceKey(type.kind, number) ?: pairing
            val model = sequenceOf(info, info.optJSONObject("SYSTEM_INFO"))
                .mapNotNull { it?.string("MODEL_NAME")?.trim() }
                .firstOrNull(::usableModel)
                ?: if (type == WifiDevice.SOUNDBAR && identity != pairing)
                    advertised(identity, pairing).takeIf(::usableModel).orEmpty()
                else ""
            return BackupProfile(type, identity, model, pairing)
        }

        private fun usableModel(model: String) =
            safeDeviceText(model) && model.lowercase() !in setOf(
                "tv", "display", "smartcast", "vizio", "vizio tv", "unknown", "n/a", "none", "null",
                "soundbar", "sound bar", "smartcast soundbar", "smartcast sound bar", "vizio soundbar",
                "vizio sound bar", "vizio smartcast soundbar", "vizio smartcast sound bar", "smartcast tv",
            )

        fun savedIdentity(record: JSONObject) =
            deviceKey(record.getString("kind"), record.string("serial")) ?: pairingKey(record)

        private fun pairingKey(record: JSONObject): String {
            val epoch = record.string(BACKUP_PAIR).ifBlank { record.getString("id") }
            require(epoch.isNotBlank())
            val prefix = if (record.string("kind") == "tv") "pair" else "soundbar-pair"
            return SmartCastProtocol.sha256Hex("$prefix:$epoch".toByteArray())
        }

        private fun deviceKey(kind: String, number: String) =
            stableDeviceSerial(number)?.let { SmartCastProtocol.sha256Hex("$kind:$it".toByteArray()) }
    }
}

internal data class SavedSetting(
    val type: WifiDevice,
    val path: String,
    val label: String,
    val kind: ControlKind,
    val value: String,
) {
    init {
        require(type.copyable(path, kind) && safeDeviceText(label) && validValue(type, kind, value))
    }

    val folder get() = path.substringBeforeLast('/')
    val name get() = path.substringAfterLast('/')
    val privacy get() = privacyControls.any { it.folder == folder && it.name == name }
    val group get() = if (privacy) "privacy" else path.substringBefore('/')
    val modeDependent get() = group == "picture" && path != BACKUP_MODE

    // Presets can reset subordinate controls. Language and power management go last.
    val order: Int get() = when (path) {
        BACKUP_MODE -> -1
        "audio/equalizer/audio_mode", "audio/eq", "system/country" -> 0
        "picture/more_picture/color_temperature", "audio/tv_speakers",
        "picture/auto_brightness_control", "system/local_time_settings/automatic_time" -> 1
        "system/menu_language" -> 3
        "system/power_mode", "system/eco_power" -> 4
        else -> 2
    }

    fun sameValue(other: SavedSetting): Boolean =
        type == other.type && path == other.path && kind == other.kind &&
            if (kind == ControlKind.CHOICE) value.equals(other.value, true) else value == other.value

    companion object {
        private fun validValue(type: WifiDevice, kind: ControlKind, value: String): Boolean {
            if (type == WifiDevice.SOUNDBAR && kind == ControlKind.TEXT && value.isEmpty()) return true
            if (!safeDeviceText(value)) return false
            return when (kind) {
                ControlKind.TEXT -> printableName(value) && value == value.trim()
                ControlKind.RANGE -> value.toIntOrNull() != null
                else -> true
            }
        }

        fun from(type: WifiDevice, folder: String, entry: MenuEntry): SavedSetting? {
            val path = "$folder/${entry.name}"
            // Even when the selector is locked, its name still identifies the saved adjustments.
            if (entry.fixed && path != BACKUP_MODE || !type.copyable(path, entry.kind)) return null
            val raw = entry.value ?: return null
            val value = normalizeSetting(path, raw)
            if (!validValue(type, entry.kind, value)) return null
            val title = entry.label.takeIf { safeDeviceText(it) } ?: settingLabel(entry.name, "")
            return SavedSetting(type, path, title, entry.kind, value)
        }
    }
}

private fun normalizeSetting(path: String, value: String) =
    if (path == BACKUP_MODE || path == "picture/more_picture/color_temperature") value.removeSuffix("*")
    else value

internal data class LiveSetting(val saved: SavedSetting, val entry: MenuEntry, val available: Boolean) {
    fun accepts(value: SavedSetting): Boolean {
        if (!available || entry.fixed || !entry.enabled || saved.type != value.type ||
            saved.path != value.path || saved.kind != value.kind
        ) {
            return false
        }
        return if (value.kind == ControlKind.CHOICE)
            entry.choices.any { normalizeSetting(value.path, it).equals(value.value, ignoreCase = true) }
        else entry.inputError(value.value) == null
    }
}
