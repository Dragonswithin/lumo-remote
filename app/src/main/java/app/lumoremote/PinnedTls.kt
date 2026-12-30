/**
 * TLS settings for one device identified by its certificate, with a socket
 * factory that accepts exactly the pinned leaf certificate, and a hostname check that defers to
 * that pin. With no pin yet, during a first contact for pairing, it accepts what the device
 * presents and records its fingerprint for the caller to save. SmartCastClient and SamsungClient
 * both connect through it. Bluetooth requires an existing pin and uses a transport-independent
 * engine. Handshakes run on workers. Nothing is persisted here. A changed certificate fails the handshake.
 */
package app.lumoremote

import android.annotation.SuppressLint
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

internal class PinnedTls(private val pin: String?) {
    private val trust = PinningTrustManager(pin)
    private val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }

    val socketFactory: SSLSocketFactory = context.socketFactory

    /** No resolver, host, port or TCP socket is involved in the stream handshake. */
    fun streamEngine(): SSLEngine {
        require(pin != null && Regex("[a-f0-9]{64}").matches(pin))
        return context.createSSLEngine().apply {
            useClientMode = true
            enabledProtocols = supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
        }
    }

    val hostnameVerifier: HostnameVerifier = PinnedHostnameVerifier

    /** The certificate seen by a first-contact handshake, or null when a pin was given. */
    val seenFingerprint: String?
        get() = trust.seen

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
    private object PinnedHostnameVerifier : HostnameVerifier {
        override fun verify(hostname: String?, session: SSLSession?) = true
    }
}
