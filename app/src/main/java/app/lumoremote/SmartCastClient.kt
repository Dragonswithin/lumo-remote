/**
 * Sends bounded SmartCast HTTPS requests on the LAN network selected by DeviceNetwork.
 * SmartCastProtocol checks firmware results and computes the leaf certificate fingerprint. The pin
 * is checked in the TLS handshake before credentials are sent. DeviceStore owns the saved pin.
 * Key batches stream once so a lost reply cannot trigger a buffered replay. Requests block on
 * workers and propagate network, certificate and device errors. No credentials are persisted.
 */
package app.lumoremote

import android.annotation.SuppressLint
import android.net.Network
import java.io.InputStream
import java.net.Proxy
import java.net.URL
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager
import org.json.JSONObject

class RemoteException(message: String, val result: String? = null) : Exception(message)

class SmartCastClient(
    private val host: String,
    private val port: Int,
    pin: String?,
    private val network: Network,
) {
    private val trust = PinningTrustManager(pin)
    private val socketFactory: SSLSocketFactory =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory

    /** The single-use pairing client records the certificate from its own handshake. */
    val seenFingerprint: String?
        get() = trust.seen

    fun call(
        method: String,
        path: String,
        auth: String?,
        payload: JSONObject?,
        timeoutMs: Int,
    ): JSONObject {
        // Leave healthy sockets in the network's pool by consuming and closing each response.
        val url = URL("https", host, port, path)
        val connection = network.openConnection(url, Proxy.NO_PROXY) as HttpsURLConnection
        connection.instanceFollowRedirects = false
        connection.sslSocketFactory = socketFactory
        connection.hostnameVerifier = PinnedHostnameVerifier
        connection.connectTimeout = timeoutMs
        connection.readTimeout = timeoutMs
        connection.requestMethod = method
        connection.setRequestProperty("Accept", "application/json")
        auth?.let { connection.setRequestProperty("AUTH", it) }
        if (payload != null) writePayload(connection, path, payload)
        val status = connection.responseCode
        val stream = if (status < 400) connection.inputStream else connection.errorStream
        return readReply(status, stream)
    }

    /**
     * Accepts exactly one leaf certificate: the pinned one, or, when no pin is set yet (first
     * contact during pairing), whatever the device presents. Only a first-contact client records
     * the observed fingerprint for the pairing session.
     */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private class PinningTrustManager(private val pin: String?) : X509TrustManager {
        @Volatile
        var seen: String? = null
            private set

        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            val leaf =
                chain.firstOrNull() ?: throw CertificateException("Device sent no certificate.")
            val fingerprint = SmartCastProtocol.sha256Hex(leaf.encoded)
            if (pin == null) seen = fingerprint
            if (
                pin != null && !MessageDigest.isEqual(fingerprint.toByteArray(), pin.toByteArray())
            ) {
                throw CertificateException("Device certificate differs from the saved pin.")
            }
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
            throw CertificateException("Client certificates are not used.")

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    /** The certificate pin, not the hostname, identifies the device. */
    @SuppressLint("BadHostnameVerifier")
    private object PinnedHostnameVerifier : javax.net.ssl.HostnameVerifier {
        override fun verify(hostname: String?, session: javax.net.ssl.SSLSession?) = true
    }

    companion object {
        internal fun writePayload(connection: HttpsURLConnection, path: String, payload: JSONObject) {
            val bytes = payload.toString().toByteArray()
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            // A second PUT would press the same keys again. Disable the HTTP stack's retry buffer
            // before opening the stream. A failure is final even if the device may have acted.
            if (path == KEY_COMMAND) connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
        }

        internal fun readReply(status: Int, stream: InputStream?): JSONObject {
            val body =
                stream?.use {
                    it.limited(MAX_REPLY_BYTES) {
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
