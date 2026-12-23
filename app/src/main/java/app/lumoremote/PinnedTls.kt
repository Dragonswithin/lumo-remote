/**
 * TLS settings for one LAN device that is identified by its certificate, not by a name: a socket
 * factory that accepts exactly the pinned leaf certificate, and a hostname check that defers to
 * that pin. With no pin yet, during a first contact for pairing, it accepts what the device
 * presents and records its fingerprint for the caller to save. SmartCastClient and SamsungClient
 * both connect through it. Nothing is persisted here. A changed certificate fails the handshake.
 */
package app.lumoremote

import android.annotation.SuppressLint
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager

internal class PinnedTls(pin: String?) {
    private val trust = PinningTrustManager(pin)

    val socketFactory: SSLSocketFactory =
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory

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
