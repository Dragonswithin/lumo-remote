/**
 * Checks Samsung discovery, moves, pairing by address, Allow, wake addresses and every refusal.
 * Synchronous JVM tests with a private in-memory file. A SmartCast request to the Samsung TV
 * after recognition fails the test.
 */
package app.lumoremote

import java.io.IOException
import java.net.SocketTimeoutException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SamsungSetupTest {
    private val address = "10.0.2.9"
    private val file = MemoryFile()
    private val store = DeviceStore(file, { "phone" }, { null }, {})
    private var certificate = "samsung-cert"
    private var answer: () -> String = { "12345678" }
    private var present = true
    private val names = mutableListOf<String>()
    private val pins = mutableListOf<String?>()
    private var cancelled = 0
    private var smartCastRequests = 0
    private val display = SetupDisplay()
    private var hardware: String? = "02:00:5e:10:00:ff"
    private var advertisesToken = true
    private var afterRead = {}

    private inner class Tv(private val pin: String?) : SamsungTv {
        override var seenFingerprint: String? = null

        override fun info(timeoutMs: Int): SamsungInfo {
            if (!present || pin != null && pin != certificate) throw IOException()
            if (pin == null) seenFingerprint = certificate
            afterRead()
            return SamsungInfo("Den TV", "QN00TEST", hardware, advertisesToken = advertisesToken)
        }

        override fun appState(id: String, timeoutMs: Int) = error("Setup asks about no app.")

        override fun openApp(id: String, timeoutMs: Int) = error("Setup opens no app.")

        override fun pair(name: String, timeoutMs: Int): String {
            assertEquals(certificate, pin)
            names += name
            return answer()
        }

        override fun cancel() {
            cancelled++
        }

        override fun open(name: String, token: String?, timeoutMs: Int) = error("Setup opens no remote channel.")

        override fun wake(mac: String) = error("Setup wakes no TV.")
    }

    private val net =
        object : SetupNetwork by display {
            override fun exchange(device: Endpoint, method: String, path: String, body: JSONObject?): DeviceReply {
                smartCastRequests++
                throw IOException()
            }

            override fun samsung(host: String, pin: String?): SamsungTv {
                assertTrue(host == address || display.discovered.any { it.host == host })
                pins += pin
                return Tv(pin)
            }
        }

    private fun setup() = DeviceSetup(net, store) { 1L }

    private fun pair(wizard: DeviceSetup = setup()): String {
        val prompt = wizard.startTv(address, "")
        assertTrue(prompt.confirmOnTv)
        assertFalse(prompt.offerDefaults)
        assertEquals("QN00TEST", prompt.model)
        return wizard.saveSamsung(wizard.awaitSamsung(prompt.session))
    }

    private fun message(action: () -> Unit) = assertThrows(Exception::class.java) { action() }.userMessage()

    @Test
    fun tvSearchAcceptsOnlySamsungAdvertisementsAndKeepsTheExistingSearchesSeparate() {
        val samsung = listOf(RemoteService.SMART_VIEW, RemoteService.AIRPLAY)
        assertEquals(listOf(RemoteService.DISPLAY) + samsung, RemoteService.forDevice(WifiDevice.TV, null))
        assertEquals(samsung, RemoteService.forDevice(WifiDevice.TV, DeviceMaker.SAMSUNG))
        assertEquals(listOf(RemoteService.DISPLAY), RemoteService.forDevice(WifiDevice.TV))
        assertEquals(RemoteService.forDevice(WifiDevice.SOUNDBAR), RemoteService.forDevice(WifiDevice.SOUNDBAR, null))
        val air = RemoteService.AIRPLAY
        val attrs = mapOf("Manufacturer" to "samsung Electronics", "mdl" to "X1")
        assertEquals("Den", air.label(47941, attrs, "Den"))
        assertEquals("", air.advertisedModel(attrs))
        assertNull(air.label(7000, emptyMap(), "Samsung TV"))
        assertNull(air.label(7000, mapOf("manufacturer" to "Other"), "Den"))
        assertEquals("Den", RemoteService.SMART_VIEW.label(8001, emptyMap(), "Den"))
        for (source in samsung) {
            assertNull(source.label(7000, attrs, "Soundbar"))
            assertNull(source.label(7000, attrs, "Not\na label"))
        }
    }

    @Test
    fun selectingASamsungListingSkipsSmartCastAndOnlyAPinnedMatchIsMarkedPaired() {
        val listing = DiscoveredDevice(address, "Den", TvSetupGuide.entries.first().number, DeviceMaker.SAMSUNG)
        display.discovered = listOf(listing, listing, listing.copy(host = "192.0.2.1"))
        val found = net.nearby("tv", store.snapshot()).single()
        assertEquals(DeviceMaker.SAMSUNG, found.maker)
        assertNull(found.guide)
        assertNull(found.pairedId)
        assertTrue(pins.isEmpty())
        assertTrue(net.nearby("soundbar", store.snapshot()).isEmpty())
        val wizard = setup()
        val prompt = wizard.startTv(found.host, found.tvModel, found.name, found.maker)
        assertTrue(prompt.confirmOnTv)
        val id = wizard.saveSamsung(wizard.awaitSamsung(prompt.session))
        pins.clear()
        assertEquals(id, net.nearby("tv", store.snapshot()).single().pairedId)
        assertEquals(listOf(certificate), pins)
        certificate = "changed"
        assertNull(net.nearby("tv", store.snapshot()).single().pairedId)
        present = false
        assertEquals(Guidance(R.string.issue_tv_not_found), message {
            setup().startTv(found.host, "", maker = found.maker)
        })
        assertEquals(0, smartCastRequests)
    }

    @Test
    fun movingRequiresOneLiveMatchingCertificateAndHardwareAddressWithoutSendingAToken() {
        val id = pair()
        val before = store.snapshot().rows("devices").single()
        val other = "10.0.2.10"
        val tv = DiscoveredDevice(other, "Moved", maker = DeviceMaker.SAMSUNG)
        val probes = smartCastRequests
        pins.clear()
        var active = true
        fun move() = net.reconnectDevice(store, id, address, id) { active }
        display.discovered = listOf(tv.copy(maker = DeviceMaker.VIZIO), tv.copy(host = "192.0.2.2"))
        assertNull(move())
        assertTrue(pins.isEmpty())
        display.discovered = listOf(tv, tv.copy(host = "10.0.2.11"))
        assertNull(move())
        display.discovered = listOf(tv)
        hardware = "02:00:5e:10:00:01"
        assertNull(move())
        hardware = before.string("mac")
        certificate = "changed"
        assertNull(move())
        certificate = before.string("pin")
        afterRead = { active = false }
        assertNull(move())
        active = true
        afterRead = {}
        assertEquals(other, move())
        assertTrue(pins.all { it == certificate })
        assertEquals(probes, smartCastRequests)
        assertEquals(1, names.size)
        assertEquals(before.put("host", other).toString(), store.snapshot().rows("devices").single().toString())
    }

    @Test
    fun anAbsentOrSharedHardwareAddressNeverMovesASavedTv() {
        val id = pair()
        display.discovered = listOf(DiscoveredDevice("10.0.2.12", "Moved", maker = DeviceMaker.SAMSUNG))
        pins.clear()
        store.update { state ->
            val row = state.rows("devices").single()
            state.getJSONArray("devices").put(row.copyJson().put("id", "other").put("host", "10.0.2.11"))
        }
        assertNull(net.reconnectDevice(store, id, address, id) { true })
        store.update { it.rows("devices").first().remove("mac") }
        assertNull(net.reconnectDevice(store, id, address, id) { true })
        assertTrue(pins.isEmpty())
        assertEquals(address, store.snapshot().rows("devices").first().string("host"))
    }

    @Test
    fun theTvsAddressNeedsLocalConsentEvenWithRestoredPowerPreferences() {
        val id = pair()
        val first = store.snapshot()
        val remote = publicDevices(first).current!!
        assertEquals(SamsungWake.FROM_TV, remote.samsungWake)
        assertFalse(remote.wakeAllowed)
        assertFalse(remote.canEditPowerOnOpen)
        assertEquals("", first.samsungWakeMac(id))
        assertEquals(Guidance(R.string.issue_remote_changed), message { store.allowSamsungWake("other", true) })
        store.allowSamsungWake(id, true)
        assertEquals(hardware, store.snapshot().samsungWakeMac(id))
        assertTrue(publicDevices(store.snapshot()).current!!.canEditPowerOnOpen)
        assertEquals(PreferenceCopy.collect(first), PreferenceCopy.collect(store.snapshot()))
        assertEquals(id, pair())
        assertEquals(hardware, store.snapshot().samsungWakeMac(id))
        store.allowSamsungWake(id, false)
        val original = store.snapshot()
        store.allowSamsungWake(id, true)
        store.update { setPowerOnOpen(it, id, true) }
        val copy = PowerCopy.collect(store.snapshot())
        assertFalse(copy.merge(first)) // A different pairing has a different backup identity.
        assertTrue(copy.merge(original))
        assertTrue(publicDevices(original).current!!.powerOnOpen)
        assertEquals("", original.samsungWakeMac(id))
        store.allowSamsungWake(id, false)
        val restored = DeviceStore(file, { "phone" }, { null }, {}).snapshot()
        assertEquals("", restored.samsungWakeMac(id))
        assertEquals(SamsungWake.FROM_TV, publicDevices(restored).current!!.samsungWake)
        assertTrue(publicDevices(restored).current!!.canEditPowerOnOpen)
        restored.rows("devices").single().put(SAMSUNG_WAKE_ALLOWED, "true")
        assertEquals("", restored.samsungWakeMac(id))
    }

    @Test
    fun aWakeAddressStaysLocalAndCannotIdentifyTheTvForAnAddressChange() {
        hardware = null
        val id = pair()
        assertFalse(publicDevices(store.snapshot()).current!!.canEditPowerOnOpen)
        assertEquals(Guidance(R.string.samsung_no_wake), message { store.allowSamsungWake(id, true) })
        store.update { setPowerOnOpen(it, id, true) }
        val before = store.snapshot()
        assertTrue(publicDevices(before).current!!.canEditPowerOnOpen)
        assertEquals(SamsungWake.MISSING, publicDevices(before).current!!.samsungWake)
        assertEquals("", before.samsungWakeMac(id))
        assertEquals(Guidance(R.string.samsung_invalid_mac), message { store.saveSamsungWake(id, "none") })
        assertEquals(Guidance(R.string.issue_remote_changed), message { store.saveSamsungWake("other", null) })
        assertEquals(before.toString(), store.snapshot().toString())
        val roster = store.saveSamsungWake(id, "02005E1000FF")
        assertEquals(SamsungWake.ENTERED, roster.current!!.samsungWake)
        assertTrue(roster.current!!.copy(powerOnOpen = false).canEditPowerOnOpen)
        val saved = DeviceStore(file, { "phone" }, { null }, {}).snapshot()
        assertFalse(saved.rows("devices").single().has("mac"))
        assertEquals("02:00:5e:10:00:ff", saved.samsungWakeMac(id))
        val preferences = PreferenceCopy.collect(saved)
        assertFalse(preferences.empty)
        assertEquals(PreferenceCopy.collect(before), preferences)
        assertEquals(collectShortcuts(before), collectShortcuts(saved))
        val other = "10.0.2.12"
        val details = json("host" to other, "mac" to saved.samsungWakeMac(id), "pin" to certificate)
        assertNull(savedSamsung(saved, details))
        display.discovered = listOf(DiscoveredDevice(other, "Moved", maker = DeviceMaker.SAMSUNG))
        hardware = saved.samsungWakeMac(id)
        pins.clear()
        assertNull(net.reconnectDevice(store, id, address, id) { true })
        assertTrue(pins.isEmpty())
        store.saveSamsungWake(id, "02-00-5e-10-00-01")
        assertEquals("02:00:5e:10:00:01", store.snapshot().samsungWakeMac(id))
        store.saveSamsungWake(id, null)
        val after = store.snapshot()
        assertEquals(publicDevices(before), publicDevices(after))
        assertFalse(after.rows("devices").single().has(SAMSUNG_WAKE_MAC))
        assertFalse(after.rows("devices").single().has(SAMSUNG_WAKE_ALLOWED))
        assertEquals("", after.samsungWakeMac(id))
    }

    @Test
    fun anInvalidOrUnwrittenAddressCannotChangeTheWakeTarget() {
        hardware = null
        val id = pair()
        store.update { it.rows("devices").single().put(SAMSUNG_WAKE_MAC, "FF:FF:FF:FF:FF:FF") }
        assertEquals("", store.snapshot().samsungWakeMac(id))
        assertEquals(SamsungWake.MISSING, publicDevices(store.snapshot()).current!!.samsungWake)
        store.saveSamsungWake(id, "02005e100001")
        file.fail = true
        for (edit in listOf("02005e100002", null)) {
            assertThrows(IOException::class.java) { store.saveSamsungWake(id, edit) }
            assertEquals("02:00:5e:10:00:01", store.snapshot().samsungWakeMac(id))
        }
        assertEquals("02:00:5e:10:00:01", DeviceStore(file, { "phone" }, { null }, {}).snapshot().samsungWakeMac(id))
    }

    @Test
    fun theTvsOwnAddressTakesPriorityAndRemovalForgetsTheWakeAddress() {
        hardware = null
        val id = pair()
        store.saveSamsungWake(id, "02005e100001")
        assertEquals(id, pair())
        assertEquals("02:00:5e:10:00:01", store.snapshot().samsungWakeMac(id))
        hardware = "02:00:5e:10:00:ff"
        assertEquals(id, pair())
        val state = store.snapshot()
        assertEquals(SamsungWake.FROM_TV, publicDevices(state).current!!.samsungWake)
        assertEquals("", state.samsungWakeMac(id))
        assertFalse(publicDevices(state).current!!.wakeAllowed)
        store.allowSamsungWake(id, true)
        assertEquals(hardware, store.snapshot().samsungWakeMac(id))
        assertFalse(state.rows("devices").single().has(SAMSUNG_WAKE_MAC))
        assertEquals(Guidance(R.string.issue_remote_changed), message { store.saveSamsungWake(id, "02005e100002") })
        store.update { removeDevice(it, id) }
        hardware = null
        val next = pair()
        store.saveSamsungWake(next, "02005e100002")
        store.update { removeDevice(it, next) }
        assertEquals("", store.snapshot().samsungWakeMac(next))
        assertFalse(store.snapshot().toString().contains(SAMSUNG_WAKE_MAC))
    }

    @Test
    fun aSamsungTvIsRecognisedPairedAndSavedWithoutSmartCastDefaults() {
        val id = pair()
        val probes = smartCastRequests
        assertEquals(listOf(null, "samsung-cert"), pins)
        assertEquals(listOf("Test phone"), names)
        val row = store.snapshot().rows("devices").single()
        assertEquals(id, row.string("id"))
        assertEquals("tv", row.string("kind"))
        assertEquals("samsung", row.string("maker"))
        assertEquals(SamsungProtocol.PORT, row.getInt("port"))
        assertEquals("samsung-cert", row.string("pin"))
        assertEquals("12345678", row.string("auth"))
        assertEquals("02:00:5e:10:00:ff", row.string("mac"))
        assertEquals("Den TV", row.string("tv_name"))
        assertTrue(row.string(BACKUP_PAIR).isNotEmpty())
        for (absent in listOf("privacy_setup", "shortcuts", "home_app", "serial", TV_TERMS_PENDING)) {
            assertFalse(row.has(absent))
        }
        val saved = PairedDevice.read(row)
        assertEquals(Endpoint(address, 8002, "samsung-cert", "12345678", DeviceMaker.SAMSUNG), saved.endpoint)
        assertEquals(Guidance(R.string.issue_needs_smartcast), message { saved.connect(net) })
        val shown = publicDevices(store.snapshot())
        assertEquals(id, shown.selected)
        val device = shown.devices.single()
        assertEquals(DeviceMaker.SAMSUNG, device.maker)
        assertEquals("QN00TEST", device.model)
        assertFalse(device.needsIdentity)
        assertNull(device.privacy)
        // The file loads again, and saving sent the TV no SmartCast request.
        assertEquals(1, DeviceStore(file, { "phone" }, { null }, {}).snapshot().rows("devices").size)
        assertEquals(probes, smartCastRequests)
    }

    @Test
    fun aMissingTokenFlagExplainsAnUnansweredRequestButNeverBlocksAnEncryptedGrant() {
        val wizard = setup()
        advertisesToken = false
        answer = { throw RemoteException("No Allow prompt.", "UNANSWERED") }
        assertEquals(Guidance(R.string.samsung_legacy), message { pair(wizard) })
        answer = { throw RemoteException("Deny.", "UNAUTHORIZED") }
        assertEquals(Guidance(R.string.samsung_denied), message { pair(wizard) })
        answer = { throw RemoteException("No token.", "NO_TOKEN") }
        assertEquals(Guidance(R.string.samsung_missing_token), message { pair(wizard) })
        assertTrue(store.snapshot().rows("devices").isEmpty())
        answer = { "12345678" }
        pair(wizard)
        assertEquals("12345678", store.snapshot().rows("devices").single().string("auth"))
    }

    @Test
    fun denyAndNoAnswerAreExplainedAndSaveNothing() {
        val wizard = setup()
        answer = { throw RemoteException("Device refused this phone.", "UNAUTHORIZED") }
        assertEquals(Guidance(R.string.samsung_denied), message { pair(wizard) })
        answer = { throw RemoteException("Device ended the connection request.", "UNANSWERED") }
        assertEquals(Guidance(R.string.samsung_unanswered), message { pair(wizard) })
        answer = { throw SocketTimeoutException() }
        assertEquals(Guidance(R.string.samsung_unanswered), message { pair(wizard) })
        answer = { throw RemoteException("Device gave no token.") }
        assertEquals(Guidance(R.string.samsung_unanswered), message { pair(wizard) })
        assertTrue(store.snapshot().rows("devices").isEmpty())
        // An answered or abandoned request cannot be used again.
        val prompt = wizard.startTv(address, "")
        answer = { "12345678" }
        wizard.awaitSamsung(prompt.session)
        assertEquals(Guidance(R.string.samsung_unanswered), message { wizard.awaitSamsung(prompt.session) })
    }

    @Test
    fun anAddressWithNoTvOfEitherKindIsNotFound() {
        present = false
        assertEquals(Guidance(R.string.issue_tv_not_found), message { setup().startTv(address, "") })
    }

    @Test
    fun restoringApprovalKeepsPinsAndChangesThePairingOnlyAfterAllow() {
        val id = pair()
        val app = SamsungApp("org.example.player", "Video", deepLink = false)
        store.saveSamsungPin(id, app, true)
        val before = store.snapshot()
        val saved = before.rows("devices").single()
        val tv = PairedDevice.read(saved)
        val epoch = saved.string(BACKUP_PAIR)
        val wizard = setup()
        fun request() = wizard.startTv(address, "", maker = DeviceMaker.SAMSUNG).session
        val refused = request()
        answer = { throw RemoteException("Declined", "UNAUTHORIZED") }
        assertEquals(Guidance(R.string.samsung_denied), message { wizard.awaitSamsung(refused) })
        assertEquals(before.toString(), store.snapshot().toString())
        answer = { "new-approval" }
        val allowed = wizard.awaitSamsung(request())
        assertEquals(tv, store.currentSamsung(tv, epoch))
        assertEquals(id, wizard.saveSamsung(allowed))
        assertNull(store.currentSamsung(tv, epoch))
        assertEquals("new-approval", store.snapshot().rows("devices").single().string("auth"))
        assertEquals(listOf(app), store.samsungPins(id))
    }

    @Test
    fun pairingAgainKeepsTheTvAndAChangedCertificateOrTwoMatchesAreRefused() {
        val id = pair()
        val probes = smartCastRequests
        answer = { "87654321" }
        assertEquals(id, pair())
        assertEquals(probes, smartCastRequests)
        assertEquals("87654321", store.snapshot().rows("devices").single().string("auth"))
        certificate = "other-cert"
        assertEquals(Guidance(R.string.issue_certificate_changed), message { setup().startTv(address, "") })
        certificate = "samsung-cert"
        // The same TV saved twice, once by address and once by hardware address, cannot be told apart.
        store.update { state ->
            val copy = state.rows("devices").single().copyJson().put("id", "second").put("host", "10.0.2.10")
            state.getJSONArray("devices").put(copy)
        }
        assertEquals(Guidance(R.string.issue_address_conflict), message { setup().startTv(address, "") })
    }

    @Test
    fun aSmartCastDeviceSavedAtTheSameAddressIsLeftAlone() {
        store.update { state ->
            val bar = json("id" to "bar", "kind" to "soundbar", "host" to address, "pin" to "p")
            state.put("devices", org.json.JSONArray().put(bar))
        }
        val id = pair()
        val rows = store.snapshot().rows("devices")
        assertEquals(listOf("bar", id), rows.map { it.string("id") })
        assertEquals("p", rows[0].string("pin"))
    }

    @Test
    fun aCancelledOrExpiredGrantCannotSaveOrReplaceANewPairing() {
        var now = 1L
        val wizard = DeviceSetup(net, store) { now }
        val refused = Guidance(R.string.samsung_unanswered)
        answer = { wizard.cancelSamsung(); "late" }
        assertEquals(refused, message { pair(wizard) })
        answer = { "granted" }
        val first = wizard.awaitSamsung(wizard.startTv(address, "").session)
        wizard.cancelSamsung()
        assertEquals(refused, message { wizard.saveSamsung(first) })
        val second = wizard.awaitSamsung(wizard.startTv(address, "").session)
        now += 60_001
        assertEquals(refused, message { wizard.saveSamsung(second) })
        val expired = wizard.startTv(address, "")
        now += 60_001
        assertEquals(refused, message { wizard.awaitSamsung(expired.session) })
        assertTrue(store.snapshot().rows("devices").isEmpty())
        val current = wizard.awaitSamsung(wizard.startTv(address, "").session)
        assertEquals(refused, message { wizard.saveSamsung(first) })
        wizard.saveSamsung(current)
        assertEquals(refused, message { wizard.saveSamsung(current) })
        assertEquals("granted", store.snapshot().rows("devices").single().string("auth"))
    }

    @Test
    fun cancellingEndsTheWaitThroughTheTvConnection() {
        val wizard = setup()
        val prompt = wizard.startTv(address, "")
        wizard.cancelTv(prompt.session)
        assertEquals(1, cancelled)
        assertEquals(Guidance(R.string.samsung_unanswered), message { wizard.awaitSamsung(prompt.session) })
        wizard.startTv(address, "")
        wizard.close()
        assertEquals(2, cancelled)
    }
}
