/**
 * Builds the searchable Apps directory from in-memory catalog rows, saved shortcuts and public
 * site suggestions. Pure lookups can run on any thread. No sites are contacted or saved. A broken
 * saved URL cannot hide a working suggestion or expose private URL parameters in search results.
 */
package app.lumoremote

import androidx.annotation.StringRes
import java.net.URI

internal data class CastSite(
    val name: String,
    val address: String,
    @param:StringRes val hint: Int,
    val keywords: String,
) {
    fun draft() = CustomShortcut("", name, address, "cast")
}

// Suggestions are editor templates only. Catalog fetches and artwork requests never use this list.
internal val castSites =
    listOf(
        CastSite("Spelunkr", ArchiveLink.PLAYER + "/", R.string.site_spelunkr, "archive retro channels tv guide"),
        CastSite(
            "Random TV Time", "https://randomtvtime.com/", R.string.site_random_tv,
            "classic movies retro cartoons television channel surfing archive",
        ),
        CastSite("Vidiyo", "https://vidiyo.com/watch", R.string.site_vidiyo, "movies free live tv channels"),
        CastSite("Plex Live TV", "https://watch.plex.tv/live-tv", R.string.site_plex, "free channels streaming"),
        CastSite("CBS News 24/7", "https://www.cbsnews.com/live/", R.string.site_cbs, "live tv headlines national"),
        CastSite(
            "PBS KIDS Live", "https://pbskids.org/videos/watch/live", R.string.site_pbs,
            "tv family shows cartoons children education",
        ),
        CastSite(
            "NASA+ Earth from Space", "https://plus.nasa.gov/video/earth-from-space-in-4k/", R.string.site_nasa_tv,
            "nasa plus video tv orbit station iss",
        ),
        CastSite(
            "NASA Eyes on Earth", "https://eyes.nasa.gov/apps/earth/", R.string.site_nasa_earth,
            "space globe satellite science",
        ),
        CastSite(
            "NASA Eyes on the Solar System", "https://eyes.nasa.gov/apps/solar-system/", R.string.site_solar,
            "space planets orbits science",
        ),
        CastSite(
            "Stellarium", "https://stellarium.com/sky/", R.string.site_stars,
            "night sky stars planetarium space astronomy",
        ),
        CastSite(
            "Earth Wind Map", "https://earth.nullschool.net/", R.string.site_wind,
            "weather globe currents ocean map",
        ),
        CastSite(
            "WebGL Aquarium", "https://webglsamples.org/aquarium/aquarium.html", R.string.site_aquarium,
            "fish reef ambient screensaver wallpaper relaxation",
        ),
        CastSite("Clock Tab", "https://www.clocktab.com/", R.string.site_clock, "time date ambient clock screensaver"),
        CastSite("2048", "https://play2048.co/", R.string.site_tiles, "game games puzzle number tiles"),
    )

internal data class AppMatches(
    val tv: List<ListedApp>,
    val saved: List<CustomShortcut>,
    val suggestions: List<CastSite>,
    val appPicker: Boolean,
)

// A trailing slash on the root and an explicit default port are interchangeable. Keep distinct
// page paths, fragments and queries separate, since they can choose different shows or channels.
private fun pageKey(url: String): String? {
    if (webAddressError(url) != null) return null
    val uri = URI(url)
    val origin = uri.host.lowercase() + if (uri.port == -1 || uri.port == 443) "" else ":${uri.port}"
    return origin + uri.rawPath.ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "") +
        (uri.rawFragment?.let { "#$it" } ?: "")
}

private val suggestedPages = castSites.associateBy { checkNotNull(pageKey(it.address)) }

private val spaces = Regex("""\s+""")

private fun CastSite.searchText() = "chromecast $name $address $keywords".lowercase()

/**
 * Build searchable text once per catalog or shortcut change, including the user's pin labels.
 * [appCast] is false on a phone whose Android version cannot offer Cast an app.
 */
internal class AppSearch(catalog: List<ListedApp>, buttons: ShortcutList, private val appCast: Boolean = true) {
    private val tv: Map<ListedApp, String>
    private val saved: Map<CustomShortcut, String>
    private val suggestions: Map<CastSite, String>
    private val appPicker: String

    init {
        val aliases = buttons.pins.groupBy({ it.app }, { it.label })
        fun labels(id: String) = aliases[id].orEmpty().joinToString(" ")

        appPicker = "chromecast cast an app share mirror installed android screen phone device any apps " +
            labels(CAST_APP_ID).lowercase()
        tv = tvAppDirectory(catalog).associateWith { "${it.name} ${labels(it.id)}".lowercase() }
        val savedPages = mutableSetOf<String>()
        saved = buttons.custom.associateWith { row ->
            val page = if (row.canCast) pageKey(row.url) else null
            if (page != null) savedPages.add(page)
            val type = when (row.opens) {
                "cast" -> suggestedPages[page]?.searchText() ?: "chromecast"
                "phone" -> "phone browser"
                else -> "tv"
            }
            "$type ${row.name} ${safeWebsite(row.url)} ${labels(row.id)}".lowercase()
        }
        suggestions = suggestedPages.filterKeys { it !in savedPages }.values.associateWith { it.searchText() }
    }

    fun results(query: String): AppMatches {
        val words = query.lowercase().split(spaces).filter(String::isNotEmpty)
        fun matches(text: String) = words.all(text::contains)
        val shortcuts = saved.filter { (row, text) ->
            if (words.isEmpty()) row.opens == "cast" else matches(text)
        }.keys.toList()
        // The catalog's Jellyfin row launches the only configured server directly. Do not
        // show it twice when the same named shortcut is already in the results.
        val singleServer = saved.keys.singleOrNull { it.jellyfin }
        val serverShown = singleServer != null && singleServer in shortcuts
        return AppMatches(
            tv.filter { (app, text) -> matches(text) && !(serverShown && app == jellyfinListing) }.keys.toList(),
            shortcuts,
            suggestions.filterValues(::matches).keys.toList(),
            appCast && matches(appPicker),
        )
    }
}
