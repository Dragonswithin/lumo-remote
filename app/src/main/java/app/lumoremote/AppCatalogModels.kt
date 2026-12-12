/**
 * Models catalog entries, shortcut buttons and SmartCast launch payloads in memory. JSON is used at
 * the catalog cache, device wire and persistence boundaries. Malformed catalog rows are skipped.
 */
package app.lumoremote

import org.json.JSONObject

internal data class AppPayload(val namespace: Int, val appId: String, val message: String?) {
    val webPage
        get() = namespace == 4 && appId == "17"

    fun toWire() = json("NAME_SPACE" to namespace, "APP_ID" to appId, "MESSAGE" to message)

    companion object {
        fun fromCatalog(row: JSONObject): AppPayload? {
            val space = row.opt("NAME_SPACE") as? Int ?: return null
            val id = row.opt("APP_ID") as? String ?: return null
            if (!row.has("MESSAGE") || !row.isNull("MESSAGE") && row.opt("MESSAGE") !is String)
                return null
            return AppPayload(space, id, row.opt("MESSAGE") as? String)
        }
    }
}

internal data class CatalogApp(
    val name: String,
    val payload: AppPayload,
    val icon: String? = null,
) {
    fun toCache() =
        json("name" to name, "payload" to payload.toWire()).apply {
            if (icon != null) put("icon", icon)
        }

    companion object {
        fun fromCache(row: JSONObject): CatalogApp? {
            val payload = row.optJSONObject("payload")?.let(AppPayload::fromCatalog) ?: return null
            return CatalogApp(row.getString("name"), payload, row.opt("icon") as? String)
        }
    }
}

internal data class CustomShortcut(
    val id: String,
    val name: String,
    val url: String,
    val opens: String,
    val jellyfin: Boolean = false,
) {
    fun toJson() = json("id" to id, "name" to name, "url" to url, "opens" to opens)
}

internal data class PinnedShortcut(val app: String, val label: String) {
    fun toJson() = json("type" to "app", "app" to app, "label" to label)
}

internal data class ShortcutList(val pins: List<PinnedShortcut>, val custom: List<CustomShortcut>) {
    fun phoneUrl(id: String): String? =
        custom.firstOrNull { it.id == id && it.opens == "phone" }?.url

    fun buttonLabel(id: String, label: String) = if (phoneUrl(id) != null) "$label ↗" else label
}

internal data class HomeApp(val id: String, val label: String, val playerUrl: String = "")

internal data class HomeChoices(val selected: String, val apps: List<HomeApp>)

internal data class ListedApp(val id: String, val name: String, val category: String)

internal val jellyfinListing = ListedApp("local:jellyfin", "Jellyfin", "Streaming services")

internal fun tvAppDirectory(apps: List<ListedApp>) =
    (apps.filterNot { it.name.equals(jellyfinListing.name, true) } + jellyfinListing).sortedBy {
        it.name.lowercase()
    }

internal data class CatalogListing(
    val source: String,
    val fetched: Double?,
    val updateFailed: Boolean,
    val apps: List<ListedApp>,
)
