/**
 * Defines the settings file a user saves outside Lumo, so TV and soundbar copies survive an
 * uninstall or cleared storage. Pure encoding and validation for worker use. BackupDocuments reads and
 * writes the user's chosen document. The file holds the same copies as SettingsArchive (settings
 * values, labels, input names and hashed device identities) and never pairing tokens, keys or
 * passwords, which the archive cannot hold. Any malformed, oversized or foreign file is rejected
 * whole with fixed guidance, so a failed load changes nothing.
 */
package app.lumoremote

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

private const val BACKUP_FILE_FORMAT = "lumo-remote-settings"
private const val BACKUP_FILE_VERSION = 1

/** Two full archives plus JSON framing. Larger documents are refused before parsing. */
internal const val BACKUP_FILE_MAX_BYTES = 13 * 1024 * 1024

internal fun encodeBackupFile(copies: Map<WifiDevice, List<SettingsCopy>>): ByteArray {
    require(copies.isNotEmpty() && copies.all { (type, rows) -> rows.all { it.owner.type == type } })
    val body = json("format" to BACKUP_FILE_FORMAT, "version" to BACKUP_FILE_VERSION)
    for ((type, rows) in copies) body.put(type.kind, JSONArray(rows.map(::encodeCopy)))
    return body.toString().toByteArray().also { require(it.size <= BACKUP_FILE_MAX_BYTES) }
}

internal fun decodeBackupFile(bytes: ByteArray): Map<WifiDevice, List<SettingsCopy>> =
    try {
        require(bytes.size <= BACKUP_FILE_MAX_BYTES)
        val input = JSONTokener(bytes.decodeToString(throwOnInvalidSequence = true))
        val body = input.nextValue() as JSONObject
        require(input.nextClean() == '\u0000')
        require(body.get("format") == BACKUP_FILE_FORMAT && body.get("version") == BACKUP_FILE_VERSION)
        require(WifiDevice.entries.any { body.has(it.kind) })
        WifiDevice.entries.associateWith { type ->
            val rows = if (body.has(type.kind)) body.getJSONArray(type.kind) else JSONArray()
            require(rows.length() <= MAX_COPIES)
            rows.values().map { decodeCopy(type, it as JSONObject) }.also { copies ->
                require(copies.map { it.id }.toSet().size == copies.size)
            }
        }
    } catch (_: Exception) {
        unavailable(Guidance(R.string.backup_file_invalid))
    }
