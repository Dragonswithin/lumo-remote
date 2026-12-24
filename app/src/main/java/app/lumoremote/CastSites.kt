/**
 * Lists the public sites suggested for casting. Pure lookups can run on any thread. No site is
 * contacted or saved: choosing one opens an editable draft.
 */
package app.lumoremote

import androidx.annotation.StringRes
import java.net.URI

internal data class CastSite(
    val name: String,
    val address: String,
    @param:StringRes val hint: Int,
) {
    fun draft() = CustomShortcut("", name, address, "cast")
}

// Suggestions are editor templates only. Catalog fetches and artwork requests never use this list.
internal val castSites =
    listOf(
        CastSite("Spelunkr", ArchiveLink.PLAYER + "/", R.string.site_spelunkr),
        CastSite("Random TV Time", "https://randomtvtime.com/", R.string.site_random_tv),
        CastSite("Vidiyo", "https://vidiyo.com/watch", R.string.site_vidiyo),
        CastSite("Plex Live TV", "https://watch.plex.tv/live-tv", R.string.site_plex),
        CastSite("CBS News 24/7", "https://www.cbsnews.com/live/", R.string.site_cbs),
        CastSite("PBS KIDS Live", "https://pbskids.org/videos/watch/live", R.string.site_pbs),
        CastSite(
            "NASA+ Earth from Space", "https://plus.nasa.gov/video/earth-from-space-in-4k/", R.string.site_nasa_tv,
        ),
        CastSite("NASA Eyes on Earth", "https://eyes.nasa.gov/apps/earth/", R.string.site_nasa_earth),
        CastSite("NASA Eyes on the Solar System", "https://eyes.nasa.gov/apps/solar-system/", R.string.site_solar),
        CastSite("Stellarium", "https://stellarium.com/sky/", R.string.site_stars),
        CastSite("Earth Wind Map", "https://earth.nullschool.net/", R.string.site_wind),
        CastSite("WebGL Aquarium", "https://webglsamples.org/aquarium/aquarium.html", R.string.site_aquarium),
        CastSite("Clock Tab", "https://www.clocktab.com/", R.string.site_clock),
        CastSite("2048", "https://play2048.co/", R.string.site_tiles),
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

/** Suggestions without a saved Cast shortcut to the same page. A damaged link hides nothing. */
internal fun ShortcutList.newCastSites(): List<CastSite> {
    val saved = custom.filter { it.canCast }.mapNotNull { pageKey(it.url) }.toSet()
    return suggestedPages.filterKeys { it !in saved }.values.toList()
}
