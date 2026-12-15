/**
 * Authenticates a Cast receiver before any application traffic. A worker reads only bundled
 * public trust anchors and verifies the signed binding between a fresh nonce and this TLS
 * session's ephemeral certificate. Nothing is persisted. Invalid or audio-only chains fail closed.
 */
package app.lumoremote

import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertPathValidator
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.PKIXCertPathValidatorResult
import java.security.cert.PKIXParameters
import java.security.cert.TrustAnchor
import java.security.cert.X509Certificate
import java.util.Date

internal class CastTrust(roots: InputStream, revocation: InputStream) {
    private val factory = CertificateFactory.getInstance("X.509")
    private val anchors = anchors(roots)
    private val revocationAnchors = anchors(revocation)
    private val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }

    fun challenge() = CastMessage(
        PLATFORM_SENDER,
        PLATFORM_RECEIVER,
        "tp.deviceauth",
        castProto {
            bytes(1, castProto {
                bytes(2, nonce)
                number(3, 1) // SHA-256
            })
        },
        binary = true,
    )

    fun verify(reply: CastMessage, peer: X509Certificate, now: Date = Date()) {
        checkCastLifetime(peer, now)
        require(reply.source == PLATFORM_RECEIVER && reply.destination == PLATFORM_SENDER)
        require(reply.binary && reply.namespace == "tp.deviceauth")
        val message = CastFields(reply.payload)
        require(message.all(1).isEmpty() && message.all(3).isEmpty())
        val response = CastFields(message.bytes(2))
        require(response.number(4, 1) == 1L && response.number(6) == 1L)
        require(MessageDigest.isEqual(nonce, response.bytes(5)))

        val intermediates = response.all(3)
        require(intermediates.size <= 5)
        val leaf = certificate(response.bytes(2))
        val chain = validate(listOf(leaf) + intermediates.map(::certificate), anchors, now)
        require(chain.none { it.audioOnly() })
        verifySignature(leaf, response.bytes(1), nonce + peer.encoded)
        // The Cast protocol makes a signed revocation bundle optional. Check any supplied list
        // against the separate revocation authority without contacting an external CA.
        val bundles = response.all(7)
        // Open Screen also represents an absent optional bundle as a zero-length bytes field.
        require(bundles.size <= 1)
        bundles.firstOrNull()?.takeIf { it.isNotEmpty() }?.let { checkRevocations(it, chain, now) }
    }

    private fun anchors(stream: InputStream) =
        factory.generateCertificates(stream).map { TrustAnchor(it as X509Certificate, null) }.toSet()

    private fun certificate(bytes: ByteArray) =
        bytes.inputStream().use {
            val cert = factory.generateCertificate(it) as X509Certificate
            require(it.available() == 0)
            cert
        }

    private fun validate(
        certificates: List<X509Certificate>,
        trusted: Set<TrustAnchor>,
        now: Date,
    ): List<X509Certificate> {
        val chain = certificates.dropLastWhile { candidate -> trusted.any { it.trustedCert == candidate } }
        require(chain.isNotEmpty() && chain.first().basicConstraints < 0)
        require(chain.first().keyUsage?.firstOrNull() != false)
        val parameters = PKIXParameters(trusted).apply {
            // Cast sends its own signed revocations in the device-auth response.
            isRevocationEnabled = false
            date = now
        }
        val path = factory.generateCertPath(chain)
        val validator = CertPathValidator.getInstance("PKIX")
        val result = validator.validate(path, parameters) as PKIXCertPathValidatorResult
        val root = result.trustAnchor.trustedCert
        root.checkValidity(now)
        return chain + root
    }

    private fun verifySignature(leaf: X509Certificate, signature: ByteArray, data: ByteArray) {
        val verifier = Signature.getInstance("SHA256withRSA")
        verifier.initVerify(leaf)
        verifier.update(data)
        require(verifier.verify(signature))
    }

    private fun checkRevocations(bytes: ByteArray, chain: List<X509Certificate>, now: Date) {
        val lists = CastFields(bytes).all(1)
        require(lists.size in 1..8)
        val list = lists.map(::CastFields).first { CastFields(it.bytes(1)).number(1, 0) == 0L }
        val signer = certificate(list.bytes(2))
        validate(listOf(signer), revocationAnchors, now)
        verifySignature(signer, list.bytes(3), list.bytes(1))
        val signed = CastFields(list.bytes(1))
        require(now.time / 1000 in signed.number(2)..signed.number(3))
        val digest = MessageDigest.getInstance("SHA-256")
        val hashes = chain.map { digest.digest(it.publicKey.encoded) }
        require(signed.all(4).none { blocked -> hashes.any { blocked.contentEquals(it) } })
        for (bytesRange in signed.all(5)) {
            val range = CastFields(bytesRange)
            val issuer = range.bytes(1)
            val first = range.number(2).toULong()
            val last = range.number(3).toULong()
            require(first <= last)
            for (i in 1 until chain.size) {
                val serial = chain[i - 1].serialNumber
                if (issuer.contentEquals(hashes[i]) && serial.signum() > 0 && serial.bitLength() <= 64) {
                    require(serial.toLong().toULong() !in first..last)
                }
            }
        }
    }

    private fun X509Certificate.audioOnly(): Boolean {
        val policies = getExtensionValue("2.5.29.32") ?: return false
        // DER form of the Cast audio-only policy OID 1.3.6.1.4.1.11129.2.5.2.
        val audio = byteArrayOf(6, 10, 43, 6, 1, 4, 1, 0xd6.toByte(), 0x79, 2, 5, 2)
        return (0..policies.size - audio.size).any { i ->
            audio.indices.all { policies[i + it] == audio[it] }
        }
    }
}

internal fun checkCastLifetime(peer: X509Certificate, now: Date) {
    peer.checkValidity(now)
    if (peer.notAfter.time - now.time > 4 * 86_400_000L) throw CertificateException()
}
