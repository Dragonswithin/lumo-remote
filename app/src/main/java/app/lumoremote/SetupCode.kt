/**
 * The 60 bytes a Lumo TV shows as a QR code for a first pairing over Bluetooth, and the values
 * calculated from its one-time secret. docs/bluetooth-setup.md defines the layout, the proof and
 * the number. Pure functions on any thread. The secret stays in memory until the attempt ends. It
 * is never saved, logged or sent, and toString hides everything.
 */
package app.lumoremote

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal const val SETUP_EXPORT_LABEL = "EXPERIMENTAL lumo setup 1"
internal const val SETUP_EXPORT_BYTES = 32

internal class SetupCode(val address: BluetoothAddress, val pin: String, private val secret: ByteArray) {
    /** Shows the TV that this phone read the code. [bound] ties it to one connection. */
    fun proof(bound: ByteArray): String =
        mac("lumo setup proof 1", bound).joinToString("") { "%02x".format(it.toInt() and 255) }

    /** Both screens show these four digits so the viewer can tell phones apart. */
    fun number(bound: ByteArray): String {
        val first = ByteBuffer.wrap(mac("lumo setup number 1", bound)).int.toLong() and 0xffffffffL
        return (first % 10_000).toString().padStart(4, '0')
    }

    private fun mac(purpose: String, bound: ByteArray) =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(secret, "HmacSHA256"))
            update(purpose.toByteArray())
            doFinal(bound)
        }

    override fun toString() = "SetupCode(redacted)"

    companion object {
        /** The exported bytes belong to one TLS connection, so a copied proof fails on any other. */
        fun bind(exported: ByteArray, phoneId: String, phoneName: String): ByteArray {
            require(exported.size == SETUP_EXPORT_BYTES)
            return ByteArrayOutputStream().apply {
                write(0)
                write(exported)
                for (text in listOf(phoneId, phoneName)) {
                    val bytes = text.toByteArray()
                    require(bytes.size in 1..0xffff)
                    write(bytes.size shr 8)
                    write(bytes.size and 255)
                    write(bytes)
                }
            }.toByteArray()
        }
    }
}

/** What the camera found. Only [Lumo] can start a connection. */
internal sealed interface ScannedCode {
    data object Other : ScannedCode

    /** A Lumo TV code from a later version of the contract. */
    data object Newer : ScannedCode

    class Lumo(val code: SetupCode) : ScannedCode

    companion object {
        private val mark = "LUMO".toByteArray()
        private const val SIZE = 60

        /** [bytes] is null for a code without exactly one byte-mode segment. */
        fun read(bytes: ByteArray?): ScannedCode {
            if (bytes == null || bytes.size <= mark.size || !bytes.copyOf(mark.size).contentEquals(mark)) return Other
            if (bytes[4].toInt() != 1) return Newer
            if (bytes.size != SIZE) return Other
            val written = bytes.copyOfRange(6, 12).joinToString(":") { "%02X".format(it.toInt() and 255) }
            val address = BluetoothAddress.of(written, bytes[5].toInt() and 255) ?: return Other
            val pin = bytes.copyOfRange(28, SIZE).joinToString("") { "%02x".format(it.toInt() and 255) }
            return Lumo(SetupCode(address, pin, bytes.copyOfRange(12, 28)))
        }
    }
}
