/**
 * Exercises pairing, private state, linked volume and simultaneous commands against in-memory
 * devices. Test threads are bounded and shut down after use. No network or Android storage is used.
 */
package app.lumoremote

import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

internal class MemoryFile : SavedFile {
    private var bytes: ByteArray? = null
    var fail = false

    override fun read() = bytes?.copyOf() ?: throw FileNotFoundException()

    override fun replace(bytes: ByteArray) {
        if (fail) throw IOException("Write failed")
        this.bytes = bytes.copyOf()
    }
}

class PortParityTest {
    private val file = MemoryFile()

    private fun store(previous: () -> JSONObject? = { null }) =
        DeviceStore(file, { "phone" }, previous, {})

    private class Display : SetupNetwork {
        var pin = "fixture-cert"
        var authenticate = true
        var writes = 0
        var viewing = "On"
        val paths = mutableListOf<String>()

        override fun deviceName() = "Test phone"

        override fun discover(type: String) = emptyList<DiscoveredDevice>()

        override fun lanAddress(input: String) = input

        override fun wifiGateway() = ""

        override fun exchange(
            device: Endpoint,
            method: String,
            path: String,
            body: JSONObject?,
        ): DeviceReply {
            paths.add(path)
            if (path != INFO) assertEquals(pin, device.pin)
            fun listing(vararg items: JSONObject) = json("ITEMS" to JSONArray(items.toList()))
            val r =
                when (path) {
                    INFO ->
                        listing(
                            json(
                                "VALUE" to
                                    json(
                                        "SETTINGS_ROOT" to "tv_settings",
                                        "MODEL_NAME" to "Display",
                                        "SERIAL_NUMBER" to "fixture",
                                    )
                            )
                        )
                    "/pairing/start" ->
                        json("ITEM" to json("CHALLENGE_TYPE" to 1, "PAIRING_REQ_TOKEN" to 7))
                    "/pairing/pair" -> {
                        if (body!!.string("RESPONSE_VALUE") != "0123")
                            throw RemoteException("Wrong PIN")
                        json("ITEM" to json("AUTH_TOKEN" to "fixture-token"))
                    }
                    INPUT + "s" -> {
                        assertEquals("fixture-token", device.auth)
                        if (!authenticate) throw RemoteException("Unauthorized")
                        listing(json("VALUE" to JSONArray()))
                    }
                    "/state/device/power_mode" ->
                        listing(json("CNAME" to "power_mode", "VALUE" to 1))
                    else -> {
                        if ("advertising" in path) listing()
                        else {
                            if (method == "PUT") {
                                writes++
                                viewing = body!!.getString("VALUE")
                            }
                            listing(
                                json(
                                    "CNAME" to "smart_interactivity",
                                    "TYPE" to "T_LIST_V1",
                                    "HASHVAL" to 4,
                                    "VALUE" to viewing,
                                    "ELEMENTS" to JSONArray(listOf("Off", "On")),
                                )
                            )
                        }
                    }
                }
            return DeviceReply(r, pin)
        }
    }

    @Test
    fun pinAndAuthenticatedReadAreRequiredAndRetryIsIdempotent() {
        val store = store()
        val tv = Display()
        val setup = DeviceSetup(tv, store) { 1000 }
        val start = setup.startTv("192.0.2.8", "")
        val token = start.session
        assertThrows(IllegalStateException::class.java) { setup.finishTv(token, "0000") }
        tv.authenticate = false
        assertThrows(RemoteException::class.java) { setup.finishTv(token, "0123") }
        assertTrue(store.snapshot().rows("devices").isEmpty())
        tv.authenticate = true
        val saved = setup.finishTv(token, "0123")
        assertEquals(saved, setup.finishTv(token, "0123"))
        assertEquals("Off", tv.viewing)
        tv.viewing = "On"
        val moved = setup.startTv("192.0.2.9", "")
        assertEquals(saved, setup.finishTv(moved.session, "0123"))
        assertEquals("On", tv.viewing)
        assertEquals(1, tv.writes)
        assertEquals("192.0.2.9", store.snapshot().rows("devices").single().string("host"))
    }

    @Test
    fun expiredOrCancelledPinCannotSaveOrCancelAnotherPairing() {
        val store = store()
        val tv = Display()
        var time = 1000L
        val setup = DeviceSetup(tv, store) { time }
        val host = "192.0.2.8"
        val first = setup.startTv(host, "")
        assertThrows(IllegalArgumentException::class.java) { setup.startTv(host, "") }
        time += 90_000
        assertThrows(IllegalStateException::class.java) { setup.finishTv(first.session, "0123") }
        val next = setup.startTv(host, "")
        setup.cancelTv(first.session)
        assertFalse("/pairing/cancel" in tv.paths)
        setup.cancelTv(next.session)
        assertEquals(1, tv.paths.count { it == "/pairing/cancel" })
        assertThrows(IllegalStateException::class.java) { setup.finishTv(next.session, "0123") }
        assertTrue(store.snapshot().rows("devices").isEmpty())
    }

    @Test
    fun migrationRunsOnceAndCertificateChangesRequireExplicitRemoval() {
        val previous =
            json("host" to "192.0.2.8", "pin" to "previous-cert", "auth" to "saved-token")
        val store = store { previous }
        assertTrue(store.snapshot().optBoolean("setup_complete"))
        val tv = Display()
        val setup = DeviceSetup(tv, store) { 0 }
        assertThrows(IllegalArgumentException::class.java) { setup.startTv("192.0.2.8", "") }
        assertEquals(listOf(INFO), tv.paths)
        val row = store.snapshot().rows("devices").single()
        store.update { removeDevice(it, row.getString("id")) }
        assertTrue(
            store { error("Legacy pairing read twice") }.snapshot().rows("devices").isEmpty()
        )
    }

    @Test
    fun firstUseCanResumeFinishOrSkipAndFailedWritesKeepTheOldState() {
        val store = store()
        assertFalse(store.snapshot().optBoolean("setup_complete"))
        assertFalse(store().snapshot().optBoolean("setup_complete"))
        file.fail = true
        assertThrows(IOException::class.java) { store.update { it.put("setup_complete", true) } }
        assertFalse(store.snapshot().optBoolean("setup_complete"))
        file.fail = false
        store.update { it.put("setup_complete", true) }
        assertTrue(store().snapshot().optBoolean("setup_complete"))
    }

    @Test
    fun groupRunsConcurrentlyAndReportsEveryMemberIncludingOffline() {
        val rows =
            (1..4).map {
                val tv = it % 2 == 1
                PairedDevice(
                    it.toString(),
                    if (tv) "tv" else "soundbar",
                    "Fixture",
                    Endpoint(
                        "192.0.2." + it,
                        if (tv) 7345 else 9000,
                        "pin",
                        if (tv) "test" else null,
                    ),
                )
            }
        val barrier = CyclicBarrier(rows.size)
        val transport = DeviceTransport { peer, method, path, body ->
            assertEquals("PUT", method)
            assertEquals("/key_command/", path)
            assertEquals(11, body!!.rows("KEYLIST").single().getInt("CODESET"))
            assertEquals(if (peer.port == 7345) "test" else null, peer.auth)
            barrier.await(3, TimeUnit.SECONDS)
            if (peer == rows.last().endpoint) throw IOException("Offline")
            DeviceReply(json(), "pin")
        }
        val pool = Executors.newFixedThreadPool(4)
        try {
            val group = GroupRemote(transport, pool)
            assertEquals(
                listOf(null, null, null, "Offline"),
                group.send(rows, "power-on").map { it.error },
            )
            assertThrows(IllegalArgumentException::class.java) {
                group.send(rows.take(1), "power-on")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun volumeFallsBackToTvAndPlaybackWorksWithoutJellyfin() {
        val seen = mutableListOf<JSONObject>()
        val tv =
            Device(
                DeviceTransport { _, _, _, body ->
                    seen.add(body!!)
                    DeviceReply(json(), "pin")
                },
                Endpoint("fixture", 7345, "pin", "token"),
            )
        val result = VolumeControls(store()).adjust("down", { tv }, { error("Soundbar offline") })
        assertNull(result.televisionError)
        assertEquals("Soundbar offline", result.soundbarError)
        assertEquals(0, seen.single().rows("KEYLIST").single().getInt("CODE"))
        val state = json()
        assertNull(Jellyfin.playing(state) { error("TV should not be queried") })
        tv.key("play", "tv")
        assertEquals(2, seen.last().rows("KEYLIST").single().getInt("CODESET"))
        val preferences = JellyfinPreferences(store())
        assertFalse(preferences.settings().enabled)
        preferences.save(JellyfinForm("https://example.org", "a".repeat(32), ""))
        assertEquals(JellyfinSettings("https://example.org", true, ""), preferences.settings())
        preferences.save(JellyfinForm("https://example.org/", "", ""))
        assertThrows(IllegalArgumentException::class.java) {
            preferences.save(JellyfinForm("https://example.net", "", ""))
        }
        assertEquals("https://example.org", preferences.settings().url)
        preferences.disconnect()
        assertFalse(preferences.settings().enabled)
    }
}
