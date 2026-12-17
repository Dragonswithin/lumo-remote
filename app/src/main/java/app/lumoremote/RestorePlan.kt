/**
 * Matches a saved picture name to the destination's current input and available presets. Planning
 * runs on a worker and may read the TV's Save capability, but never writes or persists anything.
 * Selection rules run in memory. A missing or ambiguous mode cannot redirect saved adjustments.
 */
package app.lumoremote

internal data class RestoreField(
    val saved: SavedSetting,
    val current: SavedSetting?,
    val available: Boolean,
    val checkAfterSwitch: Boolean,
) {
    val matches get() = !checkAfterSwitch && current?.let(saved::sameValue) == true
}

internal data class RestorePlan(
    val source: SettingsCopy,
    val destination: BackupProfile,
    val input: String,
    val preset: String?,
    val fields: List<RestoreField>,
    val bases: List<String>,
    val base: String? = bases.firstOrNull { it.equals(preset, true) } ?: bases.firstOrNull(),
) {
    val selectable = fields.filter { it.available }.map { it.saved.path }.toSet()
    val newMode = source.pictureMode?.takeIf { bases.isNotEmpty() }
    private val adjustments = fields.filter { it.saved.modeDependent }.map { it.saved.path }.toSet()
    private val switchRequired = !source.pictureMode.equals(preset, ignoreCase = true)

    fun choose(checked: Set<String>, paths: Set<String>, add: Boolean): Set<String> {
        requireInput(selectable.containsAll(paths) && selectable.containsAll(checked)) {
            Guidance(R.string.backup_select)
        }
        val next = if (add) checked + paths else checked - paths
        if (!switchRequired) return next
        return when {
            !add && BACKUP_MODE in paths -> next - adjustments
            add && paths.any { it in adjustments } -> next + BACKUP_MODE
            else -> next
        }
    }

    fun selection(paths: Set<String>): List<RestoreField> {
        requireInput(paths.isNotEmpty() && selectable.containsAll(paths) &&
            (!switchRequired || BACKUP_MODE in paths || paths.none { it in adjustments })
        ) { Guidance(R.string.backup_select) }
        if (newMode != null && BACKUP_MODE in paths) {
            requireInput(base in bases) { Guidance(R.string.issue_mode_base) }
        }
        return fields.filter { it.saved.path in paths }
    }
}

internal fun SettingsScan.plan(source: SettingsCopy, destination: BackupProfile, device: Device): RestorePlan {
    requireInput(destination.accepts(source.owner)) { Guidance(R.string.backup_other_model) }
    val savedMode = source.modeSetting
    val liveMode = settings[BACKUP_MODE]
    val name = source.pictureMode
    val choices = liveMode?.entry?.choices.orEmpty().map { it.removeSuffix("*") }
    val listed = choices.count { it.equals(name, true) }
    val builtIn = presets.any { it.equals(name, true) }
    val compatible = source.customMode == null || presets.isEmpty() || source.customMode != builtIn
    val known = input.isNotEmpty() && preset != null && name != null && compatible &&
        choices.count { it.equals(preset, true) } == 1
    val bases = if (known && listed == 0 && !builtIn && source.customMode != false &&
        liveMode?.available == true && liveMode.entry.enabled && name == name.trim() &&
        pictureNameError(name, choices) == null && presets.isNotEmpty() && PictureModes(device).offersSave()
    ) {
        choices.filter { choice ->
            presets.any { it.equals(choice, true) } && choices.count { it.equals(choice, true) } == 1
        }
    } else emptyList()
    val canSelect = known && savedMode != null && (bases.isNotEmpty() ||
        listed == 1 && liveMode?.accepts(savedMode) == true)
    val canAdjust = canSelect || known && listed == 1 && preset.equals(name, true)
    val fields = source.settings.map { saved ->
        val live = settings[saved.path]
        val available = when {
            saved.path == BACKUP_MODE -> canSelect
            saved.modeDependent && !canAdjust -> false
            else -> live?.accepts(saved) == true
        }
        RestoreField(saved, live?.saved, available, saved.modeDependent && !preset.equals(name, true))
    }
    return RestorePlan(source, destination, input, preset, fields, bases)
}
