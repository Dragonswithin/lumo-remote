/**
 * Verifies receiver authentication, freshness and revocation with in-memory test credentials on
 * the JVM worker. No storage or network access. Any accepted forgery fails a JUnit assertion.
 */
package app.lumoremote

import java.security.MessageDigest
import java.security.cert.CertificateException
import java.util.Date
import org.junit.Assert.*
import org.junit.Test

class CastTrustTest {
    @Test
    fun verifiesOneNonceAndTlsBindingAndRejectsReplaysOrSubstitution() {
        val receiver = TestCastIdentity()
        val trust = receiver.trust()
        val challenge = trust.challenge()
        val reply = receiver.reply(challenge)
        trust.verify(reply, receiver.peer)
        trust.verify(receiver.reply(challenge, crl = byteArrayOf()), receiver.peer)
        assertThrows(IllegalArgumentException::class.java) { receiver.trust().verify(reply, receiver.peer) }
        assertThrows(IllegalArgumentException::class.java) { trust.verify(reply, receiver.leaf) }
        val other = TestCastIdentity()
        assertThrows(Exception::class.java) { trust.verify(other.reply(challenge), other.peer) }
        reply.payload[10] = (reply.payload[10].toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java) { trust.verify(reply, receiver.peer) }
    }

    @Test
    fun enforcesValidityAndSignedCastRevocations() {
        val receiver = TestCastIdentity()
        val trust = receiver.trust()
        val challenge = trust.challenge()
        val clean = receiver.revocations(ByteArray(32))
        trust.verify(receiver.reply(challenge, crl = clean), receiver.peer)
        val hash = MessageDigest.getInstance("SHA-256").digest(receiver.leaf.publicKey.encoded)
        val blocked = receiver.reply(challenge, crl = receiver.revocations(hash))
        assertThrows(IllegalArgumentException::class.java) { trust.verify(blocked, receiver.peer) }
        clean[clean.lastIndex] = (clean.last().toInt() xor 1).toByte()
        assertThrows(IllegalArgumentException::class.java) {
            trust.verify(receiver.reply(challenge, crl = clean), receiver.peer)
        }
        assertThrows(CertificateException::class.java) {
            trust.verify(receiver.reply(challenge), receiver.peer, Date(receiver.peer.notAfter.time + 1000))
        }
    }
}
