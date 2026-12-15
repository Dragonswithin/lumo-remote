/**
 * Reads the active input and advertised TV settings over pinned SmartCast on a worker. No writes
 * or persistence. Bounded traversal excludes actions and secrets. A changed input, changed preset
 * or lost connection invalidates a scan. Unsupported submenus count as partial results.
 */
package app.lumoremote

import org.json.JSONException

internal data class TvSettingsScan(
    val input: String,
    val settings: Map<String, LiveTvSetting>,
    val missed: Int,
) {
    fun copyFor(owner: TvProfile, kind: TvCopyKind) = TvSettingsCopy(
        uid(), owner, System.currentTimeMillis(), kind, input, settings.values.map { it.saved }, missed,
    )
}

internal fun Device.backupInput(): String {
    val selected = inputs().singleOrNull { it.selected } ?: return ""
    return selected.id.takeIf { Regex("[a-z0-9_]{1,64}").matches(it) }.orEmpty()
}

internal fun Device.picturePreset(): String =
    value("/menu_native/dynamic/tv_settings/$BACKUP_MODE").toString().removeSuffix("*")

internal fun Menus.liveSetting(
    folder: String,
    name: String,
    item: AdvertisedSetting,
    parentEnabled: Boolean,
): LiveTvSetting? {
    val live = item.live ?: return null
    if (live.isNull("VALUE")) return null
    val entry = describe(folder, name, item, live.get("VALUE")) ?: return null
    val saved = TvSettingValue.from(folder, entry) ?: return null
    return LiveTvSetting(saved, entry, parentEnabled && !item.wire.flag("HIDDEN"))
}

internal fun Device.scanSettings(onRead: (Int) -> Unit = {}): TvSettingsScan {
    val menus = Menus(this, "tv")
    val input = backupInput()
    val settings = linkedMapOf<String, LiveTvSetting>()
    val queue = ArrayDeque<Pair<String, Boolean>>()
    val visited = mutableSetOf<String>()
    var missed = 0

    fun add(folder: String, enabled: Boolean) {
        if (!validTvFolder(folder) || !visited.add(folder)) return
        requireInput(visited.size <= 80) { Guidance(R.string.backup_too_large) }
        queue.addLast(folder to enabled)
    }

    add("", true)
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
                val live = menus.liveSetting(folder, name, item, enabled) ?: continue
                settings[live.saved.path] = live
                requireInput(settings.size <= MAX_TV_VALUES) { Guidance(R.string.backup_too_large) }
            } catch (_: JSONException) {
                missed++
            }
        }
        // Some firmware omits these folders from the parent even when their controls work
        // in the dedicated picture and privacy screens.
        if (folder.isEmpty()) add("picture", true)
        if (folder == TV_ADMIN) add("$TV_ADMIN/advertising", enabled)
        if (settings.isNotEmpty()) onRead(settings.size)
    }
    requireInput(settings.isNotEmpty()) { Guidance(R.string.backup_empty) }
    val preset = settings[BACKUP_MODE]?.saved?.value
    requireInput(input == backupInput() && (preset == null || picturePreset().equals(preset, true))) {
        Guidance(R.string.issue_picture_context)
    }
    return TvSettingsScan(input, settings, missed.coerceAtMost(MAX_TV_VALUES))
}
