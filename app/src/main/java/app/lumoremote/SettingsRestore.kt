/**
 * Plans and verifies a user-selected restore on a single worker. Before writing it compares
 * the reviewed values again and persists a recovery copy through SettingsArchive. Each change uses
 * the destination menu and a fresh hash. A lost connection stops subsequent changes. No actions
 * or pairing data can be restored. Only values confirmed on the destination count as successful.
 */
package app.lumoremote

import java.io.IOException

internal data class RestoreField(val saved: SavedSetting, val current: SavedSetting?, val available: Boolean) {
    val matches get() = current?.let(saved::sameValue) == true
}

internal data class RestorePlan(
    val source: SettingsCopy,
    val destination: BackupProfile,
    val input: String,
    val preset: String?,
    val fields: List<RestoreField>,
) {
    val selectable = fields.filter { it.available }.map { it.saved.path }.toSet()

    fun selection(paths: Set<String>): List<RestoreField> {
        requireInput(paths.isNotEmpty() && selectable.containsAll(paths)) { Guidance(R.string.backup_select) }
        return fields.filter { it.saved.path in paths }
    }
}

internal fun SettingsScan.plan(source: SettingsCopy, destination: BackupProfile): RestorePlan {
    requireInput(destination.accepts(source.owner)) { Guidance(R.string.backup_other_model) }
    val fields = source.settings.map { saved ->
        val live = settings[saved.path]
        val sameInputKnown = !saved.modeDependent && saved.path != BACKUP_MODE || input.isNotEmpty()
        RestoreField(saved, live?.saved, sameInputKnown && live?.accepts(saved) == true)
    }
    return RestorePlan(source, destination, input, settings[BACKUP_MODE]?.saved?.value, fields)
}

internal data class RestoreReport(
    val updated: Int,
    val matched: Int,
    val problems: List<SavedSetting>,
    val recoverySaved: Boolean,
)

internal class SettingsRestore(
    private val device: Device,
    private val archive: SettingsArchive,
    private val owner: BackupProfile,
    private val guard: () -> Unit,
) {
    private val menus = Menus(device, owner.type.kind)

    fun apply(
        preview: RestorePlan,
        selected: Set<String>,
        onRead: (Int, Boolean) -> Unit,
        progress: (Int, Int) -> Unit,
    ): RestoreReport {
        val source = archive.get(preview.source.id)
        requireInput(source == preview.source && preview.destination == owner && owner.accepts(source.owner)) {
            Guidance(R.string.issue_active_pairing_changed)
        }
        val requested = preview.selection(selected).sortedBy { it.saved.order }
        val before = device.scanSettings(owner.type) { onRead(it, false) }
        val fresh = before.plan(source, owner)
        requireInput(
            fresh.input == preview.input && fresh.preset == preview.preset &&
                fresh.fields.filter { it.saved.path in selected } == preview.fields.filter { it.saved.path in selected }
        ) { Guidance(R.string.backup_changed) }
        if (requested.all { it.matches }) {
            return RestoreReport(0, requested.size, emptyList(), false)
        }
        requireInput(owner.type == WifiDevice.TV || before.missed == 0) {
            Guidance(R.string.backup_recovery_incomplete)
        }
        guard()
        archive.save(before.copyFor(owner, CopyKind.BEFORE_RESTORE))
        var expectedPreset = preview.preset
        var stop = false
        val changed = mutableSetOf<String>()
        val confirmed = mutableSetOf<String>()
        val invalidated = mutableSetOf<String>()
        for ((index, field) in requested.withIndex()) {
            if (stop) break
            progress(index + 1, requested.size)
            val setting = field.saved
            try {
                guard()
                if (field.matches && setting.group !in invalidated) {
                    confirmed += setting.path
                    continue
                }
                val result = update(setting, preview.input, expectedPreset)
                if (result) {
                    changed += setting.path
                    if (setting.order < 2) invalidated += setting.group
                }
                confirmed += setting.path
                if (setting.path == BACKUP_MODE) expectedPreset = setting.value
            } catch (failure: Exception) {
                val stale = (failure as? GuidedFailure)?.reason?.id
                if (failure is IOException || failure is SecurityException || setting.path == BACKUP_MODE ||
                    failure is RemoteException && failure.result in setOf("AUTH_TOKEN_INVALID", "UNAUTHORIZED") ||
                    stale in setOf(R.string.issue_active_pairing_changed, R.string.issue_picture_context)
                ) stop = true
            }
        }
        // One setting can alter another. Verify again when the device is still reachable.
        if (!stop) {
            val final = runCatching {
                guard()
                device.scanSettings(owner.type) { onRead(it, true) }.also { check(it.input == preview.input) }
            }.getOrNull()
            if (final != null) {
                for (field in requested) {
                    val actual = final.settings[field.saved.path]?.saved
                    if (actual == null || !field.saved.sameValue(actual)) confirmed -= field.saved.path
                }
            }
        }
        val problems = requested.map { it.saved }.filter { it.path !in confirmed }
        val updates = confirmed.count { it in changed }
        return RestoreReport(updates, confirmed.size - updates, problems, true)
    }

    private fun update(value: SavedSetting, input: String, preset: String?): Boolean {
        val folder = value.folder
        val name = value.name
        val item = menus.items(folder)[name] ?: unavailable(Guidance(R.string.issue_missing_setting))
        val current = menus.liveSetting(owner.type, folder, name, item, true)
        requireInput(current != null && current.accepts(value)) { Guidance(R.string.issue_setting_disabled) }
        if (value.sameValue(current.saved)) return false

        fun beforeWrite() {
            guard()
            requireInput(
                input == device.backupInput(owner.type) &&
                    (!value.modeDependent || preset == null || device.picturePreset().equals(preset, true))
            ) { Guidance(R.string.issue_picture_context) }
            guard()
        }

        if (value.path == BACKUP_MODE) {
            PictureModes(device).select(value.value) { currentMode ->
                requireInput(preset == null || currentMode.removeSuffix("*").equals(preset, true)) {
                    Guidance(R.string.issue_picture_context)
                }
                beforeWrite()
            }
        } else {
            menus.change(folder, name, value.value, item) { beforeWrite() }
        }
        return true
    }
}
