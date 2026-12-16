/**
 * Handles an eligible WebView media request on its request worker. Only the original range and
 * bounded, same-file HTTPS redirects are allowed. WebView controls reads and cancellation.
 * No cookies, saved files, retries or independent audio requests. A failed transfer ends this
 * request. Returning an error keeps WebView from making a duplicate request on our behalf.
 */
package app.lumoremote

import android.webkit.WebResourceResponse
import javax.net.ssl.HttpsURLConnection

internal object ArchiveResponse {
    fun open(link: ArchiveLink, live: () -> Boolean, window: (Long) -> MovieWindow?): WebResourceResponse {
        var url = link.url
        try {
            repeat(4) {
                if (!live()) return failed()
                val connection = url.toURL().openConnection() as HttpsURLConnection
                var reading = false
                try {
                    connection.instanceFollowRedirects = false
                    connection.useCaches = false
                    connection.connectTimeout = 6500
                    connection.readTimeout = 9000
                    connection.setRequestProperty("Range", link.range)
                    connection.setRequestProperty("Accept-Encoding", "identity")
                    connection.setRequestProperty("Referer", "${ArchiveLink.PLAYER}/")
                    val status = connection.responseCode
                    if (status in redirects) {
                        val target = connection.getHeaderField("Location") ?: return failed()
                        url = link.redirect(url, target) ?: return failed()
                        return@repeat
                    }
                    val length = connection.contentLengthLong
                    val range = connection.getHeaderField("Content-Range")
                    val size = link.fileSize(status, length, range) ?: return failed()
                    val type = connection.contentType?.substringBefore(';')?.trim()
                    if (!type.equals("video/mp4", true) || !live()) return failed()
                    val headers = mutableMapOf("Content-Length" to length.toString(), "Cache-Control" to "no-store")
                    if (range != null) {
                        headers["Content-Range"] = range
                        headers["Accept-Ranges"] = "bytes"
                    }
                    val stream = MovieInput(
                        connection.inputStream, link.offset, length, window(size), live, connection::disconnect,
                    )
                    val reason = if (status == 206) "Partial Content" else "OK"
                    val result = WebResourceResponse("video/mp4", null, status, reason, headers, stream)
                    reading = true
                    return result
                } finally {
                    if (!reading) connection.disconnect()
                }
            }
        } catch (_: Exception) {
            return failed()
        }
        return failed()
    }

    private val redirects = setOf(301, 302, 303, 307, 308)

    private fun failed() = WebResourceResponse("text/plain", "UTF-8", 502, "Unavailable", emptyMap(), null)
}
