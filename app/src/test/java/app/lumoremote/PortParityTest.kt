/**
 * Exercises pairing, Wi-Fi retry, privacy defaults and device identity with in-memory devices. JVM
 * test threads may wait for a scan. No network or persistent storage. Failures are assertions.
 */
package app.lumoremote

import java.io.IOException
import java.net.SocketTimeoutException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PortParityTest {
    private val file = MemoryFile()

    private fun store(previous: () -> JSONObject? = { null }) =
        DeviceStore(file, { "phone" }, previous, {})

    @Test
    fun verifyDiscoveryWithKindSerialAndPinBeforeOfferingOpenRemote() {
        val tv = SetupDisplay()
        val address = "10.0.2.2"
        tv.discovered = listOf(DiscoveredDevice(address, "Display"))
        val state = store()
        val wizard = DeviceSetup(tv, state) { 10L }
        val prompt = wizard.startTv(address, "Display")
        assertEquals(90_010L, prompt.expiresAt)
        val id = wizard.finishTv(prompt.session, "0123")
        assertEquals(id, tv.nearby("tv", state.snapshot()).single().pairedId)
        assertNull(tv.nearby("soundbar", state.snapshot()).single().pairedId)
        tv.pin = "changed"
        assertNull(tv.nearby("tv", state.snapshot()).single().pairedId)
        tv.pin = "fixture-cert"
        state.update { it.rows("devices").single().put("serial", "other") }
        assertNull(tv.nearby("tv", state.snapshot()).single().pairedId)
    }

    @Test
    fun hotspotCanRetryAfterTimeoutAndKeepsSetupOnTheSamePinnedConnection() {
        val lan = SetupDisplay()
        val state = store()
        val setup = DeviceSetup(lan, state) { 0 }
        val host = "192.0.2.1"
        val timeout = SocketTimeoutException("Read timed out")
        lan.hotspot = SetupHotspot(host, { true }) { _, _, _, _ -> throw timeout }
        val error = assertThrows(IOException::class.java) { setup.openBar("", "", true) }
        assertSame(timeout, error.cause)
        assertEquals(R.string.soundbar_setup_unresponsive, error.userMessage().id)
        val guidance =
            java.io
                .File("src/main/res/values/guidance.xml")
                .readText()
                .substringAfter("name=\"soundbar_setup_unresponsive\">")
                .substringBefore("</string>")
        assertTrue(
            guidance.contains(
                "Unplug the soundbar’s power cord. Wait 30 seconds, then plug it back in."
            )
        )
        assertTrue(guidance.contains("reconnect your phone"))
        assertTrue(guidance.contains("tap Connect to soundbar"))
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
    fun failedSoundbarScanCanRetryWithTheSamePinnedSetupSession() {
        val lan = SetupDisplay()
        val state = store()
        val setup = DeviceSetup(lan, state) { 0 }
        var inspections = 0
        var scans = 0
        val wifi =
            SetupHotspot("192.0.2.1", { true }) { peer, method, path, _ ->
                val name = path.substringAfterLast('/')
                val value =
                    when {
                        path == INFO -> {
                            inspections++
                            assertNull(peer.pin)
                            json("SETTINGS_ROOT" to "audio_settings")
                        }
                        else -> {
                            assertEquals("fixture-pin", peer.pin)
                            when (name) {
                                "start_ap_search" -> {
                                    if (method == "PUT" && ++scans == 1)
                                        throw SocketTimeoutException()
                                    1
                                }
                                "stop_ap_search" -> 1
                                "wireless_access_points" ->
                                    JSONArray().put(json("NAME" to "Home", "EM" to "WPA2"))
                                else -> error("Unexpected setup command")
                            }
                        }
                    }
                val item =
                    json("CNAME" to name, "VALUE" to value, "HASHVAL" to 3, "TYPE" to "T_ACTION_V1")
                DeviceReply(json("ITEMS" to JSONArray().put(item)), "fixture-pin")
            }
        val prompt = setup.openBar("", "", true, wifi)
        assertThrows(SocketTimeoutException::class.java) { setup.scanNetworks(prompt.session) }
        assertEquals(
            listOf(HomeNetwork("Home", WifiSecurity.SECURED)),
            setup.scanNetworks(prompt.session),
        )
        assertEquals(1, inspections)
        assertEquals(2, scans)
        assertTrue(state.snapshot().rows("devices").isEmpty())
        assertTrue(lan.paths.isEmpty())
    }

    @Test
    fun soundbarSetupUsesTheWifiLumoJoinedInsteadOfSearchingForOne() {
        val lan = SetupDisplay() // No hotspot: searching for one would fail.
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
        for (adjust in listOf(false, true)) verifyHotspotPairing(adjust)
    }

    private fun verifyHotspotPairing(adjust: Boolean) {
        val display = SetupDisplay()
        val state = DeviceStore(MemoryFile(), { "phone" }, { null }, {})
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
                            if ("/tv_settings/system" in path)
                                assertEquals("fixture-token", peer.auth)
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

                override fun discover(
                    type: WifiDevice,
                    budget: DiscoveryBudget,
                    heard: (List<DiscoveredDevice>) -> Unit,
                ): List<DiscoveredDevice> {
                    assertEquals(WifiDevice.TV, type)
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
        assertTrue(start.offerDefaults)
        assertThrows(IllegalStateException::class.java) {
            setup.pairTvForWifi(start.session, "8888")
        }
        assertThrows(IllegalArgumentException::class.java) {
            setup.joinNetwork(start.session, "Home", "example-only")
        }
        setup.pairTvForWifi(start.session, "0123", adjust)
        assertEquals("Eco Mode", display.powerMode)
        time += 95_000
        assertEquals(
            listOf(HomeNetwork("Home", WifiSecurity.SECURED)),
            setup.scanNetworks(start.session),
        )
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
        assertEquals(if (adjust) "Quick Start" else "Eco Mode", display.powerMode)
        assertEquals(if (adjust) "Off" else "On", display.viewing)
        assertEquals(adjust, saved.has("privacy_setup"))
        assertFalse(state.snapshot().toString().contains("example-only"))
    }

    @Test
    fun pairingChecksPowerAfterSavingAndReportsQuickStartWithoutRepeatingWrites() {
        for ((initial, offered, retry) in
            listOf(
                Triple("Eco Mode", true, true),
                Triple("Quick Start", true, false),
                Triple("Eco Mode", false, false),
            )) {
            val tv =
                SetupDisplay().apply {
                    powerMode = initial
                    offerQuickStart = offered
                    ignoreFirstModeWrite = retry
                }
            val state = DeviceStore(MemoryFile(), { "phone" }, { null }, {})
            val setup = DeviceSetup(tv, state) { 1000 }
            val prompt = setup.startTv("192.0.2.8", "")
            setup.finishTv(prompt.session, "0123", adjustSettings = true)
            assertTrue(tv.paths.indexOf(INPUT + "s") < tv.paths.indexOf("/state/device/power_mode"))
            assertTrue(tv.paths.indexOf("/state/device/power_mode") <
                tv.paths.indexOf("/menu_native/static/tv_settings/system"))
            val expected = when {
                !offered -> QuickStartState.UNAVAILABLE
                retry -> QuickStartState.UNVERIFIED
                else -> QuickStartState.VERIFIED
            }
            assertEquals(expected, publicDevices(state.snapshot()).activeTv?.privacy?.quickStart)
            assertEquals(initial, tv.powerMode)
            assertEquals(if (retry) 1 else 0, tv.modeWrites)
            setup.finishTv(prompt.session, "0123")
            assertEquals(if (retry) 1 else 0, tv.modeWrites)
        }
    }

    @Test
    fun pinAndAuthenticatedReadAreRequiredAndRetryIsIdempotent() {
        val store = store()
        val tv = SetupDisplay()
        val setup = DeviceSetup(tv, store) { 1000 }
        val start = setup.startTv("192.0.2.8", "")
        val token = start.session
        assertThrows(IllegalStateException::class.java) { setup.finishTv(token, "0000") }
        tv.authenticate = false
        assertThrows(RemoteException::class.java) { setup.finishTv(token, "0123", adjustSettings = true) }
        assertTrue(store.snapshot().rows("devices").isEmpty())
        tv.authenticate = true
        val saved = setup.finishTv(token, "0123")
        assertEquals(saved, setup.finishTv(token, "0123"))
        assertEquals("Off", tv.viewing)
        assertEquals(1, publicDevices(store.snapshot()).activeTv?.privacy?.confirmed)
        tv.viewing = "On"
        val moved = setup.startTv("192.0.2.9", "")
        assertEquals(saved, setup.finishTv(moved.session, "0123"))
        assertEquals("On", tv.viewing)
        assertEquals(1, tv.writes)
        val report = checkNotNull(publicDevices(store.snapshot()).activeTv?.privacy)
        assertEquals(0, report.confirmed)
        assertEquals(PrivacyState.SHARED, report.states[privacyControls.first()])
        assertEquals("192.0.2.9", store.snapshot().rows("devices").single().string("host"))
    }

    @Test
    fun expiredOrCancelledPinCannotSaveOrCancelAnotherPairing() {
        val store = store()
        val tv = SetupDisplay()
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
    fun alreadyConnectedPhoneAndWifiCallbackShareOnePinRequest() {
        val tv = SetupDisplay()
        val hotspot = SetupHotspot("192.0.2.1", { true }, tv)
        val phone = SetupDisplay().apply { this.hotspot = hotspot }
        val state = store()
        val setup = DeviceSetup(phone, state) { 1L }
        val prompt = setup.startHotspotTv()
        assertTrue(prompt.hotspot)
        val duplicate = assertThrows(IllegalArgumentException::class.java) { setup.startHotspotTv(hotspot) }
        assertEquals(R.string.pairing_in_progress, duplicate.userMessage().id)
        assertTrue(phone.paths.isEmpty())
        assertEquals(listOf(INFO, "/pairing/start"), tv.paths)
        assertTrue(state.snapshot().rows("devices").isEmpty())
        setup.pairTvForWifi(prompt.session, "0123")
        assertEquals(1, tv.paths.count { it == "/pairing/pair" })
    }

    @Test
    fun declinedSetupWifiRequestLeavesNoPairingAndAllowsAFreshAttempt() {
        val tv = SetupDisplay()
        val hotspot = SetupHotspot("192.0.2.1", { true }, tv)
        val state = store()
        val setup = DeviceSetup(tv, state) { 1L }
        tv.refusal = "PAIRING_DENIED"
        val declined = assertThrows(IllegalStateException::class.java) { setup.startHotspotTv(hotspot) }
        assertEquals(R.string.pin_request_declined, declined.userMessage().id)
        assertEquals(listOf(INFO, "/pairing/start"), tv.paths)
        assertTrue(state.snapshot().rows("devices").isEmpty())

        tv.refusal = null
        val prompt = setup.startHotspotTv(hotspot)
        assertTrue(prompt.hotspot)
        assertEquals(listOf(INFO, "/pairing/start", INFO, "/pairing/start"), tv.paths)
        assertTrue(state.snapshot().rows("devices").isEmpty())
    }

    @Test
    fun missingPinCanBeRequestedAgainOnThePinnedTvAfterBusyOrExpiry() {
        var time = 1L
        var connected = true
        val tv = SetupDisplay()
        val host = "192.0.2.1"
        tv.hotspot = SetupHotspot(host, { connected }, tv)
        val state = store()
        val setup = DeviceSetup(tv, state) { time }
        val first = setup.startHotspotTv()
        tv.hotspot = null // Retry must keep using the original network and certificate.
        tv.refusal = "BLOCKED"
        val busy =
            assertThrows(IllegalStateException::class.java) { setup.requestNewPin(first.session) }
        assertEquals(R.string.pin_request_blocked, busy.userMessage().id)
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
        val tv = SetupDisplay()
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
            assertEquals(R.string.unsupported_pairing_type, error.userMessage().id)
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
        val tv = SetupDisplay()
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
}
