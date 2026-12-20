/**
 * Serializes two device archives on workers in TV-then-soundbar order. A combined import records
 * the original TV bytes and both intended fingerprints in a private journal before either write.
 * On interruption, the soundbar commit decides whether to keep both or undo the first. Failed
 * recovery blocks archive access until the files can be checked without affecting remote controls.
 */
package app.lumoremote

import java.io.FileNotFoundException
import org.json.JSONObject

internal data class BackupInventory(
    val tv: List<SettingsCopy> = emptyList(),
    val bar: List<SettingsCopy> = emptyList(),
) {
    val count get() = tv.size + bar.size

    fun copies(type: WifiDevice) = if (type == WifiDevice.TV) tv else bar

    fun encode() = encodeBackupFile(mapOf(WifiDevice.TV to tv, WifiDevice.SOUNDBAR to bar))
}

internal data class BackupImport(val inventory: BackupInventory, val loaded: Int, val bars: Int, val tvs: Int) {
    val added get() = bars + tvs
}

internal class BackupLibrary(
    private val first: SavedFile,
    private val second: SavedFile,
    private val journal: SavedFile,
) {
    private var checked = false
    val tv = SettingsArchive(first, WifiDevice.TV) { recover() }
    val bar = SettingsArchive(second, WifiDevice.SOUNDBAR) { recover() }

    fun inventory() = synchronized(tv) {
        synchronized(bar) { BackupInventory(tv.all(), bar.all()) }
    }

    fun merge(bytes: ByteArray): BackupImport {
        val incoming = decodeBackupFile(bytes)
        return synchronized(tv) {
            synchronized(bar) {
                val a = tv.prepare(incoming.getValue(WifiDevice.TV))
                val b = bar.prepare(incoming.getValue(WifiDevice.SOUNDBAR))
                if (a != null && b != null) combined(a, b)
                else if (a != null) tv.commit(a)
                else if (b != null) bar.commit(b)
                BackupImport(inventory(), incoming.values.sumOf { it.size }, b?.count ?: 0, a?.count ?: 0)
            }
        }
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
