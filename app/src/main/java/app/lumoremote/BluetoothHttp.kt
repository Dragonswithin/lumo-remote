/**
 * Encodes one SmartCast request and reads exactly one length-delimited HTTP/1.1 response.
 * Only a first pairing sends requests without a key.
 * Runs on the channel worker after the pinned handshake. No redirects, retries, storage
 * or logging. Invalid framing or premature EOF makes this connection unusable.
 */
package app.lumoremote

import java.io.DataInputStream
import java.io.EOFException
import java.io.InputStream
import java.net.ProtocolException
import org.json.JSONObject

internal object BluetoothHttp {
    // The phone service accepts up to 8192 bytes of headers and 4096 bytes of SmartCast JSON.
    private const val HEAD = 8192
    private const val BODY = 4096
    private val statusLine = Regex("HTTP/1\\.1 ([2-5][0-9]{2}) [ -~]*")
    private val fieldName = Regex("[a-zA-Z0-9-]+")

    fun request(peer: Endpoint, method: String, path: String, body: JSONObject?): ByteArray {
        require(method == "GET" && body == null || method == "PUT" && body != null)
        require(path.startsWith('/') && !path.startsWith("//") && path.length <= HEAD)
        require((peer.auth?.length ?: 0) <= HEAD)
        require(path.all { it in '!'..'~' && it != '#' && it != '\\' })
        if (path.isLibraryPath()) require(body?.opt("OP") != "ART")
        val payload = if (body == null) byteArrayOf() else body.toString().toByteArray()
        require(payload.size <= BODY)
        val header = buildString {
            append("$method $path HTTP/1.1\r\nHost: ${if (peer.host == NO_ADDRESS) "lumo" else peer.host}")
            if (peer.port != 443) append(":${peer.port}")
            append("\r\nAccept: application/json\r\n")
            if (peer.auth != null) append("AUTH: ${peer.auth}\r\n")
            if (body != null) append("Content-Type: application/json\r\nContent-Length: ${payload.size}\r\n")
            append("Connection: keep-alive\r\n\r\n")
        }
        require(header.length <= HEAD)
        return header.toByteArray() + payload
    }

    data class Response(val status: Int, val body: ByteArray, val close: Boolean)

    fun response(source: InputStream, path: String = ""): Response {
        val lines = header(source).split("\r\n")
        val status = statusLine.matchEntire(lines.first())?.groupValues?.get(1)?.toInt() ?: invalid()
        var length: Int? = null
        var close = false
        for (line in lines.drop(1)) {
            val name = line.substringBefore(':')
            if (name == line || !fieldName.matches(name)) invalid()
            val value = line.substringAfter(':').trim()
            when (name.lowercase()) {
                "transfer-encoding", "content-encoding" -> invalid()
                "connection" -> if (value.split(',').any { it.trim().equals("close", true) }) close = true
                "content-length" -> {
                    if (length != null || !value.all { it in '0'..'9' }) invalid()
                    val limit = path.libraryReplyLimit(bluetooth = true)
                    length = value.toIntOrNull()?.takeIf { it <= limit } ?: invalid()
                }
            }
        }
        val bytes = ByteArray(length ?: invalid())
        DataInputStream(source).readFully(bytes)
        return Response(status, bytes, close)
    }

    private fun header(source: InputStream): String {
        val header = StringBuilder()
        while (header.length < HEAD) {
            val next = source.read()
            if (next == -1) throw EOFException()
            val c = next.toChar()
            if (c !in ' '..'~' && c != '\t' && c != '\r' && c != '\n') invalid()
            if ((header.lastOrNull() == '\r') != (c == '\n')) invalid()
            header.append(c)
            if (header.endsWith("\r\n\r\n")) return header.substring(0, header.length - 4)
        }
        invalid()
    }

    private fun invalid(): Nothing = throw ProtocolException("Invalid device response.")
}
