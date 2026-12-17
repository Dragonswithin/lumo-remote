/**
 * Reads advertised settings and the active TV input over pinned SmartCast on a worker. No writes
 * or persistence. Bounded traversal excludes actions and secrets. A changed input, changed preset
 * or lost connection invalidates a scan. Unsupported submenus count as partial results. During
 * restore a picture-only scan can protect an existing mode after the viewer selects it.
 */
package app.lumoremote

import org.json.JSONException

internal data class SettingsScan(
    val input: String,
    val settings: Map<String, LiveSetting>,
    val missed: Int,
    val presets: List<String>,
) {
    val preset = settings[BACKUP_MODE]?.saved?.value

    fun copyFor(owner: BackupProfile, kind: CopyKind) = SettingsCopy(
        uid(), owner, System.currentTimeMillis(), kind, input, settings.values.map { it.saved }, missed,
        preset?.takeIf { presets.isNotEmpty() }?.let { name -> presets.none { it.equals(name, true) } },
    )
}

internal fun Device.backupInput(type: WifiDevice): String {
    if (type == WifiDevice.SOUNDBAR) return ""
    val selected = inputs().singleOrNull { it.selected } ?: return ""
    return selected.id.takeIf { Regex("[a-z0-9_]{1,64}").matches(it) }.orEmpty()
}

internal fun Device.picturePreset(): String =
    value(PICTURE_MODE_PATH).toString().removeSuffix("*")

internal fun Device.backupMode(): String? = try {
    picturePreset()
} catch (failure: RemoteException) {
    if (failure.result !in setOf("URI_NOT_FOUND", "INVALID_PARAMETER", "BLOCKED")) throw failure
    null
}

internal fun Menus.liveSetting(
    type: WifiDevice,
    folder: String,
    name: String,
    item: AdvertisedSetting,
    parentEnabled: Boolean,
): LiveSetting? {
    val live = item.live ?: return null
    if (live.isNull("VALUE")) return null
    val entry = describe(folder, name, item, live.get("VALUE")) ?: return null
    val saved = SavedSetting.from(type, folder, entry) ?: return null
    return LiveSetting(saved, entry, parentEnabled && !item.wire.flag("HIDDEN"))
}

internal fun Device.scanSettings(
    type: WifiDevice,
    presets: List<String>,
    pictureOnly: Boolean = false,
    onRead: (Int) -> Unit = {},
): SettingsScan {
    val menus = Menus(this, type.kind)
    val input = backupInput(type)
    val settings = linkedMapOf<String, LiveSetting>()
    val queue = ArrayDeque<Pair<String, Boolean>>()
    val visited = mutableSetOf<String>()
    var missed = 0

    fun add(folder: String, enabled: Boolean) {
        if (!type.backupFolder(folder) || !visited.add(folder)) return
        requireInput(visited.size <= 80) { Guidance(R.string.backup_too_large) }
        queue.addLast(folder to enabled)
    }

    add(if (pictureOnly) "picture" else "", true)
    while (queue.isNotEmpty()) {
        val (folder, enabled) = queue.removeFirst()
        val items = try {
            menus.items(folder)
        } catch (failure: RemoteException) {
            if (folder.isEmpty() || failure.result !in setOf("URI_NOT_FOUND", "INVALID_PARAMETER", "BLOCKED")) {
                throw failure
            }
            missed++
            continue
        }
        for ((name, item) in items) {
            if (name.isEmpty() || '/' in name) continue
            try {
                val description = menus.describe(folder, name, item) ?: continue
                if (description.kind == ControlKind.MENU) {
                    val child = description.path ?: continue
                    if (child != "devices/name_input") {
                        add(child, enabled && description.enabled && !item.wire.flag("HIDDEN"))
                    }
                    continue
                }
                val live = menus.liveSetting(type, folder, name, item, enabled) ?: continue
                settings[live.saved.path] = live
                requireInput(settings.size <= MAX_SETTINGS) { Guidance(R.string.backup_too_large) }
            } catch (_: JSONException) {
                missed++
            }
        }
        // Some firmware omits these folders from the parent even when their controls work
        // in the dedicated picture and privacy screens.
        if (folder.isEmpty() && type == WifiDevice.TV) add("picture", true)
        if (folder == TV_ADMIN) add("$TV_ADMIN/advertising", enabled)
        if (settings.isNotEmpty()) onRead(settings.size)
    }
    requireInput(settings.isNotEmpty()) { Guidance(R.string.backup_empty) }
    val scan = SettingsScan(input, settings, missed.coerceAtMost(MAX_SETTINGS), presets)
    requireInput(input == backupInput(type) && (scan.preset == null || picturePreset().equals(scan.preset, true))) {
        Guidance(R.string.issue_picture_context)
    }
    return scan
}
