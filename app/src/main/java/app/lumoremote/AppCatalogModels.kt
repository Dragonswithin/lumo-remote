/**
 * Models catalog entries, Home choices, shortcut buttons and launch payloads in memory. JSON is
 * used at the catalog cache, device wire and persistence boundaries. Malformed catalog rows are
 * skipped.
 */
package app.lumoremote

import org.json.JSONObject

internal data class AppPayload(val namespace: Int, val appId: String, val message: String?) {
    val webPage
        get() = namespace == 4 && appId == "17"

    /** Programs the TV starts from its own storage. The YouTube player then loads YouTube's site. */
    val installed
        get() = namespace == NATIVE_APP || namespace == YOUTUBE_PLAYER

    fun toWire() = json("NAME_SPACE" to namespace, "APP_ID" to appId, "MESSAGE" to message)

    companion object {
        private const val NATIVE_APP = 3
        private const val YOUTUBE_PLAYER = 5

        fun fromCatalog(row: JSONObject): AppPayload? {
            val space = row.opt("NAME_SPACE") as? Int ?: return null
            val id = row.opt("APP_ID") as? String ?: return null
            if (!row.has("MESSAGE") || !row.isNull("MESSAGE") && row.opt("MESSAGE") !is String)
                return null
            return AppPayload(space, id, row.opt("MESSAGE") as? String).takeIf {
                !it.webPage || webAddressError(it.message.orEmpty()) == null
            }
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
    val serverHost: String = "",
) {
    fun toJson() = json("id" to id, "name" to name, "url" to url, "opens" to opens)
}

internal enum class ShortcutDestination { TV, CAST, PHONE }

/** What a button opens, as its badge shows it. TV apps differ only in how the TV starts them. */
internal enum class ShortcutKind { INSTALLED, WEB_APP, WEBSITE, CAST, PHONE }

/** A per-TV pin for the system app picker. Never a catalog ID, URL or launch payload. */
internal const val CAST_APP_ID = "local:cast-app"

/** Catalog pins have no custom entry and open on the TV. */
internal val CustomShortcut?.destination: ShortcutDestination
    get() =
        when (this?.opens) {
            "phone" -> ShortcutDestination.PHONE
            "cast" -> ShortcutDestination.CAST
            else -> ShortcutDestination.TV
        }

internal data class PinnedShortcut(val app: String, val label: String) {
    fun toJson() = json("type" to "app", "app" to app, "label" to label)
}

internal data class ShortcutList(val pins: List<PinnedShortcut>, val custom: List<CustomShortcut>) {
    /** Only the stock browser payload needs a general browser. A fixed Web program installed
     * on Lumo TV has its own ID, even if its badge resembles a website. */
    fun lumoWebsite(id: String, catalogWebPage: Boolean = false): Boolean {
        if (id == CAST_APP_ID || isTvAppId(id)) return false
        val entry = custom.firstOrNull { it.id == id }
        return if (entry == null) catalogWebPage else entry.opens == "tv"
    }

    fun destination(id: String): ShortcutDestination =
        if (id == CAST_APP_ID) ShortcutDestination.CAST else custom.firstOrNull { it.id == id }.destination

    /** [installed] holds the catalog IDs that the TV starts as programs of its own. */
    fun kind(id: String, installed: Set<String>): ShortcutKind =
        when (destination(id)) {
            ShortcutDestination.PHONE -> ShortcutKind.PHONE
            ShortcutDestination.CAST -> ShortcutKind.CAST
            ShortcutDestination.TV ->
                when {
                    custom.any { it.id == id } -> ShortcutKind.WEBSITE
                    id in installed || isTvAppId(id) -> ShortcutKind.INSTALLED
                    else -> ShortcutKind.WEB_APP
                }
        }

    fun phoneUrl(id: String): String? =
        custom
            .firstOrNull { it.id == id && it.opens == "phone" }
            ?.url
            ?.takeIf { webAddressError(it) == null }

    fun openLabel(id: String, label: String) =
        when (destination(id)) {
            ShortcutDestination.PHONE -> guidance(R.string.launch_on_phone, label)
            ShortcutDestination.CAST ->
                guidance(if (id == CAST_APP_ID) R.string.cast_app_action else R.string.cast_name, label)
            ShortcutDestination.TV -> guidance(R.string.launch_on_tv, label)
        }
}

internal data class HomeApp(val id: String, val label: String, val host: String = "")

/**
 * One Home destination: a TV input, or an app when [input] is false. A blank app keeps SmartCast
 * Home. A blank input leaves a restricted TV on its current input.
 */
internal data class HomeTarget(val id: String, val input: Boolean = false)

internal data class HomeChoices(
    val selected: String,
    val apps: List<HomeApp>,
    val roster: DeviceRoster,
    val inputs: List<TvInput> = emptyList(),
) {
    /** A restricted TV offers inputs only. An allowed TV offers them beside its apps. */
    val useInput
        get() = roster.activeTv?.appsAllowed == false

    val choice: HomeTarget?
        get() {
            val tv = roster.activeTv
            if (useInput) return tv?.homeInput?.let { HomeTarget(it, input = true) }
            return tv?.returnInput?.let { HomeTarget(it, input = true) } ?: HomeTarget(selected)
        }

    fun canChoose(target: HomeTarget) =
        when {
            target.input && target.id.isEmpty() -> useInput
            target.input -> inputs.any { it.homeEligible && it.id == target.id }
            useInput -> false
            else -> target.id.isEmpty() || roster.activeTv != null && apps.any { it.id == target.id }
        }
}

internal data class ListedApp(
    val id: String,
    val name: String,
    @param:androidx.annotation.StringRes val category: Int,
    val installed: Boolean = false,
    val webPage: Boolean = false,
)

internal val jellyfinListing =
    ListedApp("local:jellyfin", "Jellyfin", R.string.category_streaming_services)

internal fun tvAppDirectory(apps: List<ListedApp>) =
    (apps.filterNot { it.name.equals(jellyfinListing.name, true) } + jellyfinListing).sortedBy {
        it.name.lowercase()
    }

internal data class CatalogListing(
    val artwork: ArtworkOptions,
    val fetched: Double?,
    val updateFailed: Boolean,
    val apps: List<ListedApp>,
)

internal data class ArtworkOptions(val apps: Boolean = false, val sites: Boolean = false)
