/**
 * Sends bounded Jellyfin requests on workers. Only trusted HTTPS is accepted before opening
 * a connection. Redirects and failed replies are rejected. No secrets are logged or persisted.
 */
package app.lumoremote

import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

internal class JellyfinTransport(
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    private fun destination(uri: URI): URL {
        requireInput(
            uri.scheme == "https" &&
                !uri.host.isNullOrBlank() &&
                uri.userInfo == null &&
                uri.fragment == null &&
                (uri.port == -1 || uri.port in 1..65535)
        ) {
            Guidance(R.string.issue_jellyfin_address)
        }
        return uri.toURL()
    }

    fun request(base: String, key: String, method: String, path: String): String {
        apiAddressError(base)?.let(::invalidInput)
        requireInput(path.startsWith("/") && !path.startsWith("//")) { Guidance(R.string.issue_jellyfin_address) }
        val uri = URI(base + path)
        val conn = open(destination(uri))
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 4000
            conn.readTimeout = 4000
            conn.requestMethod = method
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
