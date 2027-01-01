/**
 * Scopes optional Jellyfin addresses to one paired TV on a worker. Only DeviceStore commits edits.
 * A legacy address list is usable with a sole SmartCast TV. All paired TVs reserve their own
 * addresses, including those without Jellyfin controls. Conflicting addresses never grant
 * playback controls. Parsing accepts numeric addresses only and cannot look up hostnames. For a
 * settings file, ShortcutBackup exchanges local TV IDs for hashed identities here.
 */
package app.lumoremote

import java.net.InetAddress
import org.json.JSONArray
import org.json.JSONObject

private const val BY_TV = "addresses_by_tv"

internal fun numericAddress(value: String): InetAddress? =
    if (isNumericIp(value)) runCatching { InetAddress.getByName(value) }.getOrNull() else null

internal class JellyfinAddresses(private val state: JSONObject) {
    private val roster = publicDevices(state)
    private val tvs = roster.devices.filter { it.kind == "tv" }
    private val selected = roster.activeTv
    val id = selected?.id
    val label = selected?.let(roster::label)

    private val others = tvs.filter { it.id != id }

    private fun aliases(book: JSONObject?): Set<InetAddress> =
        others.flatMap { tv -> book?.optJSONArray(tv.id)?.values().orEmpty().filterIsInstance<String>() }
            .mapNotNull(::numericAddress)
            .toSet()

    private fun occupied(book: JSONObject?) = aliases(book) + others.mapNotNull { numericAddress(it.host) }

    fun otherAliases(profileId: String): Set<InetAddress> {
        val row = state.rows("custom_apps").firstOrNull { it.string("id") == profileId }
        return aliases(row?.optJSONObject("jellyfin")?.optJSONObject(BY_TV))
    }

    /** Pass only this TV's addresses to the editor and session matcher, never the entire book. */
    fun forTv(row: JSONObject): JSONObject {
        val connection = row.optJSONObject("jellyfin") ?: return row
        val book = connection.optJSONObject(BY_TV)
        val saved =
            when {
                id == null -> null
                book != null -> book.optJSONArray(id)
                others.none { it.smartCast } -> connection.optJSONArray("addresses")
                else -> null
            }
        val occupied = occupied(book)
        val aliases = saved?.values().orEmpty().filterIsInstance<String>().filter { address ->
            numericAddress(address)?.let { it !in occupied } == true
        }
        val scoped = connection.fields("url", "key").put("addresses", JSONArray(aliases))
        return row.fields("id", "name", "url").put("jellyfin", scoped)
    }

    fun save(connection: JSONObject, addresses: String) {
        val aliases = parseTvAddresses(addresses)
        if (id == null) {
            requireInput(aliases.isEmpty()) { Guidance(R.string.issue_select_tv) }
            return
        }
        val book = connection.optJSONObject(BY_TV) ?: JSONObject()
        val occupied = occupied(book)
        requireInput(aliases.all { numericAddress(it)?.let { ip -> ip !in occupied } == true }) {
            Guidance(R.string.issue_tv_address_conflict)
        }
        if (aliases.isEmpty()) book.remove(id) else book.put(id, JSONArray(aliases))
        connection.put(BY_TV, book)
        connection.remove("addresses")
    }
}

/** Every TV's own extra addresses, keyed by the identities in [tvs]. A legacy list needs a sole TV. */
internal fun savedTvAddresses(connection: JSONObject, tvs: Map<String, JSONObject>): Map<String, List<String>> {
    val book = connection.optJSONObject(BY_TV)
    return tvs.mapNotNull { (identity, tv) ->
        val saved =
            when {
                book != null -> book.optJSONArray(tv.string("id"))
                tvs.size == 1 -> connection.optJSONArray("addresses")
                else -> null
            }
        val list = saved?.values().orEmpty().filterIsInstance<String>().filter(::isNumericIp)
        if (list.isEmpty()) null else identity to list
    }.toMap()
}

/** A connection loaded from a file. It stays without playback controls until the user adds a key. */
internal fun keylessServer(url: String, addresses: Map<String, List<String>>, tvs: Map<String, JSONObject>) =
    json("url" to url).apply {
        val book = JSONObject()
        for ((identity, list) in addresses) tvs[identity]?.let { book.put(it.getString("id"), JSONArray(list)) }
        if (book.length() > 0) put(BY_TV, book)
    }

/** Removing a TV must not transfer its addresses to a newly sole TV. */
internal fun forgetJellyfinAddresses(state: JSONObject, tvId: String) {
    val connections = state.rows("custom_apps").mapNotNull { it.optJSONObject("jellyfin") }
    for (connection in connections + listOfNotNull(state.optJSONObject("pending_jellyfin"))) {
        connection.optJSONObject(BY_TV)?.remove(tvId)
        connection.remove("addresses")
    }
}
