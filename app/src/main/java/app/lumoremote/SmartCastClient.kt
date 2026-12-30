/**
 * Sends bounded SmartCast HTTPS requests on the LAN network selected by DeviceNetwork.
 * SmartCastProtocol checks firmware results. [PinnedTls] checks the certificate pin in the TLS
 * handshake before credentials are sent. DeviceStore owns the saved pin.
 * Keys, desktop batches, pointer events, Player commands, library operations and routed writes stream once.
 * A worker checks its right to send routed writes before writing the body. Requests block on
 * workers and propagate network, certificate and device errors. No credentials are persisted.
 */
package app.lumoremote

import android.net.Network
import java.io.InputStream
import java.net.Proxy
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

class RemoteException(message: String, val result: String? = null) : Exception(message) {
    /** The device does not know this phone's key (any more), so only a new pairing helps. */
    val needsPairing
        get() = result == "REQUIRES_PAIRING" || result == "AUTH_TOKEN_INVALID" || result == "UNAUTHORIZED"

    /** The device lacks this menu or setting, or doesn't offer it right now. */
    val notOffered
        get() = result == "URI_NOT_FOUND" || result == "INVALID_PARAMETER" || result == "BLOCKED"
}

class SmartCastClient(
    private val host: String,
    private val port: Int,
    pin: String?,
    private val network: Network,
) {
    private val tls = PinnedTls(pin)

    /** The single-use pairing client records the certificate from its own handshake. */
    val seenFingerprint: String?
        get() = tls.seenFingerprint

    fun call(
        method: String,
        path: String,
        auth: String?,
        payload: JSONObject?,
        timeoutMs: Int,
    ): JSONObject = call(method, path, auth, payload, timeoutMs, null)

    internal fun call(
        method: String,
        path: String,
        auth: String?,
        payload: JSONObject?,
        timeoutMs: Int,
        attempt: LanAttempt?,
        libraryArt: Boolean = false,
    ): JSONObject {
        // Leave healthy sockets in the network's pool by consuming and closing each response.
        val url = URL("https", host, port, path)
        val connection = network.openConnection(url, Proxy.NO_PROXY) as HttpsURLConnection
        connection.instanceFollowRedirects = false
        connection.sslSocketFactory = tls.socketFactory
        connection.hostnameVerifier = tls.hostnameVerifier
        val pointing = method == "PUT" && path == POINTER_PATH
        val connect = if (attempt == null) timeoutMs else ControlTime.CONNECT
        connection.connectTimeout = if (pointing) minOf(connect, POINTER_INTERVAL_MS) else connect
        connection.readTimeout = if (pointing) minOf(timeoutMs, POINTER_INTERVAL_MS) else timeoutMs
        connection.requestMethod = method
        connection.setRequestProperty("Accept", "application/json")
        auth?.let { connection.setRequestProperty("AUTH", it) }
        attempt?.onTimeout(connection::disconnect)
        if (payload != null) writePayload(connection, path, payload, attempt)
        else if (attempt != null) {
            connect(connection, attempt)
        }
        val status = connection.responseCode
        val stream = if (status < 400) connection.inputStream else connection.errorStream
        return readReply(status, stream, path.libraryReplyLimit(bluetooth = false, art = libraryArt))
    }

    companion object {
        private fun connect(connection: HttpsURLConnection, attempt: LanAttempt) {
            try {
                connection.connect()
                attempt.connected()
            } catch (error: java.io.IOException) {
                connection.disconnect()
                throw error
            }
        }

        internal fun writePayload(
            connection: HttpsURLConnection,
            path: String,
            payload: JSONObject,
            attempt: LanAttempt? = null,
        ) {
            val bytes = payload.toString().toByteArray()
            if (path == LIBRARY_PATH) require(bytes.size <= LIBRARY_REQUEST_BYTES)
            if (path == DESKTOP_PATH) require(bytes.size <= DESKTOP_REQUEST_BYTES)
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            // A second PUT could press a key or advance a track again. Disable the HTTP stack's retry buffer
            // before opening the stream. A failure is final even if the device may have acted.
            if (
                attempt != null || path == KEY_COMMAND || path == LUMO_PLAYER_PATH ||
                path == POINTER_PATH || path == LIBRARY_PATH || path == DESKTOP_PATH
            ) {
                connection.setFixedLengthStreamingMode(bytes.size)
            }
            if (attempt != null) connect(connection, attempt)
            connection.outputStream.use { it.write(bytes) }
        }

        internal fun readReply(status: Int, stream: InputStream?, limit: Int = MAX_REPLY_BYTES): JSONObject {
            val body =
                stream?.use {
                    it.limited(limit) {
                        RemoteException("Device reply exceeded expected size.")
                    }
                }
            val reply =
                body?.let {
                    try {
                        JSONObject(it.toString(Charsets.UTF_8))
                    } catch (_: org.json.JSONException) {
                        null
                    }
                }
            val result = reply?.optJSONObject("STATUS")?.optString("RESULT")
            if (status != 200) {
                // Pairing refusals often include a firmware result alongside HTTP 4xx.
                if (result != "SUCCESS" && result != null && RESULT_CODE.matches(result))
                    SmartCastProtocol.requireSuccess(result)
                throw RemoteException("Device returned HTTP $status.")
            }
            SmartCastProtocol.requireSuccess(result)
            return requireNotNull(reply)
        }

        private val RESULT_CODE = Regex("[A-Z][A-Z0-9_]{0,63}")
        const val TIMEOUT_MS = 6000
        const val MAX_REPLY_BYTES = 1024 * 1024
    }
}
