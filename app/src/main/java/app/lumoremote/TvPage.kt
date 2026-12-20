/**
 * Describes a saved TV page without any server credentials. Validates the initial address and
 * subsequent document navigations in memory on any thread. Invalid shortcuts fail with a fixed
 * message. Malformed or cross-origin destinations are rejected. Nothing is saved.
 */
package app.lumoremote

import java.net.URI
import java.net.URISyntaxException

/** For a validated HTTPS URI, default port and host case do not change the origin. */
internal fun URI.httpsOrigin(): String {
    val suffix = if (port == -1 || port == 443) "" else ":$port"
    return "https://${host.lowercase()}$suffix"
}

internal class TvPage private constructor(val name: String, val address: String) {
    private val origin = URI(address)
    val site: String = origin.rawAuthority
    val webOrigin: String = origin.httpsOrigin()

    fun allowsNavigation(url: String): Boolean {
        val next =
            try {
                URI(url)
            } catch (_: URISyntaxException) {
                return false
            }
        return next.scheme.equals("https", ignoreCase = true) && next.rawUserInfo == null &&
            next.host != null && !next.rawAuthority.endsWith(':') && next.httpsOrigin() == webOrigin
    }

    companion object {
        fun from(shortcuts: ShortcutList, id: String): TvPage {
            val row = shortcuts.custom.singleOrNull { it.id == id }
            requireInput(id.isNotEmpty() && row != null && row.canCast) {
                Guidance(R.string.cast_invalid)
            }
            return TvPage(row.name, row.url)
        }
    }
}
