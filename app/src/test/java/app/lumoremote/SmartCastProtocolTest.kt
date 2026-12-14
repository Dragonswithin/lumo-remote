/**
 * Checks SmartCast wire codes, pairing PINs, bounded HTTP responses and certificate fingerprints.
 * These JVM assertions use in-memory streams with no network or persisted state.
 */
package app.lumoremote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartCastProtocolTest {
    @Test
    fun pinMustBeFourAsciiDigits() {
        assertTrue(SmartCastProtocol.isValidPin("0429"))
        assertFalse(SmartCastProtocol.isValidPin("429"))
        assertFalse(SmartCastProtocol.isValidPin("04290"))
        assertFalse(SmartCastProtocol.isValidPin("04a9"))
        assertFalse(SmartCastProtocol.isValidPin("٠٤٢٩")) // Arabic-Indic digits are not ASCII.
    }

    @Test
    fun onlySuccessIsAccepted() {
        SmartCastProtocol.requireSuccess("SUCCESS")
        val blocked =
            assertThrows(RemoteException::class.java) {
                SmartCastProtocol.requireSuccess("BLOCKED")
            }
        assertEquals("Device returned BLOCKED.", blocked.message)
        val missing =
            assertThrows(RemoteException::class.java) { SmartCastProtocol.requireSuccess(null) }
        assertEquals("Device returned an unknown result.", missing.message)
    }

    @Test
    fun pairingRefusalsOnHttpErrorsKeepTheFirmwareResult() {
        fun response(result: String) = """{"STATUS":{"RESULT":"$result"}}""".byteInputStream()
        for (status in listOf(200, 403)) {
            val refused =
                assertThrows(RemoteException::class.java) {
                    SmartCastClient.readReply(status, response("BLOCKED"))
                }
            assertEquals("BLOCKED", refused.result)
        }
        for (stream in listOf(null, "Bad gateway".byteInputStream(), response("SUCCESS"))) {
            val refused =
                assertThrows(RemoteException::class.java) { SmartCastClient.readReply(502, stream) }
            assertEquals("Device returned HTTP 502.", refused.message)
        }
        assertThrows(RemoteException::class.java) { SmartCastClient.readReply(200, null) }
        assertThrows(RemoteException::class.java) {
            SmartCastClient.readReply(
                403,
                ByteArray(SmartCastClient.MAX_REPLY_BYTES + 1).inputStream(),
            )
        }
    }

    @Test
    fun fingerprintIsLowercaseHexSha256() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            SmartCastProtocol.sha256Hex("abc".toByteArray()),
        )
    }

    @Test
    fun keyCodesMatchSmartCastVolumePowerAndNavigationCommands() {
        assertEquals(5 to 1, TvKey.VOLUME_UP.codeset to TvKey.VOLUME_UP.code)
        assertEquals(5 to 0, TvKey.VOLUME_DOWN.codeset to TvKey.VOLUME_DOWN.code)
        assertEquals(5 to 4, TvKey.MUTE.codeset to TvKey.MUTE.code)
        assertEquals(11 to 0, TvKey.POWER_OFF.codeset to TvKey.POWER_OFF.code)
        assertEquals(11 to 1, TvKey.POWER_ON.codeset to TvKey.POWER_ON.code)
        assertEquals(3 to 2, TvKey.OK.codeset to TvKey.OK.code)
        assertEquals(3 to 7, TvKey.codes("right"))
        assertEquals(2 to 0, TvKey.codes("seek-forward"))
        assertEquals(2 to 1, TvKey.codes("seek-back"))
        assertThrows(IllegalStateException::class.java) { TvKey.codes("invalid") }
    }
}
