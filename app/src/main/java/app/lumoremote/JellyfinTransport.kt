/**
 * Owns Jellyfin's HTTP destination policy and bounded, authenticated requests. DNS and I/O run on
 * workers. It persists nothing and rejects invalid destinations, redirects and unsuccessful
 * replies.
 */
package app.lumoremote

import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.net.URL

internal class JellyfinTransport(
    private val resolve: (String) -> Array<InetAddress> = InetAddress::getAllByName,
    private val open: (URL) -> HttpURLConnection = { url ->
        (if (url.protocol == "http") url.openConnection(Proxy.NO_PROXY) else url.openConnection())
            as HttpURLConnection
    },
) {
    /** Return the actual connection URL so HTTP never performs a second hostname lookup. */
    fun destination(uri: URI): URL {
        requireInput(
            uri.scheme in setOf("http", "https") &&
                !uri.host.isNullOrBlank() &&
                uri.userInfo == null &&
                uri.fragment == null &&
                (uri.port == -1 || uri.port in 1..65535)
        ) {
            Guidance(R.string.issue_jellyfin_address)
        }
        if (uri.scheme == "https") return uri.toURL()

        val host = uri.host.removeSurrounding("[", "]").removeSuffix(".").replace("%25", "%")
        val ipv6 = ':' in host
        val ipv4 = isIpv4(host)
        val message = Guidance(R.string.issue_private_http)
        requireInput(ipv4 || ipv6 || host.endsWith(".local", ignoreCase = true)) { message }
        val addresses = if (ipv4 || ipv6) arrayOf(InetAddress.getByName(host)) else resolve(host)
        requireInput(
            addresses.isNotEmpty() &&
                addresses.all { address ->
                    when (address) {
                        is Inet4Address -> !ipv6 && address.isSiteLocalAddress
                        is Inet6Address ->
                            !ipv4 &&
                                (address.isLinkLocalAddress ||
                                    (address.address[0].toInt() and 0xfe) == 0xfc)
                        else -> false
                    }
                }
        ) {
            message
        }
        val address = addresses.first().hostAddress ?: unavailable(message)
        return URL("http", address, uri.port, uri.toURL().file)
    }

    fun request(base: String, key: String, method: String, path: String): String {
        val uri = URI(base + path)
        val conn = open(destination(uri))
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            conn.requestMethod = method
            if (uri.scheme == "http") conn.setRequestProperty("Host", uri.rawAuthority)
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty(
                "Authorization",
                "MediaBrowser Client=\"lumo-remote\", Token=\"$key\"",
            )
            val code = conn.responseCode
            requireInput(code in 200..299) { guidance(R.string.issue_api_rejected, code) }
            return conn.inputStream.use { it.limited(4 * 1024 * 1024).toString(Charsets.UTF_8) }
        } finally {
            conn.disconnect()
        }
    }
}
