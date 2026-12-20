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
)

internal class SettingsArchive(private val file: SavedFile, val type: WifiDevice = WifiDevice.TV) {
    private var cache: BackupHistory? = null

    @Synchronized fun all() = read().copies

    @Synchronized fun automatic(identity: String): Boolean {
        val history = read()
        return history.preferences[identity] ?: history.automatic
    }

    @Synchronized fun setAutomatic(identity: String, enabled: Boolean) {
        require(Regex("[a-f0-9]{64}").matches(identity))
        val history = read()
        val next = if (enabled == history.automatic) history.preferences - identity
            else history.preferences + (identity to enabled)
        write(history.copy(preferences = next))
    }

    @Synchronized fun get(id: String) = requireInputValue(read().copies.find { it.id == id }) {
        Guidance(R.string.backup_missing)
    }

    /** Only a verified returning unit prompts. Other units of this model appear in the manual list. */
    @Synchronized fun returning(owner: BackupProfile, input: String): SettingsCopy? {
        require(owner.type == type)
        val history = read()
        if (owner.pairing in history.reviewed) return null
        val previous = history.copies.filter {
            it.owner.identity == owner.identity && owner.accepts(it.owner)
        }
        if (previous.any { it.owner.pairing == owner.pairing }) return null
        val latest = previous.firstOrNull() ?: return null
        if (latest.kind == CopyKind.BEFORE_RESET) return latest
        return previous.firstOrNull { it.input == input } ?: latest
    }

    @Synchronized fun acknowledge(owner: BackupProfile) {
        require(owner.type == type)
        val history = read()
        if (owner.pairing !in history.reviewed) {
            write(history.copy(reviewed = (history.reviewed + owner.pairing).toList().takeLast(MAX_COPIES).toSet()))
        }
    }

    @Synchronized fun save(copy: SettingsCopy): SettingsCopy {
        require(copy.owner.type == type)
        val history = read()
        val rolling = copy.kind == CopyKind.AUTOMATIC || copy.kind == CopyKind.BEFORE_RESTORE
        val same = history.copies.filter {
            it.kind == copy.kind && it.owner == copy.owner && it.input == copy.input &&
                it.pictureMode.equals(copy.pictureMode, ignoreCase = true)
        }
        // Never rotate manual copies or copies from a previous pairing. A partial automatic
        // read also leaves the last complete snapshot available for recovery.
        val replace = when {
            !rolling -> emptyList()
            copy.kind == CopyKind.BEFORE_RESTORE -> same.drop(1)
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
        write(history.copy(copies = listOf(copy) + retained))
        return copy
    }

    /** Adds copies this archive does not hold yet, newest first, and returns how many were added. */
    @Synchronized fun import(incoming: List<SettingsCopy>): Int {
        require(incoming.all { it.owner.type == type })
        val history = read()
        val known = history.copies.map { it.id }.toSet()
        val added = incoming.filter { it.id !in known }.distinctBy { it.id }
        if (added.isEmpty()) return 0
        requireInput(history.copies.size + added.size <= MAX_COPIES) { Guidance(R.string.backup_full) }
        write(history.copy(copies = (added + history.copies).sortedByDescending { it.created }))
        return added.size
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
            BackupHistory(copies, reviewed, json.getBoolean("automatic"), preferences)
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
            "deviceType" to type.kind,
            "automatic" to next.automatic,
            "deviceAutomatic" to JSONObject(next.preferences),
            "reviewed" to JSONArray(next.reviewed),
            "copies" to JSONArray(next.copies.map(::encodeCopy)),
        ).toString().toByteArray()
        requireInput(bytes.size <= MAX_BYTES) { Guidance(R.string.backup_full) }
        try {
            file.replace(bytes)
        } catch (_: Exception) {
            unavailable(Guidance(R.string.backup_save_failed))
        }
        cache = next
    }

    private companion object {
        const val MAX_COPIES = 96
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

/** Rebuilds a copy; SettingsCopy and SavedSetting reject unsafe paths and values. */
internal fun decodeCopy(type: WifiDevice, row: JSONObject) = SettingsCopy(
    row.getString("id"),
    BackupProfile(type, row.getString("device"), row.getString("model"), row.getString("pairing")),
    row.getLong("created"),
    CopyKind.valueOf(row.getString("kind")),
    row.getString("input"),
    row.getJSONArray("settings").values().map {
        val item = it as JSONObject
        SavedSetting(
            type,
            item.getString("path"),
            item.getString("label"),
            ControlKind.valueOf(item.getString("kind")),
            item.getString("value"),
        )
    },
    row.getInt("missed"),
    if (row.has("customMode")) row.get("customMode") as Boolean else null,
)
