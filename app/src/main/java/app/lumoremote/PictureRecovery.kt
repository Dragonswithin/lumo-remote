/**
 * Saves an undo copy of the selected TV preset before temporary edits on a settings worker.
 * A missing or changed level stops the operation. Only verified rollback clears the pending
 * offer automatically. The copy stays in the private settings archive for manual review.
 */
package app.lumoremote

internal class PictureRecovery(
    private val device: Device,
    private val archive: SettingsArchive,
    private val owner: BackupProfile,
    private val presets: List<String>,
    private val guard: () -> Unit,
) : PictureProtection {
    override fun protect(input: String, base: String, original: Map<String, String>): () -> Unit {
        val scan = device.recoveryScan(input, base, original.keys, presets, guard)
        requireInput(original.all { (path, old) ->
            val value = scan.settings.getValue(path).saved
            value.sameValue(value.copy(value = old))
        }) { Guidance(R.string.issue_picture_context) }
        val copy = scan.copyFor(owner, CopyKind.BEFORE_RESTORE)
        archive.save(copy, pending = true)
        return { archive.dismissRecovery(copy.id) }
    }
}

/** Allow one bounded retry of a partial menu before stopping without any level writes. */
internal fun Device.recoveryScan(
    input: String,
    preset: String,
    paths: Set<String>,
    presets: List<String>,
    guard: () -> Unit,
): SettingsScan {
    repeat(2) {
        guard()
        val scan = scanSettings(WifiDevice.TV, presets, pictureOnly = true)
        requireInput(input.isNotBlank() && scan.input == input && scan.preset.equals(preset, true)) {
            Guidance(R.string.issue_picture_context)
        }
        guard()
        if (paths.all { path -> scan.settings[path]?.let { it.accepts(it.saved) } == true }) return scan
    }
    unavailable(Guidance(R.string.backup_mode_incomplete))
}
