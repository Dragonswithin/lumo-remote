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
) {
    fun toJson() = json("id" to id, "name" to name, "url" to url, "opens" to opens)
}

internal data class PinnedShortcut(val app: String, val label: String) {
    fun toJson() = json("type" to "app", "app" to app, "label" to label)
}

internal data class ShortcutList(val pins: List<PinnedShortcut>, val custom: List<CustomShortcut>)

internal data class ListedApp(val id: String, val name: String, val category: String)

internal data class CatalogListing(
    val source: String,
    val fetched: Double?,
    val updateFailed: Boolean,
    val apps: List<ListedApp>,
)
