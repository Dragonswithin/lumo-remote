/**
 * Recognizes an anonymous public MP4 range already requested by the cast player. These checks
 * run on WebView's request workers without I/O or persistence. Ineligible requests stay in WebView.
 * Only HTTPS redirects serving the same Archive file and matching byte ranges can supply data.
 */
package app.lumoremote

import java.net.URI
import java.net.URISyntaxException

internal class ArchiveLink private constructor(
    val url: URI,
    val range: String,
    val offset: Long,
) {
    fun redirect(from: URI, location: String): URI? {
        if (location.length !in 1..2048) return null
        val next = try {
            from.resolve(location)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (!publicAddress(next)) return null
        val host = next.host.lowercase()
        if (host == HOST && next.path == url.path) return next
        val file = url.path.removePrefix("/download/")
        return next.takeIf { host.endsWith(".$HOST") && next.path.endsWith("/items/$file") }
    }

    fun fileSize(status: Int, length: Long, contentRange: String?): Long? {
        if (length !in 1..MAX_SIZE) return null
        if (status == 200 && offset == 0L && contentRange == null) return length
        if (status != 206) return null
        val fields = responseRange.matchEntire(contentRange.orEmpty())?.groupValues ?: return null
        val last = fields[2].toLong()
        val total = fields[3].toLong()
        if (fields[1].toLong() != offset || last - offset + 1 != length || last >= total) return null
        return total.takeIf { it <= MAX_SIZE }
    }

    companion object {
        const val PLAYER = "https://spelunkr.tv"
        private const val HOST = "archive.org"
        private const val MAX_SIZE = 16L * 1024 * 1024 * 1024
        private val requestRange = Regex("bytes=([0-9]{1,12})-")
        private val responseRange = Regex("bytes ([0-9]{1,12})-([0-9]{1,12})/([0-9]{1,12})")
        private val identifier = Regex("[a-zA-Z0-9._-]{1,160}")
        private val excluded = setOf("authorization", "cookie", "origin", "proxy-authorization")

        fun parse(method: String, address: String, headers: Map<String, String>): ArchiveLink? {
            if (method != "GET" || address.length !in 30..2048) return null
            val url = try {
                URI(address)
            } catch (_: URISyntaxException) {
                return null
            }
            if (!publicAddress(url) || !url.host.equals(HOST, true)) return null
            // Spelunkr can encode an entire nested filename, including its slashes. Keep the
            // original request intact and require a literal download route and item identifier.
            if (!url.rawPath.startsWith("/download/") || !url.path.endsWith(".mp4", true)) return null
            val file = url.rawPath.removePrefix("/download/")
            if ('/' !in file || !identifier.matches(file.substringBefore('/'))) return null
            val fields = headers.mapKeys { it.key.lowercase() }
            if (fields["referer"] != "$PLAYER/" || fields.keys.any { it in excluded }) return null
            val range = fields["range"] ?: return null
            val offset = requestRange.matchEntire(range)?.groupValues?.get(1)?.toLong() ?: return null
            if (offset >= MAX_SIZE) return null
            return ArchiveLink(url, range, offset)
        }

        private fun publicAddress(url: URI): Boolean {
            if (url.scheme != "https" || url.host == null || url.port !in listOf(-1, 443)) return false
            if (url.rawUserInfo != null || url.rawQuery != null || url.rawFragment != null) return false
            // Validate every decoded component, including separators encoded within a filename.
            if ('\\' in url.path || url.path.any { it.isISOControl() }) return false
            return url.path.split('/').drop(1).none { it.isEmpty() || it == "." || it == ".." }
        }
    }
}
