/**
 * Supplies default TV pins, validates shortcut edits and identifies visible apps on workers.
 * Launches poll the device on a dedicated worker. Firmware errors propagate to the caller.
 * No direct persistence.
 */
package app.lumoremote

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

internal val shortcutId = Regex("(?=.*[a-z-])[a-z0-9-]{1,40}")

internal val defaultPins = listOf("44", "33", "34", "90").map { id ->
    PinnedShortcut(id, builtInApps.getValue(id).name)
}

/** Older installations have phone-wide defaults. The first edit shadows them on just one TV. */
private fun JSONObject.tvForApps(): JSONObject? {
    val selected = string("selected")
    val group = groupTarget()?.members.orEmpty()
    return rows("devices").singleOrNull {
        it.string("kind") == "tv" && (it.string("id") in group || it.string("id") == selected)
    }
}

internal fun JSONObject.homeApp(): String =
    tvForApps()?.optString("home_app", string("home_app")).orEmpty()

internal fun JSONObject.setHomeApp(target: String, app: String) {
    val row = selectedDeviceRecord(this, target)
    row.put("home_app", app)
    releaseHomeInput(target)
}

/** A newly added TV never inherits an older TV's automatic Home launch or custom buttons. */
internal fun JSONObject.startTvPreferences(state: JSONObject) {
    if (state.has("home_app")) put("home_app", "")
    if (state.has("shortcuts")) put("shortcuts", JSONArray(defaultPins.map { it.toJson() }))
}

internal fun customApps(state: JSONObject) =
    state.rows("custom_apps").map {
        CustomShortcut(
            it.string("id"),
            it.string("name"),
            it.string("url"),
            it.string("opens"),
            it.optJSONObject("jellyfin") != null,
            it.optJSONObject("jellyfin")?.string("url")?.let(::safeWebsite).orEmpty(),
        )
    }

internal fun legacyJellyfinShortcut(custom: List<CustomShortcut>): String? {
    val tv = custom.filter { it.opens == "tv" }
    return tv.find { it.id == "jellyfin" }?.id
        ?: tv.singleOrNull { it.name.equals("Jellyfin", true) }?.id
}

internal fun shortcuts(state: JSONObject): ShortcutList {
    val apps = customApps(state)
    val saved = state.tvForApps()?.optJSONArray("shortcuts") ?: state.optJSONArray("shortcuts")
    val pins =
        saved?.rows()?.map {
            PinnedShortcut(it.string("app"), it.string("label"))
        } ?: defaultPins
    return ShortcutList(pins, apps)
}

/**
 * A screen saves its whole list, so one read before a settings file finished loading would delete the
 * shortcuts that the file added. Refuse the save when [shown] is no longer what is stored.
 */
internal fun requireCurrentShortcuts(state: JSONObject, shown: ShortcutList) =
    requireInput(shortcuts(state) == shown) { Guidance(R.string.issue_shortcuts_changed) }

internal fun saveShortcuts(
    state: JSONObject,
    draft: ShortcutList,
    catalog: Set<String>,
): ShortcutList {
    val ids = mutableSetOf<String>()
    draft.limitError()?.let(::invalidInput)
    val original = state.rows("custom_apps").associateBy { it.string("id") }
    val prior = shortcuts(state)
    val existing = prior.custom.associateBy { it.id }
    val saved =
        draft.custom.map { row ->
            // Leave unrelated legacy records intact. Every new or changed row is validated.
            if (existing[row.id] == row && ids.add(row.id)) return@map original.getValue(row.id)
            row.errors().first?.let(::invalidInput)
            val name = shortcutName(row.name)
            val url = row.url.trim()
            val opens = row.opens
            var id = row.id
            if (!shortcutId.matches(id) || id in ids)
                id = "custom-" + uid().take(8)
            ids.add(id)
            CustomShortcut(id, name, url, opens).toJson().apply {
                if (opens == "tv")
                    original[id]?.optJSONObject("jellyfin")?.let { put("jellyfin", it) }
            }
        }
    val kept = prior.pins.map { it.app }.filter { it.matches(Regex("[0-9]+")) || isTvAppId(it) }
    val pins = draft.pins
    val normalized =
        pins.map { row ->
            val id = row.app
            requireInput(id == CAST_APP_ID || id in ids || id in kept || id in catalog) {
                Guidance(R.string.issue_unknown_pin_app)
            }
            shortcutNameError(row.label)?.let(::invalidInput)
            PinnedShortcut(id, shortcutName(row.label))
        }
    val tvIds = saved.filter { it.string("opens") == "tv" }.map { it.string("id") }
    clearShortcutReferences(state, original.keys - tvIds.toSet(), original.keys - ids)
    state.put("custom_apps", JSONArray(saved))
    val owner = state.tvForApps() ?: state
    owner.put("shortcuts", JSONArray(normalized.map { it.toJson() }))
    return ShortcutList(normalized, customApps(state))
}

private fun clearShortcutReferences(state: JSONObject, removed: Set<String>, deleted: Set<String>) {
    if (removed.isEmpty() && deleted.isEmpty()) return
    for (device in listOf(state) + state.rows("devices").filter { it.string("kind") == "tv" }) {
        if (device.string("home_app") in removed) device.put("home_app", "")
        if (device.string("last_jellyfin") in removed) device.remove("last_jellyfin")
        if (deleted.isNotEmpty()) device.optJSONArray("shortcuts")?.let { pins ->
            device.put("shortcuts", JSONArray(pins.rows().filterNot { it.string("app") in deleted }))
        }
    }
}

/** Disconnect a server even if another shortcut or pin cannot pass today's form validation. */
internal fun removeServerShortcut(state: JSONObject, id: String) {
    val apps = state.rows("custom_apps")
    requireInput(apps.any { it.string("id") == id && it.optJSONObject("jellyfin") != null }) {
        Guidance(R.string.issue_jellyfin_removed)
    }
    state.put("custom_apps", JSONArray(apps.filterNot { it.string("id") == id }))
    clearShortcutReferences(state, setOf(id), setOf(id))
}

internal fun launchable(
    catalog: Map<String, CatalogApp>,
    state: JSONObject,
): Map<String, CatalogApp> =
    catalog +
        customApps(state)
            .filter { it.opens == "tv" && webAddressError(it.url) == null }
            .associate { it.id to CatalogApp(it.name, AppPayload(4, "17", it.url)) }

/**
 * Prefer the exact launch URL, then the most specific directory after a player navigates within its
 * site.
 */
internal fun <T> matchPlayer(
    pageUrl: String,
    rows: List<T>,
    allowDirectory: (T) -> Boolean = { true },
    url: (T) -> String,
): List<T> {
    val exact = rows.filter { url(it) == pageUrl }
    if (exact.isNotEmpty()) return exact
    val page = runCatching { URI(pageUrl) }.getOrNull() ?: return emptyList()
    if (page.host == null || page.scheme != "https" || page.rawUserInfo != null) return emptyList()
    val sites = rows.mapNotNull { row ->
        val site = runCatching { URI(url(row)) }.getOrNull() ?: return@mapNotNull null
        if (site.host == null || site.scheme != "https" || site.rawUserInfo != null ||
            site.httpsOrigin() != page.httpsOrigin()
        ) null else row to site
    }
    val samePath = sites.filter { it.second.rawPath == page.rawPath }
    if (samePath.isNotEmpty()) return samePath.map { it.first }
    // A root player never owns other pages on its host. Prefer the most specific subdirectory.
    val matches = sites.mapNotNull { (row, site) ->
        val path = site.resolve(".").rawPath
        if (path.length > 1 && page.normalize().rawPath.startsWith(path)) row to path else null
    }
    val longest = matches.maxOfOrNull { it.second.length }
    return matches.filter { (row, path) ->
        path.length == longest && (page.rawPath == path || allowDirectory(row))
    }.map { it.first }
}

/** Browser payloads carry a page identity. Only native apps can use interchangeable namespaces. */
internal fun AppPayload.matches(observed: JSONObject): Boolean {
    if (observed.string("APP_ID") != appId) return false
    val actual = observed.string("NAME_SPACE")
    if (webPage) return actual == "4" && observed.opt("MESSAGE") == (message ?: JSONObject.NULL)
    if (actual == "4" && appId == "17") return false
    return actual == namespace.toString() || namespace in setOf(2, 4) && actual in setOf("2", "4")
}

internal fun identifyApp(observed: JSONObject, apps: Map<String, CatalogApp>): String? {
    if (observed.string("NAME_SPACE") == "4" && observed.string("APP_ID") == "17") {
        val webApps = apps.entries.filter { it.value.payload.webPage }
        return matchPlayer(observed.string("MESSAGE"), webApps) {
                it.value.payload.message.orEmpty()
            }
            .singleOrNull()
            ?.key
    }
    return apps.entries.find { (_, app) -> app.payload.matches(observed) }?.key
}

// Firmware can keep returning the last SmartCast app after switching to another input.
internal fun Device.visibleApp(sources: List<TvInput> = inputs()): JSONObject {
    if (sources.singleOrNull { it.selected }?.smartCast != true) return JSONObject()
    return get("/app/current").optJSONObject("ITEM")?.optJSONObject("VALUE") ?: JSONObject()
}

internal const val CHROMECAST = "Chromecast"

internal fun JSONObject.isBackdrop() = string("NAME_SPACE") == "0" && string("APP_ID") == CAST_BACKDROP

/** SmartCast's own Home screen, the only page a Home app or an allowed TV's Home input replaces. */
internal fun JSONObject.isStockHome(): Boolean {
    if (string("NAME_SPACE") != "4" || string("APP_ID") != "1") return false
    val page = string("MESSAGE")
    val address = page.substringBefore('#').substringBefore('?').substringAfter("://")
    return address == "127.0.0.1:12345/scfs/sctv/main.html" &&
        page.substringAfter('#', "") in listOf("", "/", "/home")
}

internal fun Device.launch(id: String, apps: Map<String, CatalogApp>): Boolean {
    val app =
        apps[id]
            ?: unavailable(
                if (id.matches(Regex("[0-9]+"))) Guidance(R.string.issue_app_not_cached)
                else Guidance(R.string.issue_unknown_app)
            )
    val wanted = app.payload
    if (wanted.webPage) webAddressError(wanted.message.orEmpty())?.let(::invalidInput)
    put("/app/launch", json("VALUE" to wanted.toWire()))
    return awaitApp(4, wanted::matches)
}

internal fun Device.awaitApp(seconds: Int, matches: (JSONObject) -> Boolean) =
    awaitPresentation(seconds) { matches(visibleApp()) }

internal fun awaitPresentation(seconds: Int, matches: () -> Boolean): Boolean {
    val deadline = System.nanoTime() + seconds * 1_000_000_000L
    while (true) {
        try {
            val confirmed = matches()
            if (confirmed || System.nanoTime() >= deadline) return confirmed
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Some TVs briefly stop reporting the foreground app as it changes.
            if (System.nanoTime() >= deadline) throw e
        }
        val remaining = deadline - System.nanoTime()
        if (remaining > 0)
            java.util.concurrent.TimeUnit.NANOSECONDS.sleep(minOf(remaining, 250_000_000L))
    }
}
