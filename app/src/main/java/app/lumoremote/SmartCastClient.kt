/**
 * Sends bounded SmartCast HTTPS requests on the LAN network selected by DeviceNetwork.
 * SmartCastProtocol checks firmware results and computes the leaf certificate fingerprint. The pin
 * is checked in the TLS handshake before credentials are sent. DeviceStore owns the saved pin.
 * Requests block on workers and propagate network, certificate and device errors.
 */
package app.lumoremote

import android.annotation.SuppressLint
import android.net.Network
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

class RemoteException(message: String) : Exception(message)

class SmartCastClient(
    private val host: String,
    private val port: Int,
    pin: String?,
    private val network: Network,
) {
    private val trust = PinningTrustManager(pin)
    private val socketFactory: SSLSocketFactory =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory

    /** Fingerprint of the certificate seen on the most recent handshake, if any. */
    val seenFingerprint: String?
        get() = trust.seen

    fun call(method: String, path: String, auth: String?, payload: JSONObject?): JSONObject {
        // No disconnect(): on Android it closes the socket instead of returning
        // it to the pool. Fully reading and closing the body keeps it reusable;
        // any failure (including a pin mismatch) leaves nothing reusable open.
        val url = URL("https", host, port, path)
        val connection = network.openConnection(url, Proxy.NO_PROXY) as HttpsURLConnection
        connection.instanceFollowRedirects = false
        connection.sslSocketFactory = socketFactory
        connection.hostnameVerifier = PinnedHostnameVerifier
        connection.connectTimeout = TIMEOUT_MS
        connection.readTimeout = TIMEOUT_MS
        connection.requestMethod = method
        connection.setRequestProperty("Accept", "application/json")
        auth?.let { connection.setRequestProperty("AUTH", it) }
        if (payload != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(payload.toString().toByteArray()) }
        }
        val status = connection.responseCode
        if (status != 200) {
            connection.errorStream?.close()
            throw RemoteException("Device returned HTTP $status.")
        }
        val reply =
            JSONObject(
                connection.inputStream.use { stream ->
                    stream
                        .limited(MAX_REPLY_BYTES) {
                            RemoteException("Device reply exceeded expected size.")
                        }
                        .toString(Charsets.UTF_8)
                }
            )
        SmartCastProtocol.requireSuccess(reply.optJSONObject("STATUS")?.optString("RESULT"))
        return reply
    }

    /**
     * Accepts exactly one leaf certificate: the pinned one, or, when no pin is set yet (first
     * contact during pairing), whatever the device presents. The seen fingerprint is recorded
     * either way so pairing can save it.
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
            seen = fingerprint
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
        const val TIMEOUT_MS = 6000
        const val MAX_REPLY_BYTES = 1024 * 1024
    }
}
