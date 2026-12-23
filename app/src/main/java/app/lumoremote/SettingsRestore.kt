/**
 * Applies and verifies a user-selected restore on a single worker. Before writing it compares
 * the reviewed values again and persists a recovery copy through SettingsArchive. An existing
 * mode selected for restore also gets its own recovery copy before edits. Only the switch itself
 * comes first, and it can turn Game Low Latency on (see LowLatency.kt). Each change uses
 * the destination menu and a fresh hash. A confirmed missing mode is created by PictureModes.
 * A failed switch stops the restore. Stored actions and pairing data are never replayed.
 */
package app.lumoremote

import java.io.IOException

internal data class RestoreReport(
    val updated: Int,
    val matched: Int,
    val problems: List<SavedSetting>,
    val recoverySaved: Boolean,
    val modeProblem: Guidance? = null,
    val createdMode: String? = null,
    /** Lumo refused to turn Game Low Latency off (see LowLatency.kt). */
    val latencyKept: Boolean = false,
)

internal class SettingsRestore(
    private val device: Device,
    private val archive: SettingsArchive,
    private val owner: BackupProfile,
    private val presets: List<String>,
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
        val reviewed = preview.selection(selected)
        val before = device.scanSettings(owner.type, presets) { onRead(it, false) }
        val fresh = before.plan(source, owner, device)
        requireInput(
            fresh.input == preview.input && fresh.preset == preview.preset &&
                (BACKUP_MODE !in selected || fresh.bases == preview.bases) &&
                fresh.fields.filter { it.saved.path in selected } == reviewed
        ) { Guidance(R.string.backup_changed) }
        val requested = reviewed.sortedBy { it.saved.order }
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
        var modeProblem: Guidance? = null
        var latencyKept = false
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
                val result = if (setting.path == BACKUP_MODE) {
                    selectMode(preview, requested)
                    expectedPreset = setting.value
                    true
                } else update(setting, preview.input, expectedPreset)
                if (result) {
                    changed += setting.path
                    if (setting.order < 2) invalidated += setting.group
                }
                confirmed += setting.path
            } catch (failure: Exception) {
                val stale = (failure as? GuidedFailure)?.reason?.id
                if (stale == R.string.locked_low_latency) latencyKept = true
                if (setting.path == BACKUP_MODE) modeProblem = failure.userMessage()
                if (failure is IOException || failure is SecurityException || setting.path == BACKUP_MODE ||
                    failure is RemoteException && failure.needsPairing ||
                    stale in setOf(R.string.issue_active_pairing_changed, R.string.issue_picture_context)
                ) stop = true
            }
        }
        // One setting can alter another. Verify again when the device is still reachable.
        if (!stop) {
            val final = runCatching {
                guard()
                device.scanSettings(owner.type, presets) { onRead(it, true) }.also { check(it.input == preview.input) }
            }.getOrNull()
            for ((setting) in requested) {
                val actual = final?.settings?.get(setting.path)?.saved
                if (actual == null || !setting.sameValue(actual) ||
                    setting.modeDependent && !final.preset.equals(expectedPreset, true)
                ) confirmed -= setting.path
            }
        }
        val problems = requested.map { it.saved }.filter { it.path !in confirmed }
        val updates = confirmed.count { it in changed }
        val created = preview.newMode?.takeIf { BACKUP_MODE in confirmed }
        return RestoreReport(updates, confirmed.size - updates, problems, true, modeProblem, created, latencyKept)
    }

    private fun selectMode(plan: RestorePlan, requested: List<RestoreField>) {
        val name = checkNotNull(plan.source.pictureMode)
        val original = checkNotNull(plan.preset)
        val modes = PictureModes(device, PictureRecovery(device, archive, owner, presets, guard))
        if (plan.newMode != null) {
            val levels = requested.map { it.saved }
                .filter { it.folder == "picture" && it.kind == ControlKind.RANGE }
                .associate { it.path to it.value }
            modes.recreate(name, checkNotNull(plan.base), plan.input, original, levels)
        } else {
            modes.select(name) { current ->
                requireInput(current.removeSuffix("*").equals(original, true) &&
                    device.backupInput(owner.type) == plan.input
                ) { Guidance(R.string.issue_picture_context) }
                guard()
            }
        }
        requireInput(device.backupInput(owner.type) == plan.input && device.picturePreset().equals(name, true)) {
            Guidance(R.string.issue_picture_context)
        }
        // The user requested this switch. Only now can we read the destination mode's own
        // settings. Do not switch away to collect any other modes.
        if (plan.newMode == null && requested.any { it.saved.modeDependent }) {
            val paths = requested.map { it.saved }.filter { it.modeDependent }.map { it.path }.toSet()
            val target = device.recoveryScan(plan.input, name, paths, presets, guard)
            archive.save(target.copyFor(owner, CopyKind.BEFORE_RESTORE))
        }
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
                    (!value.modeDependent || device.picturePreset().equals(preset, true))
            ) { Guidance(R.string.issue_picture_context) }
            guard()
        }

        menus.change(folder, name, value.value, item) { beforeWrite() }
        return true
    }
}
