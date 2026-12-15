/**
 * Owns the app-private TV settings archive, separate from pairing and API credentials. Worker-only
 * reads and atomic writes are serialized. A damaged archive, full shelf or failed write leaves
 * previous copies intact and never prevents the remote from opening.
 */
package app.lumoremote

import java.io.FileNotFoundException
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal enum class TvCopyKind { AUTOMATIC, SAVED, BEFORE_RESET, BEFORE_RESTORE }

internal data class TvSettingsCopy(
    val id: String,
    val owner: TvProfile,
    val created: Long,
    val kind: TvCopyKind,
    val input: String,
    val settings: List<TvSettingValue>,
    val missed: Int,
) {
    init {
        require(Regex("[0-9a-f]{32}").matches(id) && created > 0 && missed in 0..MAX_TV_VALUES)
        require(input.isEmpty() || Regex("[a-z0-9_]{1,64}").matches(input))
        require(settings.size in 1..MAX_TV_VALUES && settings.map { it.path }.toSet().size == settings.size)
    }
}

private data class BackupHistory(
    val copies: List<TvSettingsCopy> = emptyList(),
    val reviewed: Set<String> = emptySet(),
    val automatic: Boolean = true,
)

internal class TvBackupStore(private val file: SavedFile) {
    private var cache: BackupHistory? = null

    @Synchronized fun all() = read().copies

    @Synchronized fun automatic() = read().automatic

    @Synchronized fun setAutomatic(enabled: Boolean) = write(read().copy(automatic = enabled))

    @Synchronized fun get(id: String) = requireInputValue(read().copies.find { it.id == id }) {
        Guidance(R.string.backup_missing)
    }

    /** Only a verified returning unit prompts. Other units of this model appear in the manual list. */
    @Synchronized fun returning(owner: TvProfile, input: String): TvSettingsCopy? {
        val history = read()
        if (owner.pairing in history.reviewed) return null
        val previous = history.copies.filter {
            it.owner.identity == owner.identity && owner.accepts(it.owner)
        }
        if (previous.any { it.owner.pairing == owner.pairing }) return null
        val latest = previous.firstOrNull() ?: return null
        if (latest.kind == TvCopyKind.BEFORE_RESET) return latest
        return previous.firstOrNull { it.input == input } ?: latest
    }

    @Synchronized fun acknowledge(owner: TvProfile) {
        val history = read()
        if (owner.pairing !in history.reviewed) {
            write(history.copy(reviewed = (history.reviewed + owner.pairing).toList().takeLast(MAX_COPIES).toSet()))
        }
    }

    @Synchronized fun save(copy: TvSettingsCopy): TvSettingsCopy {
        val history = read()
        val rolling = copy.kind == TvCopyKind.AUTOMATIC || copy.kind == TvCopyKind.BEFORE_RESTORE
        val same = history.copies.filter {
            it.kind == copy.kind && it.owner == copy.owner && it.input == copy.input
        }
        // Never rotate manual copies or copies from a previous pairing. A partial automatic
        // read also leaves the last complete snapshot available for recovery.
        val replace = when {
            !rolling -> emptyList()
            copy.kind == TvCopyKind.BEFORE_RESTORE -> same.drop(1)
            copy.missed > 0 -> same.filter { it.missed > 0 }
            else -> same
        }
        val retained = history.copies.filterNot { it in replace }
        requireInput(retained.size < MAX_COPIES) { Guidance(R.string.backup_full) }
        write(history.copy(copies = listOf(copy) + retained))
        return copy
    }

    @Synchronized fun delete(id: String) {
        val history = read()
        val copy = get(id)
        val remaining = history.copies - copy
        write(history.copy(copies = remaining, reviewed = if (remaining.isEmpty()) emptySet() else history.reviewed))
    }

    private fun read(): BackupHistory {
        cache?.let { return it }
        val decoded = try {
            val bytes = file.read()
            require(bytes.size <= MAX_BYTES)
            val input = JSONTokener(bytes.decodeToString(throwOnInvalidSequence = true))
            val json = input.nextValue() as JSONObject
            require(input.nextClean() == '\u0000' && json.getInt("version") == 1)
            val rows = json.getJSONArray("copies")
            val seen = json.getJSONArray("reviewed")
            require(rows.length() <= MAX_COPIES && seen.length() <= MAX_COPIES)
            val copies = rows.values().map { decode(it as JSONObject) }
            require(copies.map { it.id }.toSet().size == copies.size)
            val reviewed = seen.values().map { it as String }.toSet()
            require(reviewed.all { Regex("[a-f0-9]{64}").matches(it) })
            BackupHistory(copies, reviewed, json.getBoolean("automatic"))
        } catch (_: FileNotFoundException) {
            BackupHistory()
        } catch (_: Exception) {
            unavailable(Guidance(R.string.backup_unreadable))
        }
        cache = decoded
        return decoded
    }

    private fun write(next: BackupHistory) {
        val bytes = json(
            "version" to 1,
            "automatic" to next.automatic,
            "reviewed" to JSONArray(next.reviewed),
            "copies" to JSONArray(next.copies.map(::encode)),
        ).toString().toByteArray()
        requireInput(bytes.size <= MAX_BYTES) { Guidance(R.string.backup_full) }
        try {
            file.replace(bytes)
        } catch (_: Exception) {
            unavailable(Guidance(R.string.backup_save_failed))
        }
        cache = next
    }

    private fun encode(copy: TvSettingsCopy) = json(
        "id" to copy.id,
        "device" to copy.owner.identity,
        "model" to copy.owner.model,
        "pairing" to copy.owner.pairing,
        "created" to copy.created,
        "kind" to copy.kind.name,
        "input" to copy.input,
        "missed" to copy.missed,
        "settings" to JSONArray(copy.settings.map {
            json("path" to it.path, "label" to it.label, "kind" to it.kind.name, "value" to it.value)
        }),
    )

    private fun decode(row: JSONObject) = TvSettingsCopy(
        row.getString("id"),
        TvProfile(row.getString("device"), row.getString("model"), row.getString("pairing")),
        row.getLong("created"),
        TvCopyKind.valueOf(row.getString("kind")),
        row.getString("input"),
        row.getJSONArray("settings").values().map {
            val item = it as JSONObject
            TvSettingValue(
                item.getString("path"),
                item.getString("label"),
                ControlKind.valueOf(item.getString("kind")),
                item.getString("value"),
            )
        },
        row.getInt("missed"),
    )

    private companion object {
        const val MAX_COPIES = 96
        const val MAX_BYTES = 6 * 1024 * 1024
    }
}
