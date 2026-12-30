/**
 * Checks SmartCast codes, streamed keys and player actions, pairing PINs, bounded responses and fingerprints.
 * These JVM assertions use in-memory streams with no network or persisted state.
 */
package app.lumoremote

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartCastProtocolTest {
    private class Request(private val failWrite: Boolean = false) : HttpsURLConnection(URL("https://fixture/")) {
        val bytes = ByteArrayOutputStream()
        val lengths = mutableListOf<Int>()
        override fun getOutputStream(): ByteArrayOutputStream {
            lengths.add(fixedContentLength)
            if (failWrite) throw IOException()
            return bytes
        }

        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getCipherSuite() = ""
        override fun getLocalCertificates() = null
        override fun getServerCertificates() = null
    }

    @Test
    fun keyBatchesStreamOnceWithTheByteLengthSetBeforeOpeningTheBody() {
        val batch = json("KEYLIST" to "synthetic é")
        val expected = batch.toString().toByteArray()
        val request = Request()
        SmartCastClient.writePayload(request, "/key_command/", batch)
        assertTrue(request.doOutput)
        assertEquals("application/json", request.getRequestProperty("Content-Type"))
        assertEquals(listOf(expected.size), request.lengths)
        assertArrayEquals(expected, request.bytes.toByteArray())
        val lost = Request(failWrite = true)
        assertThrows(IOException::class.java) { SmartCastClient.writePayload(lost, "/key_command/", batch) }
        assertEquals(listOf(expected.size), lost.lengths)
        val player = Request()
        val advance = json("action" to "next", "id" to "1.2.3")
        SmartCastClient.writePayload(player, "/lumo/player", advance)
        assertEquals(listOf(advance.toString().toByteArray().size), player.lengths)
        val pointer = Request()
        val click = PointerBatch(7, 1, listOf(PointerEvent.Down(1), PointerEvent.Up(1))).body()
        SmartCastClient.writePayload(pointer, POINTER_PATH, click)
        assertEquals(listOf(click.toString().toByteArray().size), pointer.lengths)
        val pairing = Request()
        SmartCastClient.writePayload(pairing, "/pairing/start", json())
        assertEquals(listOf(-1), pairing.lengths)
    }

    @Test
    fun theDesktopOwnsItsRetriesAndRejectsAnOversizedWriteBeforeConnecting() {
        val body = desktopBatch(12, 1, DesktopEvent.Text("🎵")).body()
        val lost = Request(failWrite = true)
        assertThrows(IOException::class.java) { SmartCastClient.writePayload(lost, DESKTOP_PATH, body) }
        assertEquals(listOf(body.toString().toByteArray().size), lost.lengths)
        body.put("padding", "é".repeat(512))
        val blocked = Request()
        assertThrows(IllegalArgumentException::class.java) {
            SmartCastClient.writePayload(blocked, DESKTOP_PATH, body)
        }
        assertFalse(blocked.doOutput)
    }

    @Test
    fun libraryWritesHaveAFixedUtf8BoundAndNoRetryAfterLoss() {
        val body = json("OP" to "PLAY", "padding" to "é")
        val remaining = 4096 - body.toString().toByteArray().size
        body.put("padding", "é" + "x".repeat(remaining))
        val lost = Request(failWrite = true)
        assertThrows(IOException::class.java) { SmartCastClient.writePayload(lost, LIBRARY_PATH, body) }
        assertEquals(listOf(4096), lost.lengths)
        body.put("padding", "é" + "x".repeat(remaining + 1))
        val blocked = Request()
        assertThrows(IllegalArgumentException::class.java) {
            SmartCastClient.writePayload(blocked, LIBRARY_PATH, body)
        }
        assertFalse(blocked.doOutput)
        assertTrue(blocked.lengths.isEmpty())
    }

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
    fun aForgottenPhoneIsAskedToPairAgain() {
        for ((result, advice) in listOf(
            "REQUIRES_PAIRING" to R.string.issue_pair_again,
            "AUTH_TOKEN_INVALID" to R.string.issue_pair_again,
            "UNAUTHORIZED" to R.string.issue_pair_again,
            "INVALID_PARAMETER" to R.string.issue_choice_rejected,
            "BUSY" to R.string.issue_device_busy,
            "BLOCKED" to R.string.issue_device_busy,
            "FAILURE" to R.string.issue_device_declined,
        )) {
            val refused =
                assertThrows(RemoteException::class.java) { SmartCastProtocol.requireSuccess(result) }
            assertEquals(result, advice, refused.userMessage().id)
            assertEquals(result, advice == R.string.issue_pair_again, refused.needsPairing)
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
        assertEquals(4 to 3, TvKey.codes("exit"))
        assertEquals(2 to 0, TvKey.codes("seek-forward"))
        assertEquals(2 to 1, TvKey.codes("seek-back"))
        assertThrows(IllegalStateException::class.java) { TvKey.codes("invalid") }
    }

    @Test
    fun exitSendsOneNativeNavigationPressOnlyToATv() {
        val endpoint = Endpoint("fixture", SmartCastProtocol.TV_PORT)
        var requests = 0
        val transport = DeviceTransport { peer, method, path, body ->
            requests++
            assertEquals(endpoint, peer)
            assertEquals("PUT", method)
            assertEquals("/key_command/", path)
            val keys = checkNotNull(body).getJSONArray("KEYLIST")
            assertEquals(1, keys.length())
            val key = keys.getJSONObject(0)
            assertEquals("KEYPRESS", key.getString("ACTION"))
            assertEquals(4, key.getInt("CODESET"))
            assertEquals(3, key.getInt("CODE"))
            DeviceReply(json(), "fixture")
        }
        val device = Device(transport, endpoint)
        assertFalse("exit" in groupKeys)
        assertThrows(IllegalArgumentException::class.java) { device.key("exit", "soundbar") }
        assertEquals(0, requests)
        device.key("exit", "tv")
        assertEquals(1, requests)
    }
}
