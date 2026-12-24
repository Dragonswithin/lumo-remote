/**
 * Serializes two device archives on workers in TV-then-soundbar order. A combined import records
 * the original TV bytes and both intended fingerprints in a private journal before either write.
 * On interruption, the soundbar commit decides whether to keep both or undo the first. Failed
 * recovery blocks archive access until the files can be checked without affecting remote controls.
 *
 * Shortcuts belong to DeviceStore, so ShortcutBackup commits them in a separate atomic write after the
 * archives, followed by PreferenceBackup for the app settings. Shortcut limits are checked before
 * either archive changes. If a later write fails, loading the same file again adds only what is missing.
 * No archive lock is held while DeviceStore is in use.
 */
package app.lumoremote

import java.io.FileNotFoundException
import org.json.JSONObject

internal data class BackupInventory(
    val tv: List<SettingsCopy> = emptyList(),
    val bar: List<SettingsCopy> = emptyList(),
    val shortcuts: ShortcutCopy = ShortcutCopy(),
    val preferences: PreferenceCopy = PreferenceCopy(),
) {
    val count get() = tv.size + bar.size
    val empty get() = count == 0 && shortcuts.empty && preferences.empty

    fun copies(type: WifiDevice) = if (type == WifiDevice.TV) tv else bar

    fun encode() =
        encodeBackupFile(mapOf(WifiDevice.TV to tv, WifiDevice.SOUNDBAR to bar), shortcuts, preferences)
}

internal data class BackupImport(
    val inventory: BackupInventory,
    val bars: Int,
    val tvs: Int,
    val shortcuts: ShortcutImport = ShortcutImport(),
    val preferences: Boolean = false,
) {
    val added get() = bars + tvs
    val changed get() = added > 0 || shortcuts.changed || preferences
}

internal class BackupLibrary(
    private val first: SavedFile,
    private val second: SavedFile,
    private val journal: SavedFile,
    private val shortcuts: ShortcutBackup? = null,
    private val preferences: PreferenceBackup? = null,
) {
    private var checked = false
    val tv = SettingsArchive(first, WifiDevice.TV) { recover() }
    val bar = SettingsArchive(second, WifiDevice.SOUNDBAR) { recover() }

    fun inventory(): BackupInventory {
        val saved = shortcuts?.copy() ?: ShortcutCopy()
        val choices = preferences?.copy() ?: PreferenceCopy()
        return synchronized(tv) {
            synchronized(bar) { BackupInventory(tv.all(), bar.all(), saved, choices) }
        }
    }

    fun merge(bytes: ByteArray): BackupImport {
        val incoming = decodeBackupFile(bytes)
        shortcuts?.preview(incoming.shortcuts)
        val (bars, tvs) = synchronized(tv) {
            synchronized(bar) {
                val a = tv.prepare(incoming.copies.getValue(WifiDevice.TV))
                val b = bar.prepare(incoming.copies.getValue(WifiDevice.SOUNDBAR))
                if (a != null && b != null) combined(a, b)
                else if (a != null) tv.commit(a)
                else if (b != null) bar.commit(b)
                (b?.count ?: 0) to (a?.count ?: 0)
            }
        }
        val links = shortcuts?.load(incoming.shortcuts) ?: ShortcutImport()
        val choices = preferences?.load(incoming.preferences) == true
        return BackupImport(inventory(), bars, tvs, links, choices)
    }

    private fun combined(a: ArchiveMerge, b: ArchiveMerge) {
        val record = json(
            "before" to a.before.decodeToString(),
            "original" to digest(a.before),
            "tv" to digest(a.after),
            "bar" to digest(b.after),
        ).toString().toByteArray()
        checked = false
        try {
            journal.replaceVerified(record)
            tv.commit(a)
            bar.commit(b)
        } catch (_: Exception) {
            // A provider can signal failure after committing. Trust the read-back of both files.
            if (recover()) return
            unavailable(Guidance(R.string.backup_save_failed))
        }
        if (!recover()) unavailable(Guidance(R.string.backup_save_failed))
    }

    private fun digest(bytes: ByteArray) = SmartCastProtocol.sha256Hex(bytes)

    private fun SavedFile.bytes() = try {
        read()
    } catch (_: FileNotFoundException) {
        ByteArray(0)
    }

    @Synchronized
    private fun recover(): Boolean {
        if (checked) return false
        try {
            var committed = false
            val bytes = journal.bytes()
            if (bytes.isNotEmpty()) {
                val record = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
                val before = record.getString("before").toByteArray()
                check(digest(before) == record.getString("original"))
                val wroteFirst = digest(first.bytes()) == record.getString("tv")
                val wroteSecond = digest(second.bytes()) == record.getString("bar")
                check(!wroteSecond || wroteFirst)
                committed = wroteFirst && wroteSecond
                if (wroteFirst && !wroteSecond) first.replaceVerified(before)
                journal.replaceVerified(ByteArray(0))
            }
            checked = true
            return committed
        } catch (_: Exception) {
            unavailable(Guidance(R.string.backup_import_pending))
        }
    }
}
