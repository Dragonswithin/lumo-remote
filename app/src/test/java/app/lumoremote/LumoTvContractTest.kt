/**
 * Checks the open TV's version 1 replies through the phone's setup, menu and command code.
 * A JVM test thread reads a synthetic resource and keeps all state in memory. No device or
 * network is used. Unexpected messages fail the test.
 */
package app.lumoremote

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class LumoTvContractTest {
    private fun fields(value: Any?): Any? =
        when (value) {
            is JSONObject -> value.keys().asSequence().associateWith { fields(value.get(it)) }
            is JSONArray -> value.values().map(::fields)
            else -> value
        }

    private fun JSONObject.matches(body: JSONObject?) = fields(this) == fields(body)

    private val fixture =
        requireNotNull(javaClass.getResourceAsStream("/lumo-tv-v1.json")).bufferedReader().use {
            JSONObject(it.readText())
        }

    private inner class Replies : SetupNetwork by SetupDisplay() {
        private val pin = SmartCastProtocol.sha256Hex("synthetic leaf".toByteArray())
        private val issued = "0".repeat(64)
        private val commands = ArrayDeque(listOf("right", "ok", "volume", "home"))
        var cancellations = 0
        var selected = false
        var unsupported = 0

        override fun deviceName() = "Lumo Remote"

        override fun exchange(
            device: Endpoint,
            method: String,
            path: String,
            body: JSONObject?,
        ): DeviceReply {
            assertEquals(fixture.getInt("port"), device.port)
            assertEquals(if (path == INFO) null else pin, device.pin)
            if (path == INFO || path.startsWith("/pairing/")) assertNull(device.auth)
            else assertTrue(device.auth == issued)
            assertEquals(if (body == null) "GET" else "PUT", method)
            val identity = fixture.getJSONObject("identity")
            val name =
                when (path) {
                    INFO -> "info"
                    "/pairing/start" -> {
                        assertTrue(identity.matches(body))
                        "challenge"
                    }
                    "/pairing/cancel" -> {
                        assertTrue(identity.matches(body))
                        cancellations++
                        "cancel"
                    }
                    "/pairing/pair" -> {
                        val challenge = fixture.getJSONObject("challenge").getJSONObject("ITEM")
                        val expected = identity.copyJson().put("RESPONSE_VALUE", "0123")
                        for (key in listOf("CHALLENGE_TYPE", "PAIRING_REQ_TOKEN")) {
                            expected.put(key, challenge.getInt(key))
                        }
                        assertTrue(expected.matches(body))
                        "paired"
                    }
                    "/state/device/power_mode" -> "power"
                    "/menu_native/dynamic/tv_settings/devices/current_inputs" ->
                        if (selected) "selected" else "initial"
                    "/menu_native/dynamic/tv_settings/devices/current_input" -> {
                        if (body == null) "current"
                        else {
                            assertTrue(fixture.getJSONObject("modify").matches(body))
                            selected = true
                            "success"
                        }
                    }
                    "/key_command/" -> {
                        assertTrue(fixture.getJSONObject(commands.removeFirst()).matches(body))
                        "success"
                    }
                    else -> {
                        // Stock quick start, privacy and TV terms menus are optional.
                        assertTrue(path.startsWith("/menu_native/"))
                        assertEquals("GET", method)
                        unsupported++
                        "unsupported"
                    }
                }
            val json = fixture.getJSONObject(name).copyJson()
            if (name == "paired") json.getJSONObject("ITEM").put("AUTH_TOKEN", issued)
            return DeviceReply(SmartCastClient.readReply(200, json.toString().byteInputStream()), pin)
        }
    }

    @Test
    fun pinCancellationSavedPairNavigationAndConfirmedInputChange() {
        assertEquals(1, fixture.getInt("version"))
        val replies = Replies()
        val file = MemoryFile()
        fun state() = DeviceStore(file, { "contract-phone" }, { null }, {})
        val setup = DeviceSetup(replies, state()) { 10L }
        val prompt = setup.startTv("192.0.2.10", "")
        assertEquals(90_010L, prompt.expiresAt)
        val next = setup.requestNewPin(prompt.session)
        assertEquals(1, replies.cancellations)
        val id = setup.finishTv(next.session, "0123")
        assertTrue(replies.unsupported > 0)
        val saved = PairedDevice.read(state().snapshot().rows("devices").single())
        assertEquals(id, saved.id)
        val remote = saved.connect(replies)
        assertEquals(DevicePower.ON, remote.power())
        val initial = remote.inputs()
        assertEquals("hdmi1", initial.single { it.selected }.id)
        assertEquals(5, initial.count { it.availableOnRemote && it.id.startsWith("hdmi") })
        remote.key("right", "tv")
        remote.key("ok", "tv")
        assertEquals("hdmi2", remote.currentInputs(initial).single { it.selected }.id)
        assertFalse(replies.selected)
        assertTrue(remote.selectInput("hdmi5"))
        assertTrue(replies.selected)
        remote.key("volume-up", "tv")
        remote.key("home", "tv")
    }

    @Test
    fun httpSuccessStillSurfacesBusyAndStaleInput() {
        for ((name, result) in listOf("busy" to "BUSY", "stale" to "INVALID_HASHVAL")) {
            val stream = fixture.getJSONObject(name).toString().byteInputStream()
            val error = assertThrows(RemoteException::class.java) {
                SmartCastClient.readReply(200, stream)
            }
            assertEquals(result, error.result)
        }
    }

    @Test
    fun serviceDataUsesTheLumoUuidAndDynamicLittleEndianChannel() {
        val samples = fixture.rows("advertisements")
        assertEquals(listOf(128, 145, 255), samples.map { it.getInt("psm") })
        for (sample in samples) {
            val ad = sample.getJSONArray("ad")
            val bytes = ByteArray(ad.length()) { ad.getInt(it).toByte() }
            val wire = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(bytes.size - 1, wire.get().toInt())
            assertEquals(0x21, wire.get().toInt())
            val low = wire.long
            assertEquals(UUID.fromString("11ff7c4e-f298-4797-8ef8-142ae9576cd3"), UUID(wire.long, low))
            assertEquals(1, wire.get().toInt())
            assertEquals(sample.getInt("psm"), wire.short.toInt())
            assertFalse(wire.hasRemaining())
        }
    }
}
