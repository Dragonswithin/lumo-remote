/**
 * Edits server connections and their TV shortcuts together on a worker. DeviceStore commits changes
 * atomically. Public shortcut models never carry credentials. Validation and connection errors
 * propagate.
 */
package app.lumoremote

import org.json.JSONObject

/** [needsKey] marks a server loaded from a settings file, which never holds API keys. */
internal data class JellyfinSettings(
    val url: String,
    val enabled: Boolean,
    val addresses: String,
    val needsKey: Boolean = false,
) {
    /** The address a blank key field may keep its saved key for. */
    val keyedUrl get() = if (needsKey) "" else url
}

// Keep credentials out of generated toString methods and saved UI state.
internal class JellyfinForm(val url: String, val key: String, val addresses: String)

internal data class JellyfinProfile(
    val name: String,
    val player: String,
    val connection: JellyfinSettings,
    val tvId: String? = null,
    val tvLabel: String? = null,
)

internal class JellyfinPreferences(
    private val store: DeviceStore,
    private val refreshArtwork: () -> Unit = {},
) {
    private fun profile(state: JSONObject, id: String?): JSONObject {
        if (id == null) return json("jellyfin" to state.optJSONObject("pending_jellyfin"))
        return state.rows("custom_apps").find {
            it.string("id") == id && it.optJSONObject("jellyfin") != null
        } ?: unavailable(Guidance(R.string.issue_jellyfin_removed))
    }

    fun settings(id: String?): JellyfinProfile {
        val state = store.snapshot()
        val addresses = JellyfinAddresses(state)
        val row = addresses.forTv(profile(state, id))
        return JellyfinProfile(
            row.string("name").ifEmpty { "Jellyfin" },
            row.string("url"),
            Jellyfin.settings(row),
            addresses.id,
            addresses.label,
        )
    }

    fun save(
        id: String?,
        name: String,
        playerUrl: String,
        form: JellyfinForm,
        pin: Boolean,
        expectedTv: String? = publicDevices(store.snapshot()).activeTv?.id,
    ): String {
        val url = playerUrl.trim()
        webAddressError(url)?.let(::invalidInput)
        shortcutNameError(name)?.let(::invalidInput)
        val validateConnection = Jellyfin.settingsUpdate(form)
        return store.update { state ->
            val others = customApps(state).filter { it.jellyfin && it.id != id }.map { it.name }
            jellyfinNameError(name, others)?.let(::invalidInput)
            val connection = profile(state, id)
            validateConnection(connection)
            val addresses = JellyfinAddresses(state)
            requireInput(addresses.id == expectedTv) { Guidance(R.string.issue_remote_changed) }
            addresses.save(connection.getJSONObject("jellyfin"), form.addresses)
            requireInput(
                !url.contains(
                    connection.getJSONObject("jellyfin").getString("key"),
                    ignoreCase = true,
                )
            ) {
                Guidance(R.string.issue_key_in_player_url)
            }
            val shortcut =
                CustomShortcut(id ?: "jellyfin-" + uid().take(24), name.trim(), url, "tv")
            val saved = shortcuts(state)
            saveShortcuts(state, saved.editShortcut(shortcut, pin), emptySet())
            state
                .rows("custom_apps")
                .first { it.string("id") == shortcut.id }
                .put("jellyfin", connection.getJSONObject("jellyfin"))
            if (id == null) state.remove("pending_jellyfin")
            shortcut.id
        }.also { refreshArtwork() }
    }

    fun test(id: String?, form: JellyfinForm) = Jellyfin.test(profile(store.snapshot(), id), form)

    fun disconnect(id: String?) {
        store.update { state ->
            if (id == null) state.remove("pending_jellyfin")
            else removeServerShortcut(state, id)
        }
        refreshArtwork()
    }
}

/** Omit credentials from generated diagnostics. A null match means the TV reply was incomplete. */
internal class PlayerMatch(val profile: JSONObject? = null, val ambiguous: Boolean = false)

/**
 * A confirmed launch disambiguates two server profiles sharing a browser landing page. A server without
 * a key counts as an ordinary web page, so the TV's own playback keys keep working.
 */
internal fun playbackProfile(
    state: JSONObject,
    lastLaunch: String,
    foreground: () -> JSONObject,
): PlayerMatch? {
    val rows = state.rows("custom_apps").filter {
        it.string("opens") == "tv" && webAddressError(it.string("url")) == null
    }
    if (rows.none { it.jellyfinConnected() }) return PlayerMatch()
    val app = foreground()
    val id = app.string("APP_ID")
    val namespace = app.string("NAME_SPACE")
    if (id.isBlank() || namespace.isBlank()) return null
    if (id != "17" || namespace != "4") return PlayerMatch()
    if (app.string("MESSAGE").isBlank()) return null
    val candidates = matchPlayer(
        app.string("MESSAGE"), rows,
        allowDirectory = { it.string("id") == lastLaunch && lastLaunch.isNotEmpty() },
    ) { it.string("url") }
    if (candidates.isEmpty() || candidates.any { !it.jellyfinConnected() }) return PlayerMatch()
    val row = candidates.singleOrNull() ?: candidates.singleOrNull { it.string("id") == lastLaunch }
        ?: return PlayerMatch(ambiguous = true)
    return PlayerMatch(JellyfinAddresses(state).forTv(row))
}
