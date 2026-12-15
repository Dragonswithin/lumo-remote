/**
 * Issues short-lived, synthetic receiver credentials on a JVM or instrumentation test worker.
 * The test keys and certificates exist in memory only. No real device or keystore is accessed.
 * Malformed certificates or unavailable crypto fail the test.
 */
package app.lumoremote

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

internal class TestCastIdentity {
    private val generator = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
    private val authority = generator.generateKeyPair()
    private val signing = generator.generateKeyPair()
    val root = issue("Test root", authority, true)
    val leaf = issue("Test receiver", signing, false)
    val tls = generator.generateKeyPair()
    val peer = issue("Test TLS", tls, false)

    fun trust() = CastTrust(root.encoded.inputStream(), root.encoded.inputStream())

    fun reply(challenge: CastMessage, certificate: X509Certificate = peer, crl: ByteArray? = null): CastMessage {
        val nonce = CastFields(CastFields(challenge.payload).bytes(1)).bytes(2)
        val body = castProto {
            bytes(1, sign(signing, nonce + certificate.encoded))
            bytes(2, leaf.encoded)
            bytes(5, nonce)
            number(6, 1)
            if (crl != null) bytes(7, crl)
        }
        return CastMessage(PLATFORM_RECEIVER, PLATFORM_SENDER, "tp.deviceauth", castProto { bytes(2, body) }, true)
    }

    fun revocations(hash: ByteArray): ByteArray {
        val now = Instant.now().epochSecond.toInt()
        val body = castProto {
            number(2, now - 3600)
            number(3, now + 3600)
            bytes(4, hash)
        }
        val record = castProto {
            bytes(1, body)
            bytes(2, leaf.encoded)
            bytes(3, sign(signing, body))
        }
        return castProto { bytes(1, record) }
    }

    // Minimal DER fixture so neither test suite needs a private key file or third-party provider.
    private fun issue(subject: String, keys: KeyPair, ca: Boolean): X509Certificate {
        val algorithm = "300d06092a864886f70d01010b0500".hexToByteArray()
        val now = Instant.now()
        val constraints = if (ca) "30030101ff" else "3000"
        val extension = sequence("0603551d130101ff".hexToByteArray(), der(4, constraints.hexToByteArray()))
        val info = sequence(
            der(0xa0, der(2, byteArrayOf(2))),
            der(2, byteArrayOf(if (ca) 1 else if (keys === signing) 2 else 3)),
            algorithm,
            name("Test root"),
            sequence(time(now.minusSeconds(3600)), time(now.plusSeconds(86400))),
            name(subject),
            keys.public.encoded,
            der(0xa3, sequence(extension)),
        )
        val bytes = sequence(info, algorithm, der(3, byteArrayOf(0) + sign(authority, info)))
        return CertificateFactory.getInstance("X.509").generateCertificate(bytes.inputStream()) as X509Certificate
    }

    private fun sign(keys: KeyPair, bytes: ByteArray) = Signature.getInstance("SHA256withRSA").run {
        initSign(keys.private)
        update(bytes)
        sign()
    }

    private fun name(value: String) =
        sequence(der(0x31, sequence("0603550403".hexToByteArray(), der(12, value.toByteArray()))))

    private fun time(value: Instant): ByteArray {
        val text = DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'").withZone(ZoneOffset.UTC).format(value)
        return der(23, text.toByteArray())
    }

    private fun sequence(vararg parts: ByteArray) = der(0x30, parts.reduce { a, b -> a + b })

    private fun der(type: Int, content: ByteArray): ByteArray {
        val length = content.size
        val prefix = when {
            length < 128 -> byteArrayOf(length.toByte())
            length < 256 -> byteArrayOf(0x81.toByte(), length.toByte())
            else -> byteArrayOf(0x82.toByte(), (length shr 8).toByte(), length.toByte())
        }
        return byteArrayOf(type.toByte()) + prefix + content
    }
}
