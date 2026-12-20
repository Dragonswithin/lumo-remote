/**
 * Owns an app-private settings archive for one device type, separate from credentials. Worker-only
 * reads and atomic writes are serialized. A damaged archive, full shelf or failed write leaves
 * previous copies intact and never prevents the remote from opening. TV copies rotate by input
 * and picture mode. A missing custom-mode flag is valid for old copies and unknown preset lists.
 * Copies loaded from an exported file (BackupFile) merge by id; an import that would overfill the
 * archive changes nothing.
 */
package app.lumoremote

import java.io.FileNotFoundException
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

internal enum class CopyKind { AUTOMATIC, SAVED, BEFORE_RESET, BEFORE_RESTORE }

internal data class SettingsCopy(
    val id: String,
    val owner: BackupProfile,
    val created: Long,
    val kind: CopyKind,
    val input: String,
    val settings: List<SavedSetting>,
    val missed: Int,
    val customMode: Boolean? = null,
) {
    val modeSetting = settings.firstOrNull { it.path == BACKUP_MODE }
    val pictureMode get() = modeSetting?.value

    init {
        require(Regex("[0-9a-f]{32}").matches(id) && created > 0 && missed in 0..MAX_SETTINGS)
        require(input.isEmpty() || Regex("[a-z0-9_]{1,64}").matches(input))
        require(owner.type == WifiDevice.TV || input.isEmpty())
        require(settings.all { it.type == owner.type })
        require(customMode == null || pictureMode != null)
        require(settings.size in 1..MAX_SETTINGS && settings.map { it.path }.toSet().size == settings.size)
    }
}

private data class BackupHistory(
    val copies: List<SettingsCopy> = emptyList(),
    val reviewed: Set<String> = emptySet(),
    // Older versions stored one choice per archive. Keep it as the default for untouched remotes.
    val automatic: Boolean = true,
    val preferences: Map<String, Boolean> = emptyMap(),
    val pending: Set<String> = emptySet(),
    val imported: Set<String> = emptySet(),
)

internal const val MAX_COPIES = 96

internal data class ArchiveMerge(
    val count: Int,
    val before: ByteArray,
    val after: ByteArray,
)

internal class SettingsArchive(
    private val file: SavedFile,
    val type: WifiDevice = WifiDevice.TV,
    private val open: () -> Unit = {},
) {
    private var cache: BackupHistory? = null
    @Volatile var generation = 0L
        private set

    @Synchronized fun all() = read().copies

    /** Move an explicit pairing preference only after the same record gains a stable identity. */
    @Synchronized fun automatic(identity: String, pairing: String = identity): Boolean {
        val history = read()
        val previous = history.preferences[pairing]
        if (identity != pairing && previous != null) {
            val enabled = previous && history.preferences[identity] != false
            setAutomatic(identity, enabled, pairing)
            return enabled
        }
        return history.preferences[identity] ?: history.automatic
    }

    @Synchronized fun setAutomatic(identity: String, enabled: Boolean, pairing: String = identity) {
        require(Regex("[a-f0-9]{64}").matches(identity))
        val history = read()
        val remaining = history.preferences - pairing
        val next = if (enabled == history.automatic) remaining - identity else remaining + (identity to enabled)
        write(history.copy(preferences = next))
    }

    @Synchronized fun get(id: String) = requireInputValue(read().copies.find { it.id == id }) {
        Guidance(R.string.backup_missing)
    }

    @Synchronized fun pending(owner: BackupProfile, input: String): SettingsCopy? {
        val history = read()
        return history.copies.firstOrNull {
            it.id in history.pending && it.owner == owner && it.input == input
        }
    }

    /** Called only after rollback verification or an explicit decision on the matching copy. */
    @Synchronized fun dismissRecovery(id: String) {
        val history = read()
        if (id in history.pending) write(history.copy(pending = history.pending - id))
    }

    /** Only a verified returning unit prompts. Other units of this model appear in the manual list. */
    @Synchronized fun returning(owner: BackupProfile, input: String): SettingsCopy? {
        require(owner.type == type)
        val history = read()
        if (owner.pairing in history.reviewed) return null
        val previous = history.copies.filter {
            it.owner.identity == owner.identity && owner.accepts(it.owner)
        }
        val returning = if (previous.any { it.owner.pairing == owner.pairing }) {
            previous.filter { it.id in history.imported && it.owner.pairing != owner.pairing }
        } else previous
        val latest = returning.firstOrNull() ?: return null
        if (latest.kind == CopyKind.BEFORE_RESET) return latest
        return returning.firstOrNull { it.input == input } ?: latest
    }

    @Synchronized fun acknowledge(owner: BackupProfile) {
        require(owner.type == type)
        val history = read()
        if (owner.pairing !in history.reviewed) {
            write(history.copy(reviewed = (history.reviewed + owner.pairing).toList().takeLast(MAX_COPIES).toSet()))
        }
    }

    @Synchronized fun save(copy: SettingsCopy, pending: Boolean = false): SettingsCopy {
        require(!pending || copy.kind == CopyKind.BEFORE_RESTORE && type == WifiDevice.TV)
        require(copy.owner.type == type)
        val history = read()
        val rolling = copy.kind == CopyKind.AUTOMATIC || copy.kind == CopyKind.BEFORE_RESTORE
        val same = history.copies.filter {
            it.id !in history.pending && it.kind == copy.kind && it.owner == copy.owner && it.input == copy.input &&
                it.pictureMode.equals(copy.pictureMode, ignoreCase = true)
        }
        // Never rotate manual copies or copies from a previous pairing. A partial automatic
        // read also leaves the last complete snapshot available for recovery.
        val replace = when {
            !rolling -> emptyList()
            copy.kind == CopyKind.BEFORE_RESTORE -> same.drop(1)
            type == WifiDevice.TV -> {
                // A read-only control may disappear with no failed submenu. Retain one snapshot
                // with the best coverage of the missing paths until those controls return.
                val current = copy.settings.map { it.path }.toSet()
                val previous = same.filter { candidate ->
                    candidate.missed < copy.missed || candidate.settings.any { it.path !in current }
                }.maxWithOrNull(compareBy<SettingsCopy> { it.missed == 0 }
                    .thenBy { it.settings.count { field -> field.path !in current } })
                same.filterNot { it === previous }
            }
            copy.missed > 0 -> same.filter { it.missed > 0 }
            type == WifiDevice.SOUNDBAR -> {
                // A physical reset can leave a wired bar reachable with the same pairing. A
                // refresh of the factory defaults must not erase its last distinct settings.
                val previous = same.firstOrNull { it.missed == 0 && it.settings != copy.settings }
                same.filterNot { it === previous }
            }
            else -> same
        }
        val retained = history.copies.filterNot { it in replace }
        requireInput(retained.size < MAX_COPIES) { Guidance(R.string.backup_full) }
        write(history.copy(
            copies = listOf(copy) + retained,
            pending = if (pending) history.pending + copy.id else history.pending,
            imported = history.imported - replace.map { it.id }.toSet(),
        ))
        return copy
    }

    /** Called under the archive locks. Validate both the row count and serialized size before either write. */
    @Synchronized fun prepare(incoming: List<SettingsCopy>): ArchiveMerge? {
        require(incoming.all { it.owner.type == type })
        val history = read()
        val known = history.copies.map { it.id }.toSet()
        val added = incoming.filter { it.id !in known }.distinctBy { it.id }
        if (added.isEmpty()) return null
        requireInput(history.copies.size + added.size <= MAX_COPIES) { Guidance(R.string.backup_full) }
        val next = history.copy(
            copies = (added + history.copies).sortedByDescending { it.created },
            imported = history.imported + added.map { it.id },
        )
        val before = try {
            file.read()
        } catch (_: FileNotFoundException) {
            encode(history)
        }
        return ArchiveMerge(added.size, before, encode(next))
    }

    @Synchronized fun commit(merge: ArchiveMerge) {
        cache = null
        // Recheck the shelf after recovery even if storage reported an error after committing.
        generation++
        try {
            file.replaceVerified(merge.after)
        } catch (_: Exception) {
            unavailable(Guidance(R.string.backup_save_failed))
        }
    }

    @Synchronized fun delete(id: String) {
        val history = read()
        val copy = get(id)
        val remaining = history.copies - copy
        write(history.copy(
            copies = remaining,
            reviewed = if (remaining.isEmpty()) emptySet() else history.reviewed,
            pending = history.pending - id,
            imported = history.imported - id,
        ))
    }

    private fun read(): BackupHistory {
        open()
        cache?.let { return it }
        val decoded = try {
            val bytes = file.read()
            require(bytes.size <= MAX_BYTES)
            val input = JSONTokener(bytes.decodeToString(throwOnInvalidSequence = true))
            val json = input.nextValue() as JSONObject
            require(input.nextClean() == '\u0000' && json.get("version") == 1)
            // Version 1 TV archives shipped before the separate soundbar archive existed.
            require(json.optString("deviceType", "tv") == type.kind)
            val rows = json.getJSONArray("copies")
            val seen = json.getJSONArray("reviewed")
            require(rows.length() <= MAX_COPIES && seen.length() <= MAX_COPIES)
            val copies = rows.values().map { decodeCopy(type, it as JSONObject) }
            require(copies.map { it.id }.toSet().size == copies.size)
            val reviewed = seen.values().map { it as String }.toSet()
            require(reviewed.all { Regex("[a-f0-9]{64}").matches(it) })
            val perDevice = if (json.has("deviceAutomatic")) json.getJSONObject("deviceAutomatic") else JSONObject()
            val preferences = perDevice.keys().asSequence().associateWith {
                require(Regex("[a-f0-9]{64}").matches(it))
                perDevice.get(it) as Boolean
            }
            fun ids(key: String): Set<String> {
                if (!json.has(key)) return emptySet()
                val ids = json.getJSONArray(key).values().map { it as String }.toSet()
                require(copies.map { it.id }.containsAll(ids))
                return ids
            }
            BackupHistory(copies, reviewed, json.getBoolean("automatic"), preferences, ids("pending"), ids("imported"))
        } catch (_: FileNotFoundException) {
            BackupHistory()
        } catch (_: Exception) {
            unavailable(Guidance(R.string.backup_unreadable))
        }
        cache = decoded
        return decoded
    }

    private fun encode(next: BackupHistory): ByteArray {
        val bytes = json(
            "version" to 1,
            "deviceType" to type.kind,
            "automatic" to next.automatic,
            "deviceAutomatic" to JSONObject(next.preferences),
            "reviewed" to JSONArray(next.reviewed),
            "pending" to JSONArray(next.pending),
            "imported" to JSONArray(next.imported),
            "copies" to JSONArray(next.copies.map(::encodeCopy)),
        ).toString().toByteArray()
        requireInput(bytes.size <= MAX_BYTES) { Guidance(R.string.backup_full) }
        return bytes
    }

    private fun write(next: BackupHistory) {
        val bytes = encode(next)
        try {
            file.replaceVerified(bytes)
        } catch (_: Exception) {
            cache = null
            unavailable(Guidance(R.string.backup_save_failed))
        }
        cache = next
        generation++
    }

    private companion object {
        const val MAX_BYTES = 6 * 1024 * 1024
    }
}

internal fun encodeCopy(copy: SettingsCopy) = json(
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
).apply { copy.customMode?.let { put("customMode", it) } }

private fun JSONObject.strictInteger(key: String): Long = when (val number = get(key)) {
    is Int -> number.toLong()
    is Long -> number
    else -> throw IllegalArgumentException()
}

/** Rebuilds a copy; SettingsCopy and SavedSetting reject unsafe paths and values. */
internal fun decodeCopy(type: WifiDevice, row: JSONObject) = SettingsCopy(
    row.get("id") as String,
    BackupProfile(type, row.get("device") as String, row.get("model") as String, row.get("pairing") as String),
    row.strictInteger("created"),
    CopyKind.valueOf(row.get("kind") as String),
    row.get("input") as String,
    row.getJSONArray("settings").values().map {
        val item = it as JSONObject
        SavedSetting(
            type,
            item.get("path") as String,
            item.get("label") as String,
            ControlKind.valueOf(item.get("kind") as String),
            item.get("value") as String,
        )
    },
    row.strictInteger("missed").also { require(it in 0..MAX_SETTINGS.toLong()) }.toInt(),
    if (row.has("customMode")) row.get("customMode") as Boolean else null,
)
