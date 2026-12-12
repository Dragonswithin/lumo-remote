/**
 * Exercises pairing, private state, linked volume and simultaneous commands against in-memory
 * devices. Test threads are bounded and shut down after use. No network or Android storage is used.
 */
package app.lumoremote

import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketTimeoutException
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
        var powerMode = "Eco Mode"
        var modeWrites = 0
        var offerQuickStart = true
        var ignoreFirstModeWrite = false
        var viewing = "On"
        var challenge = json("CHALLENGE_TYPE" to 1, "PAIRING_REQ_TOKEN" to 7)
        var refusal: String? = null
        val paths = mutableListOf<String>()

        override fun deviceName() = "Test phone"

        override fun discover(type: String) = emptyList<DiscoveredDevice>()

        override fun lanAddress(input: String) = input

        var hotspot: SetupHotspot? = null

        override fun setupHotspot() = checkNotNull(hotspot)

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
                    "/pairing/start" -> {
                        refusal?.let { SmartCastProtocol.requireSuccess(it) }
                        json("ITEM" to challenge)
                    }
                    "/pairing/cancel" -> JSONObject()
                    "/pairing/pair" -> {
                        assertEquals(
                            challenge.getInt("PAIRING_REQ_TOKEN"),
                            body!!.getInt("PAIRING_REQ_TOKEN"),
                        )
                        if (body.string("RESPONSE_VALUE") != "0123")
                            throw RemoteException("Wrong PIN")
                        json("ITEM" to json("AUTH_TOKEN" to "fixture-token"))
                    }
                    "/menu_native/static/tv_settings/system",
                    "/menu_native/dynamic/tv_settings/system",
                    "/menu_native/dynamic/tv_settings/system/power_mode" -> {
                        assertEquals("fixture-token", device.auth)
                        if (method == "PUT") {
                            assertTrue(offerQuickStart)
                            assertEquals(71, body!!.getInt("HASHVAL"))
                            modeWrites++
                            if (modeWrites != 1 || !ignoreFirstModeWrite) powerMode = body.getString("VALUE")
                        }
                        listing(json(
                            "CNAME" to "power_mode", "TYPE" to "T_LIST_V1", "HASHVAL" to 71,
                            "VALUE" to powerMode, "ELEMENTS" to JSONArray(
                                if (offerQuickStart) listOf("Eco Mode", "Quick Start") else listOf("Eco Mode")
                            ),
                        ))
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
    fun hotspotCanRetryAfterTimeoutAndKeepsSetupOnTheSamePinnedConnection() {
        val lan = Display()
        val state = store()
        val setup = DeviceSetup(lan, state) { 0 }
        val host = "192.0.2.1"
        val timeout = SocketTimeoutException("Read timed out")
        lan.hotspot = SetupHotspot(host, { true }) { _, _, _, _ -> throw timeout }
        val error = assertThrows(IOException::class.java) { setup.openBar("", "", true) }
        assertSame(timeout, error.cause)
        val directions = error.message.orEmpty()
        assertTrue(
            directions.contains(
                "Unplug the soundbar’s power cord. Wait 30 seconds, then plug it back in."
            )
        )
        assertTrue(directions.contains("reconnect your phone"))
        assertTrue(directions.contains("tap Connect to soundbar"))
        val cert = javax.net.ssl.SSLHandshakeException("Certificate changed")
        lan.hotspot = SetupHotspot(host, { true }) { _, _, _, _ -> throw cert }
        assertSame(cert, assertThrows(IOException::class.java) { setup.openBar("", "", true) })

        val calls = mutableListOf<String>()
        lan.hotspot =
            SetupHotspot(host, { true }) { peer, method, path, _ ->
                assertEquals(host, peer.host)
                assertEquals("GET", method)
                calls += path
                if (path == INFO) {
                    assertNull(peer.pin)
                    val value = json("SETTINGS_ROOT" to "audio_settings")
                    DeviceReply(json("ITEMS" to JSONArray().put(json("VALUE" to value))), "bar-pin")
                } else {
                    assertEquals("bar-pin", peer.pin)
                    throw RemoteException("Scan unavailable")
                }
            }
        val prompt = setup.openBar("", "", true)
        lan.hotspot = null
        assertEquals("SmartCast soundbar", prompt.name)
        assertThrows(RemoteException::class.java) { setup.scanNetworks(prompt.session) }
        assertEquals(listOf(INFO, BAR_AUDIO + "network/start_ap_search"), calls)
        assertTrue(lan.paths.isEmpty())
        assertTrue(state.snapshot().rows("devices").isEmpty())
    }

    @Test
    fun soundbarSetupUsesTheWifiLumoJoinedInsteadOfSearchingForOne() {
        val lan = Display() // No hotspot: searching for one would fail.
        val setup = DeviceSetup(lan, store()) { 0 }
        val host = "192.0.2.1"
        val joined =
            SetupHotspot(host, { true }) { peer, _, path, _ ->
                assertEquals(host, peer.host)
                assertEquals(INFO, path)
                val value = json("SETTINGS_ROOT" to "audio_settings")
                DeviceReply(json("ITEMS" to JSONArray().put(json("VALUE" to value))), "bar-pin")
            }
        val prompt = setup.openBar("", "", true, joined)
        assertEquals(host, prompt.host)
        assertTrue(prompt.hotspot)
        assertTrue(lan.paths.isEmpty())
    }

    @Test
    fun tvHotspotRequiresPinAndVerifiesTheSameTvOnHomeWifiBeforeSaving() {
        val display = Display()
        val state = store()
        val gateway = "192.0.2.1"
        val home = "192.0.2.8"
        var onHotspot = true
        var time = 0L
        var reportedSsid = ""
        var serial = "other-display"
        val submitted = mutableListOf<String>()
        val net =
            object : SetupNetwork by display {
                override fun setupHotspot() =
                    SetupHotspot(gateway, { onHotspot }) { peer, method, path, body ->
                        assertEquals(gateway, peer.host)
                        if ("/network/" !in path) {
                            if ("/tv_settings/system" in path) assertEquals("fixture-token", peer.auth)
                            else assertNull(peer.auth)
                            display.exchange(peer, method, path, body)
                        } else {
                            assertTrue(path.startsWith("/menu_native/dynamic/tv_settings/network/"))
                            assertEquals(display.pin, peer.pin)
                            assertEquals("fixture-token", peer.auth)
                            val name = path.substringAfterLast('/')
                            val value =
                                if (name == "wireless_access_points")
                                    JSONArray().put(json("NAME" to "Home", "EM" to "WPA2"))
                                else 1
                            if (method == "PUT") {
                                assertEquals(41, body!!.getInt("HASHVAL"))
                                if (name == "current_access_point")
                                    assertEquals("Home", body.rows("VALUE").single().string("NAME"))
                                if (name == "set_wifi_password")
                                    assertEquals("example-only", body.string("VALUE"))
                                submitted.add(name)
                            }
                            val leaf =
                                json(
                                    "CNAME" to name,
                                    "HASHVAL" to 41,
                                    "VALUE" to value,
                                    "TYPE" to "T_ACTION_V1",
                                )
                            DeviceReply(json("ITEMS" to JSONArray().put(leaf)), display.pin)
                        }
                    }

                override fun discover(type: String): List<DiscoveredDevice> {
                    assertEquals("_viziocast._tcp.", type)
                    return listOf(DiscoveredDevice(home, "Display"))
                }

                override fun exchange(
                    device: Endpoint,
                    method: String,
                    path: String,
                    body: JSONObject?,
                ): DeviceReply {
                    assertFalse(onHotspot)
                    assertEquals(display.pin, device.pin)
                    if (path == INFO) {
                        assertNull(device.auth)
                        if (device.host != home)
                            throw javax.net.ssl.SSLHandshakeException("Different certificate")
                        val info = json("SETTINGS_ROOT" to "tv_settings", "SERIAL_NUMBER" to serial)
                        return DeviceReply(
                            json("ITEMS" to JSONArray().put(json("VALUE" to info))),
                            display.pin,
                        )
                    }
                    assertEquals(home, device.host)
                    assertEquals("fixture", serial)
                    assertEquals("fixture-token", device.auth)
                    val value =
                        when (path.substringAfterLast('/')) {
                            "connection_type" -> "Wireless"
                            "connection_status" -> "Connected"
                            "current_ssid_name" -> reportedSsid
                            else -> return display.exchange(device, method, path, body)
                        }
                    return DeviceReply(
                        json("ITEMS" to JSONArray().put(json("VALUE" to value))),
                        display.pin,
                    )
                }
            }
        val setup = DeviceSetup(net, state) { time }
        val start = setup.startHotspotTv()
        assertEquals(gateway, start.host)
        assertTrue(start.hotspot)
        assertThrows(IllegalStateException::class.java) {
            setup.pairTvForWifi(start.session, "8888")
        }
        assertThrows(IllegalArgumentException::class.java) {
            setup.joinNetwork(start.session, "Home", "example-only")
        }
        setup.pairTvForWifi(start.session, "0123")
        assertEquals("Quick Start", display.powerMode)
        time += 95_000
        assertEquals(listOf("Home"), setup.scanNetworks(start.session))
        setup.joinNetwork(start.session, "Home", "example-only")
        assertEquals(
            listOf(
                "start_ap_search",
                "stop_ap_search",
                "start_ap_search",
                "current_access_point",
                "set_wifi_password",
                "stop_ap_search",
            ),
            submitted,
        )
        fun verify(host: String = "") = setup.verifyDevice(start.session, host, true)
        assertThrows(IllegalArgumentException::class.java) { verify() }
        onHotspot = false
        assertThrows(IllegalArgumentException::class.java) { verify("192.0.2.22") }
        assertThrows(IllegalArgumentException::class.java) { verify() }
        serial = "fixture"
        assertThrows(IllegalArgumentException::class.java) { verify() }
        assertTrue(state.snapshot().rows("devices").isEmpty())
        reportedSsid = "Home"
        verify()
        val saved = state.snapshot().rows("devices").single()
        assertEquals(home, saved.string("host"))
        assertEquals(display.pin, saved.string("pin"))
        assertEquals("fixture-token", saved.string("auth"))
        assertEquals("Off", display.viewing)
        assertFalse(state.snapshot().toString().contains("example-only"))
    }

    @Test
    fun pairingChecksQuickStartFirstAndRetriesUnconfirmedWrites() {
        for ((initial, offered, retry) in listOf(
            Triple("Eco Mode", true, true), Triple("Quick Start", true, false), Triple("Eco Mode", false, false),
        )) {
            val tv = Display().apply {
                powerMode = initial
                offerQuickStart = offered
                ignoreFirstModeWrite = retry
            }
            val setup = DeviceSetup(tv, store()) { 1000 }
            val prompt = setup.startTv("192.0.2.8", "")
            setup.finishTv(prompt.session, "0123")
            assertEquals("/menu_native/static/tv_settings/system", tv.paths[tv.paths.indexOf("/pairing/pair") + 1])
            assertEquals(if (offered) "Quick Start" else initial, tv.powerMode)
            assertEquals(if (retry) 2 else 0, tv.modeWrites)
            setup.finishTv(prompt.session, "0123")
            assertEquals(if (retry) 2 else 0, tv.modeWrites)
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
    fun missingPinCanBeRequestedAgainOnThePinnedTvAfterBusyOrExpiry() {
        var time = 1L
        var connected = true
        val tv = Display()
        val host = "192.0.2.1"
        tv.hotspot = SetupHotspot(host, { connected }, tv)
        val state = store()
        val setup = DeviceSetup(tv, state) { time }
        val first = setup.startHotspotTv()
        tv.hotspot = null // Retry must keep using the original network and certificate.
        tv.refusal = "BLOCKED"
        val busy =
            assertThrows(IllegalStateException::class.java) { setup.requestNewPin(first.session) }
        assertTrue(busy.message.orEmpty().contains("expire"))
        assertThrows(IllegalStateException::class.java) {
            setup.pairTvForWifi(first.session, "0123")
        }
        tv.refusal = null
        val second = setup.requestNewPin(first.session)
        assertNotEquals(first.session, second.session)
        time += 90_000
        assertThrows(IllegalStateException::class.java) {
            setup.pairTvForWifi(second.session, "0123")
        }
        connected = false
        assertThrows(IllegalArgumentException::class.java) { setup.requestNewPin(second.session) }
        connected = true
        tv.challenge.put("PAIRING_REQ_TOKEN", 8)
        val third = setup.requestNewPin(second.session)
        assertThrows(IllegalArgumentException::class.java) { setup.requestNewPin(second.session) }
        setup.pairTvForWifi(third.session, "0123")
        assertEquals(1, tv.paths.count { it == INFO })
        assertEquals(1, tv.paths.count { it == "/pairing/cancel" })
        assertEquals(1, tv.paths.count { it == "/pairing/pair" })
        assertTrue(state.snapshot().rows("devices").isEmpty())
    }

    @Test
    fun aMissingOrUnsupportedChallengeNeverAsksForFourDigits() {
        val tv = Display()
        val state = store()
        val setup = DeviceSetup(tv, state) { 1L }
        for (challenge in
            listOf(
                json("CHALLENGE_TYPE" to 1),
                json("CHALLENGE_TYPE" to 99, "PAIRING_REQ_TOKEN" to 7),
            )) {
            tv.challenge = challenge
            val error =
                assertThrows(IllegalStateException::class.java) { setup.startTv("192.0.2.8", "") }
            assertTrue(error.message.orEmpty().contains("did not offer four-digit PIN pairing"))
        }
        assertFalse("/pairing/pair" in tv.paths)
        assertTrue(state.snapshot().rows("devices").isEmpty())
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
    fun tvRemoteUsesASoundbarOnlyWhenThePairIsUnambiguous() {
        val tv = PairedDevice("display", "tv", "", Endpoint("display", 7345, "pin", "token"))
        val bar = PairedDevice("speaker", "soundbar", "", Endpoint("speaker", 9000, "pin"))
        assertEquals(bar, listOf(bar, tv).soundbarForTv(tv.id))
        assertNull(listOf(tv).soundbarForTv(tv.id))
        assertNull(listOf(tv, bar, bar.copy(id = "speaker2")).soundbarForTv(tv.id))
        assertNull(listOf(tv, bar, tv.copy(id = "display2")).soundbarForTv(tv.id))
        assertNull(listOf(tv, bar).soundbarForTv("all"))
        assertNull(listOf(tv, bar).soundbarForTv(bar.id))
    }

    @Test
    fun volumeMeterUsesLiveValuesAndTheOutputRange() {
        val bar = PairedDevice("speaker", "soundbar", "", Endpoint("speaker", 9000, "pin"))
        val tv = PairedDevice("display", "tv", "", Endpoint("display", 7345, "pin", "token"))
        var maximum: Int? = 48
        var minimum = 0
        val transport = DeviceTransport { _, _, path, _ ->
            val items = JSONArray()
            if (path.contains("/static/")) {
                items.put(
                    json(
                        "CNAME" to "volume",
                        "MINIMUM" to minimum,
                        "MAXIMUM" to maximum,
                        "VALUE" to 0,
                    )
                )
            } else {
                items.put(json("CNAME" to "volume", "VALUE" to 12))
                items.put(json("CNAME" to "mute", "VALUE" to "On"))
            }
            DeviceReply(json("ITEMS" to items), "pin")
        }
        assertEquals(VolumeReading(12, 48, true), bar.readVolume(transport))
        minimum = -12
        maximum = 12
        assertEquals(VolumeReading(12, 35, true), bar.readVolume(transport))
        maximum = null
        assertEquals(VolumeReading(12, 35, true), bar.readVolume(transport))
        assertEquals(VolumeReading(12, 100, true), tv.readVolume(transport))
    }

    @Test
    fun tvOnlyRemoteSendsAllThreeVolumeKeysToTheTv() {
        val codes = mutableListOf<Int>()
        val tv =
            Device(
                DeviceTransport { _, _, path, body ->
                    assertEquals("/key_command/", path)
                    codes.add(body!!.rows("KEYLIST").single().getInt("CODE"))
                    DeviceReply(json(), "pin")
                },
                Endpoint("display", 7345, "pin", "token"),
            )
        val volume = VolumeControls(store())
        for (action in listOf("up", "down", "mute")) volume.adjust(action, tv, null, tvLocked = false)
        assertEquals(listOf(1, 0, 4), codes)
    }

    @Test
    fun standbyVolumeOnlyTouchesThePairedSoundbar() {
        val tv =
            Device(
                { _, _, _, _ -> throw AssertionError("TV request in standby") },
                Endpoint("display", 7345, "pin", "token"),
            )
        val keys = mutableListOf<Int>()
        val bar =
            Device(
                { _, _, path, body ->
                    if (path == "/key_command/")
                        keys += body!!.rows("KEYLIST").single().getInt("CODE")
                    DeviceReply(json("ITEMS" to JSONArray().put(json("VALUE" to 12))), "pin")
                },
                Endpoint("speaker", 9000, "pin"),
            )
        val volume = VolumeControls(store())
        for (action in listOf("up", "down", "mute")) {
            assertThrows(IllegalArgumentException::class.java) {
                volume.adjust(action, tv, null, tvLocked = true)
            }
        }
        assertNull(volume.adjust("up", tv, bar, tvLocked = true).soundbarError)
        assertEquals(listOf(1), keys)
        // Even a failed bar mute must never fall back to a key on the sleeping TV.
        assertNotNull(volume.adjust("mute", tv, bar, tvLocked = true).soundbarError)
    }

    @Test
    fun volumeFallsBackToTvAndPlaybackWorksWithoutJellyfin() {
        val seen = mutableListOf<JSONObject>()
        val tv =
            Device(
                DeviceTransport { _, _, path, body ->
                    if (path == TV_AUDIO + "tv_speakers")
                        DeviceReply(json("ITEMS" to JSONArray().put(json("VALUE" to "On"))), "pin")
                    else {
                        seen.add(body!!)
                        DeviceReply(json(), "pin")
                    }
                },
                Endpoint("fixture", 7345, "pin", "token"),
            )
        val bar =
            Device(
                DeviceTransport { _, _, _, _ -> error("Soundbar offline") },
                Endpoint("fixture", 9000, "pin"),
            )
        val result = VolumeControls(store()).adjust("down", tv, bar, tvLocked = false)
        assertNull(result.televisionError)
        assertEquals("Soundbar offline", result.soundbarError)
        assertEquals(0, seen.single().rows("KEYLIST").single().getInt("CODE"))
        val state = json()
        assertNull(Jellyfin.playing(state) { error("TV should not be queried") })
        tv.key("play", "tv")
        assertEquals(2, seen.last().rows("KEYLIST").single().getInt("CODESET"))
    }
}
