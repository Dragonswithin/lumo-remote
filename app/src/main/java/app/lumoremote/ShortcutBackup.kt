/**
 * Carries custom shortcuts, each TV's pinned buttons and Jellyfin addresses between phones in the
 * settings file that BackupFile defines. TVs are named by the same hashed identity as settings copies,
 * because pairing again gives a TV a new local ID. API keys never enter a copy, and a shortcut whose
 * address fails today's checks, which refuse embedded credentials, is counted and left out.
 *
 * Loading only adds. An existing shortcut keeps the phone's version, and a TV with edited pins gains the
 * missing ones after its own. Collecting, checking and merging are pure. ShortcutBackup reads and commits
 * through DeviceStore on the backup worker. A failed check or write leaves the saved remotes unchanged.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

private const val MAX_TVS = 64
private const val MAX_SHORTCUTS = 50
private const val MAX_PINS = 100
private const val MAX_ALIASES = 16
private val catalogId = Regex("[0-9]{1,10}")

/** Extra addresses are keyed by the hashed identity of the TV that uses them. */
internal data class ServerCopy(val url: String, val addresses: Map<String, List<String>>) {
    init {
        require(url == url.trim() && apiAddressError(url) == null)
        require(addresses.size <= MAX_TVS && addresses.keys.all(sourceKey::matches))
        require(addresses.values.all { it.size in 1..MAX_ALIASES && it.all(::isNumericIp) })
    }
}

internal data class LinkCopy(val shortcut: CustomShortcut, val server: ServerCopy? = null) {
    init {
        require(shortcutId.matches(shortcut.id) && shortcut.errors().first == null)
        require(shortcut.url == shortcut.url.trim() && shortcut.name == shortcutName(shortcut.name))
        require(server == null || shortcut.opens == "tv")
    }
}

/** [skipped] counts the shortcuts left out while collecting. It is never written to a file. */
internal data class ShortcutCopy(
    val links: List<LinkCopy> = emptyList(),
    val pins: Map<String, List<PinnedShortcut>> = emptyMap(),
    val skipped: Int = 0,
) {
    val empty get() = links.isEmpty() && pins.isEmpty()

    init {
        val ids = links.map { it.shortcut.id }.toSet()
        require(links.size <= MAX_SHORTCUTS && ids.size == links.size)
        require(pins.size <= MAX_TVS && pins.keys.all(sourceKey::matches))
        require(pins.values.all { row -> row.size <= MAX_PINS && row.all { it.portable(ids) } })
    }
}

/** [keyless] names the loaded servers that still need an API key on this phone. */
internal data class ShortcutImport(
    val added: Int = 0,
    val pinned: Boolean = false,
    val keyless: List<String> = emptyList(),
) {
    val changed get() = added > 0 || pinned
}

private fun PinnedShortcut.portable(custom: Set<String>) =
    (app == CAST_APP_ID || app in custom || catalogId.matches(app)) &&
        shortcutNameError(label) == null && label == shortcutName(label)

private fun JSONObject.tvsByIdentity() =
    rows("devices").filter { it.string("kind") == "tv" }.associateBy(BackupProfile::savedIdentity)

private fun JSONArray.pins() = rows().map { PinnedShortcut(it.string("app"), it.string("label")) }

private fun JSONObject.linkCopy(tvs: Map<String, JSONObject>): LinkCopy? = try {
    val link = CustomShortcut(string("id"), shortcutName(string("name")), string("url").trim(), string("opens"))
    LinkCopy(link, optJSONObject("jellyfin")?.let { ServerCopy(it.string("url"), savedTvAddresses(it, tvs)) })
} catch (_: IllegalArgumentException) {
    null
}

internal fun collectShortcuts(state: JSONObject): ShortcutCopy {
    val tvs = state.tvsByIdentity()
    val rows = state.rows("custom_apps")
    val links = rows.mapNotNull { it.linkCopy(tvs) }.distinctBy { it.shortcut.id }.take(MAX_SHORTCUTS)
    val ids = links.map { it.shortcut.id }.toSet()
    val pins = tvs.mapNotNull { (identity, tv) ->
        val saved = tv.optJSONArray("shortcuts") ?: state.optJSONArray("shortcuts") ?: return@mapNotNull null
        val named = saved.pins().map { it.copy(label = shortcutName(it.label)) }
        identity to named.filter { it.portable(ids) }.take(MAX_PINS)
    }
    return ShortcutCopy(links, pins.toMap(), rows.size - links.size)
}

/** Edits [state] in memory. Limits are checked before the caller can commit it. */
internal fun mergeShortcuts(state: JSONObject, copy: ShortcutCopy): ShortcutImport {
    if (copy.empty) return ShortcutImport()
    val tvs = state.tvsByIdentity()
    val rows = state.rows("custom_apps").toMutableList()
    val local = mutableMapOf<String, JSONObject>()
    var added = 0
    for (link in copy.links) {
        val shortcut = link.shortcut
        val row = rows.find { it.string("id") == shortcut.id }
            ?: rows.find {
                // The same page may have been set up by hand again before the file was loaded.
                it.string("url") == shortcut.url && it.string("opens") == shortcut.opens &&
                    (it.optJSONObject("jellyfin") != null) == (link.server != null)
            }
            ?: shortcut.toJson().also { fresh ->
                link.server?.let { fresh.put("jellyfin", keylessServer(it.url, it.addresses, tvs)) }
                rows += fresh
                added++
            }
        local[shortcut.id] = row
    }
    val custom = rows.map { CustomShortcut(it.string("id"), "", "", "") }
    ShortcutList(emptyList(), custom).limitError()?.let(::invalidInput)
    if (added > 0) state.put("custom_apps", JSONArray(rows))

    var pinned = false
    for ((identity, saved) in copy.pins) {
        val tv = tvs[identity] ?: continue
        val incoming = saved.map { pin -> pin.copy(app = local[pin.app]?.string("id") ?: pin.app) }
        val current = (tv.optJSONArray("shortcuts") ?: state.optJSONArray("shortcuts"))?.pins() ?: defaultPins
        val merged =
            if (current == defaultPins) incoming
            else current + incoming.filter { pin -> current.none { it.app == pin.app } }
        ShortcutList(merged, emptyList()).limitError()?.let(::invalidInput)
        if (merged == current) continue
        tv.put("shortcuts", JSONArray(merged.map { it.toJson() }))
        pinned = true
    }
    val keyless = copy.links.filter { it.server != null }.mapNotNull { local[it.shortcut.id] }
        .filter { it.optJSONObject("jellyfin") != null && !it.jellyfinConnected() }.map { it.string("name") }
    return ShortcutImport(added, pinned, keyless.distinct())
}

internal fun encodeShortcuts(copy: ShortcutCopy) = json(
    "custom" to JSONArray(copy.links.map { link ->
        link.shortcut.toJson().apply {
            link.server?.let { server ->
                val addresses = JSONObject()
                for ((identity, list) in server.addresses) addresses.put(identity, JSONArray(list))
                put("server", json("url" to server.url, "addresses" to addresses))
            }
        }
    }),
    "pins" to JSONObject().apply {
        for ((identity, list) in copy.pins) put(identity, JSONArray(list.map { it.toJson() }))
    },
)

/** Throws on any row of the wrong type. The data classes above reject unsafe values. */
internal fun decodeShortcuts(body: JSONObject): ShortcutCopy {
    val links = body.getJSONArray("custom").values().map {
        val row = it as JSONObject
        val link = CustomShortcut(
            row.get("id") as String, row.get("name") as String, row.get("url") as String, row.get("opens") as String,
        )
        val server = if (row.has("server")) row.getJSONObject("server") else null
        LinkCopy(link, server?.let { saved ->
            val addresses = saved.getJSONObject("addresses")
            ServerCopy(saved.get("url") as String, addresses.lists { address -> address as String })
        })
    }
    return ShortcutCopy(links, body.getJSONObject("pins").lists {
        val pin = it as JSONObject
        PinnedShortcut(pin.get("app") as String, pin.get("label") as String)
    })
}

private fun <T> JSONObject.lists(read: (Any) -> T): Map<String, List<T>> =
    keys().asSequence().associateWith { getJSONArray(it).values().map(read) }

internal class ShortcutBackup(private val store: DeviceStore, private val refreshArtwork: () -> Unit = {}) {
    fun copy() = collectShortcuts(store.snapshot())

    /** What loading [copy] would change now. Throws if the result would exceed a limit. */
    fun preview(copy: ShortcutCopy) = mergeShortcuts(store.snapshot(), copy)

    fun load(copy: ShortcutCopy): ShortcutImport {
        // An unchanged load must not restart the monitor or cancel pending commands.
        preview(copy).let { if (!it.changed) return it }
        try {
            return store.update { mergeShortcuts(it, copy) }.also { refreshArtwork() }
        } catch (_: IOException) {
            unavailable(Guidance(R.string.backup_save_failed))
        }
    }
}
