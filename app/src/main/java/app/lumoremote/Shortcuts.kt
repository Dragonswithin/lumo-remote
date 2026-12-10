/**
 * Validates shortcut edits and resolves app identities. Launches poll the device on a dedicated
 * worker. Firmware errors propagate to the caller. This file does not persist state directly.
 */
package app.lumoremote

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

private val defaultPins =
    listOf(PinnedShortcut("44", "YouTube"), PinnedShortcut("33", "Prime Video"))

internal fun customApps(state: JSONObject) =
    state.rows("custom_apps").map {
        CustomShortcut(it.string("id"), it.string("name"), it.string("url"), it.string("opens"))
    }

internal fun phoneShortcut(state: JSONObject, id: String): String? =
    customApps(state).firstOrNull { it.opens == "phone" && it.id == id }?.url

internal fun jellyfinShortcut(custom: List<CustomShortcut>): String? {
    val tv = custom.filter { it.opens == "tv" }
    return tv.find { it.id == "jellyfin" }?.id
        ?: tv.singleOrNull { it.name.equals("Jellyfin", true) }?.id
}

internal fun shortcuts(state: JSONObject): ShortcutList {
    val apps = customApps(state)
    val pins =
        state.optJSONArray("shortcuts")?.rows()?.map {
            PinnedShortcut(it.string("app"), it.string("label"))
        } ?: defaultPins
    return ShortcutList(pins, apps)
}

internal fun saveShortcuts(
    state: JSONObject,
    draft: ShortcutList,
    catalog: Set<String>,
): ShortcutList {
    val ids = mutableSetOf<String>()
    fun label(text: String) =
        text.trim().replace(Regex("""\s+"""), " ").also {
            require(it.length in 1..30) { "Shortcut names must be 1 to 30 characters." }
        }
    val custom = draft.custom
    require(custom.size <= 50) { "At most 50 custom shortcuts." }
    val apps =
        custom.map { row ->
            val name = label(row.name)
            val url = row.url
            val uri = URI(url)
            require(
                url.length <= 500 &&
                    !uri.host.isNullOrEmpty() &&
                    uri.scheme in listOf("https", "http")
            ) {
                "Enter a web address for $name."
            }
            val opens = row.opens
            require(opens in listOf("tv", "phone")) {
                "Choose whether $name opens on the TV or phone."
            }
            var id = row.id
            if (!Regex("(?=.*[a-z-])[a-z0-9-]{1,40}").matches(id) || id in ids)
                id = "custom-" + uid().take(8)
            ids.add(id)
            CustomShortcut(id, name, url, opens)
        }
    val kept = shortcuts(state).pins.map { it.app }.filter { it.matches(Regex("[0-9]+")) }
    val pins = draft.pins
    require(pins.size <= 100) { "The remote holds at most 100 pinned buttons." }
    val normalized =
        pins.map { row ->
            val id = row.app
            require(id in ids || id in kept || id in catalog) {
                "Each pinned button must name a known app."
            }
            PinnedShortcut(id, label(row.label))
        }
    state.put("custom_apps", JSONArray(apps.map { it.toJson() }))
    state.put("shortcuts", JSONArray(normalized.map { it.toJson() }))
    return ShortcutList(normalized, apps)
}

internal fun launchable(
    catalog: Map<String, CatalogApp>,
    state: JSONObject,
): Map<String, CatalogApp> =
    catalog +
        customApps(state)
            .filter { it.opens == "tv" }
            .associate { it.id to CatalogApp(it.name, AppPayload(4, "17", it.url)) }

internal fun identifyApp(observed: JSONObject, apps: Map<String, CatalogApp>): String? {
    fun space(value: String) = if (value == "4") "2" else value
    if (observed.string("NAME_SPACE") == "4" && observed.string("APP_ID") == "17") {
        val page = observed.string("MESSAGE")
        for ((id, app) in apps) {
            val wanted = app.payload
            if (!wanted.webPage) continue
            val url = runCatching { URI(wanted.message) }.getOrNull() ?: continue
            if (url.host != null && page.startsWith(url.resolve(".").toString())) return id
        }
    }
    return apps.entries
        .find { (_, app) ->
            val wanted = app.payload
            !wanted.webPage &&
                observed.string("APP_ID") == wanted.appId &&
                space(observed.string("NAME_SPACE")) == space(wanted.namespace.toString())
        }
        ?.key
}

internal fun Device.currentApp() =
    get("/app/current").optJSONObject("ITEM")?.optJSONObject("VALUE") ?: JSONObject()

internal data class LaunchResult(val confirmed: Boolean, val observedId: String)

internal fun Device.launch(id: String, apps: Map<String, CatalogApp>): LaunchResult {
    val app =
        apps[id]
            ?: error(
                if (id.matches(Regex("[0-9]+")))
                    "This app is missing from the saved catalog. Connect to the internet and update the app list."
                else "Unknown app."
            )
    val wanted = app.payload
    put("/app/launch", json("VALUE" to wanted.toWire()))
    val deadline = System.nanoTime() + 4_000_000_000L
    var seen: JSONObject
    var confirmed: Boolean
    while (true) {
        try {
            seen = currentApp()
            confirmed =
                seen.string("APP_ID") == wanted.appId &&
                    seen.string("NAME_SPACE") == wanted.namespace.toString() &&
                    (!wanted.webPage || seen.opt("MESSAGE") == (wanted.message ?: JSONObject.NULL))
            if (confirmed || System.nanoTime() >= deadline) break
        } catch (e: Exception) {
            // Some TVs briefly stop reporting the foreground app as it changes.
            if (System.nanoTime() >= deadline) throw e
        }
        val remaining = deadline - System.nanoTime()
        if (remaining > 0)
            java.util.concurrent.TimeUnit.NANOSECONDS.sleep(minOf(remaining, 250_000_000L))
    }
    return LaunchResult(confirmed, seen.string("APP_ID"))
}
