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
        require(
            uri.scheme in setOf("http", "https") &&
                !uri.host.isNullOrBlank() &&
                uri.userInfo == null &&
                uri.fragment == null &&
                (uri.port == -1 || uri.port in 1..65535)
        ) {
            "The Jellyfin address must start with http:// or https://."
        }
        if (uri.scheme == "https") return uri.toURL()

        val host = uri.host.removeSurrounding("[", "]").removeSuffix(".").replace("%25", "%")
        val ipv6 = ':' in host
        val ipv4 =
            host.split('.').let { parts ->
                parts.size == 4 &&
                    parts.all { part ->
                        part.toIntOrNull()?.let { it in 0..255 && it.toString() == part } == true
                    }
            }
        val message =
            "Use HTTPS outside your LAN. HTTP requires a private IP address or a .local hostname."
        require(ipv4 || ipv6 || host.endsWith(".local", ignoreCase = true)) { message }
        val addresses = if (ipv4 || ipv6) arrayOf(InetAddress.getByName(host)) else resolve(host)
        require(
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
        val address = addresses.first().hostAddress ?: error(message)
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
            require(code in 200..299) { "Jellyfin refused the request ($code)." }
            return conn.inputStream.use { it.limited(4 * 1024 * 1024).toString(Charsets.UTF_8) }
        } finally {
            conn.disconnect()
        }
    }
}
