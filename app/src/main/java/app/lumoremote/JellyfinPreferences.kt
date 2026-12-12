/**
 * Edits server connections and their TV shortcuts together on a worker. DeviceStore commits changes
 * atomically. Public shortcut models never carry credentials. Validation and connection errors
 * propagate.
 */
package app.lumoremote

import java.net.URI
import org.json.JSONObject

internal data class JellyfinSettings(val url: String, val enabled: Boolean, val addresses: String)

// Keep credentials out of generated toString methods and saved UI state.
internal class JellyfinForm(val url: String, val key: String, val addresses: String)

internal data class JellyfinProfile(
    val name: String,
    val player: String,
    val connection: JellyfinSettings,
)

internal class JellyfinPreferences(private val store: DeviceStore) {
    private fun profile(state: JSONObject, id: String?): JSONObject {
        if (id == null) return json("jellyfin" to state.optJSONObject("pending_jellyfin"))
        return state.rows("custom_apps").find {
            it.string("id") == id && it.optJSONObject("jellyfin") != null
        } ?: error("This Jellyfin shortcut was removed.")
    }

    fun settings(id: String?): JellyfinProfile {
        val row = profile(store.snapshot(), id)
        return JellyfinProfile(
            row.string("name").ifEmpty { "Jellyfin" },
            row.string("url"),
            Jellyfin.settings(row),
        )
    }

    fun save(
        id: String?,
        name: String,
        playerUrl: String,
        form: JellyfinForm,
        pin: Boolean,
    ): String {
        val validateConnection = Jellyfin.settingsUpdate(form)
        val url = playerUrl.trim()
        val uri = runCatching { URI(url) }.getOrNull()
        require(
            uri != null &&
                uri.scheme in setOf("http", "https") &&
                !uri.host.isNullOrBlank() &&
                uri.userInfo == null &&
                (uri.port == -1 || uri.port in 1..65535) &&
                url.length <= 500
        ) {
            "Enter the full web address the TV should open."
        }
        return store.update { state ->
            val connection = profile(state, id)
            validateConnection(connection)
            require(
                !url.contains(
                    connection.getJSONObject("jellyfin").getString("key"),
                    ignoreCase = true,
                )
            ) {
                "Remove the API key from the TV player URL."
            }
            val shortcut =
                CustomShortcut(id ?: "jellyfin-" + uid().take(24), name.trim(), url, "tv")
            val saved = shortcuts(state)
            val custom =
                if (id == null) saved.custom + shortcut
                else saved.custom.map { if (it.id == id) shortcut else it }
            val pins =
                saved.pins.map {
                    if (it.app == id && it.label == connection.string("name"))
                        it.copy(label = shortcut.name)
                    else it
                } +
                    if (id == null && pin) listOf(PinnedShortcut(shortcut.id, shortcut.name))
                    else emptyList()
            saveShortcuts(state, ShortcutList(pins, custom), emptySet())
            state
                .rows("custom_apps")
                .first { it.string("id") == shortcut.id }
                .put("jellyfin", connection.getJSONObject("jellyfin"))
            if (id == null) state.remove("pending_jellyfin")
            shortcut.id
        }
    }

    fun test(id: String?, form: JellyfinForm) = Jellyfin.test(profile(store.snapshot(), id), form)

    fun disconnect(id: String?) {
        store.update { state ->
            if (id == null) state.remove("pending_jellyfin")
            else {
                profile(state, id)
                val saved = shortcuts(state)
                saveShortcuts(
                    state,
                    ShortcutList(
                        saved.pins.filterNot { it.app == id },
                        saved.custom.filterNot { it.id == id },
                    ),
                    emptySet(),
                )
            }
        }
    }
}

/** A confirmed launch disambiguates two server profiles sharing a browser landing page. */
internal fun playbackProfile(
    state: JSONObject,
    lastLaunch: String,
    foreground: () -> JSONObject,
): JSONObject? {
    val rows = state.rows("custom_apps").filter { it.optJSONObject("jellyfin") != null }
    if (rows.isEmpty())
        return state.optJSONObject("pending_jellyfin")?.let { json("jellyfin" to it) }
    if (rows.size == 1) return rows.single()
    val app = foreground()
    if (app.string("APP_ID") != "17" || app.string("NAME_SPACE") != "4") return null
    val candidates = matchPlayer(app.string("MESSAGE"), rows) { it.string("url") }
    return candidates.singleOrNull() ?: candidates.find { it.string("id") == lastLaunch }
}
