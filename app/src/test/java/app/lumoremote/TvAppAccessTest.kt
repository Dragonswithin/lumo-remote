/**
 * Exercises per-TV app restrictions, delayed observations and the read-only setup probe on the JVM.
 * Simulated transport and DeviceStore use memory only. Unavailable values must never clear a block.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class TvAppAccessTest {
    private val file = MemoryFile()

    private fun open() = DeviceStore(file, { "fixture" }, { null }, {})

    private val store = open()
    private var read: (String) -> Any? = { false }
    private val checks = mutableListOf<String>()
    private val transport = DeviceTransport { peer, method, path, body ->
        assertEquals("GET", method)
        assertEquals("/menu_native/dynamic/tv_settings/cast/tos_accepted", path)
        assertNull(body)
        assertNotNull(peer.pin)
        assertNotNull(peer.auth)
        checks.add(peer.host)
        val item = read(peer.host)?.let { json("VALUE" to it) } ?: json()
        DeviceReply(json("ITEMS" to JSONArray().put(item)), "fixture")
    }
    private val access = TvAppAccess(store, transport)

    private fun add(host: String, kind: String = "tv") =
        store.update { remember(it, kind, json("host" to host, "pin" to "p", "auth" to "test")) }

    private fun pending(id: String) =
        publicDevices(open().snapshot()).devices.single { it.id == id }.termsPending

    @Test
    fun launchesCheckTheLiveTvAndRespectTheLastKnownRestriction() {
        val id = add("first")
        read = { null }
        assertNull(access.launchBlock(id))
        read = { false }
        assertEquals(Guidance(R.string.tv_terms_required), access.launchBlock(id))
        read = { throw IOException() }
        assertEquals(Guidance(R.string.tv_terms_required), access.launchBlock(id))
        read = { true }
        assertNull(access.launchBlock(id))
        assertEquals(4, checks.size)
    }

    @Test
    fun overBluetoothNoTermsAreReadAndTheSavedRestrictionStays() {
        val id = add("first")
        var radio = true
        val access = TvAppAccess(store, transport) { radio }
        assertEquals(TvTerms.UNKNOWN, access.check(id))
        assertNull(access.launchBlock(id))
        assertTrue(checks.isEmpty())

        radio = false
        assertEquals(TvTerms.PENDING, access.check(id))
        radio = true
        assertEquals(Guidance(R.string.tv_terms_required), access.launchBlock(id))
        assertEquals(listOf("first"), checks)
    }

    @Test
    fun termsCannotBeWrittenEvenIfFirmwareAdvertisesAnEditableList() {
        val menus = Menus(access.device(add("first")), "tv")
        val item = json("TYPE" to "T_LIST_V1", "ELEMENTS" to JSONArray(listOf("Off", "On")))
        val setting = AdvertisedSetting(item, item)
        val entry = checkNotNull(menus.describe("cast", "tos_accepted", setting))
        assertFalse(entry.enabled)
        assertTrue(entry.fixed)
        assertThrows(IllegalArgumentException::class.java) {
            menus.change("cast", "tos_accepted", "On", setting)
        }
        assertTrue(checks.isEmpty())
    }

    @Test
    fun readOnlyCheckRecognizesKnownWireTypes() {
        val id = add("first")
        val device = access.device(id)
        for (raw in listOf(false, "  FALSE ", 0, "No", "off", "not accepted")) {
            read = { raw }
            assertEquals(TvTerms.PENDING, device.readTvTerms())
        }
        for (raw in listOf(true, " True ", 1, "Yes", "ON", "accepted")) {
            read = { raw }
            assertEquals(TvTerms.ACCEPTED, device.readTvTerms())
        }
        for (raw in listOf(null, "", "not supported", 2, json())) {
            read = { raw }
            assertEquals(TvTerms.UNKNOWN, device.readTvTerms())
        }
        assertFalse(pending(id))
    }

    @Test
    fun legacyTvWorksWithoutAnAnswerAndUnknownDoesNotEraseAKnownBlock() {
        val id = add("first")
        read = { throw IOException() }
        assertEquals(TvTerms.UNKNOWN, access.check(id))
        assertFalse(pending(id))
        read = { false }
        assertEquals(TvTerms.PENDING, access.check(id))
        assertTrue(pending(id))
        file.fail = true
        assertEquals(TvTerms.PENDING, access.check(id))
        read = { null }
        assertEquals(TvTerms.UNKNOWN, access.check(id))
        assertTrue(pending(id))
        read = { true }
        assertThrows(IOException::class.java) { access.check(id) }
        assertTrue(pending(id))
        file.fail = false
        assertEquals(TvTerms.ACCEPTED, access.check(id))
        assertFalse(pending(id))
    }

    @Test
    fun checksAffectOnlyTheSpecifiedTvEvenWhenAnotherDeviceIsSelected() {
        val first = add("first")
        val second = add("second")
        val bar = add("soundbar", "soundbar")
        read = { it == "second" }
        access.check(first)
        access.check(second)
        assertTrue(pending(first))
        assertFalse(pending(second))
        assertFalse(pending(bar))
        assertEquals(bar, publicDevices(store.snapshot()).selected)
        assertThrows(IllegalStateException::class.java) { access.check(bar) }
        assertThrows(IllegalStateException::class.java) { access.check("all") }
        assertEquals(listOf("first", "second"), checks)
        store.update { removeDevice(it, first) }
        assertThrows(IllegalStateException::class.java) { access.device(first) }
        assertFalse(pending(add("first")))
    }

    @Test
    fun aReplyFromARemovedTvCannotBlockItsReplacement() {
        val id = add("first")
        read = {
            store.update { removeDevice(it, id) }
            add("first")
            false
        }
        assertThrows(IllegalStateException::class.java) { access.check(id) }
        assertFalse(publicDevices(store.snapshot()).devices.single().termsPending)
    }

    @Test
    fun onlyPositiveAcceptanceClearsTheFlagOnAnExistingPairing() {
        val row = json()
        row.recordTvTerms(TvTerms.PENDING)
        row.recordTvTerms(TvTerms.UNKNOWN)
        assertTrue(row.getBoolean(TV_TERMS_PENDING))
        row.recordTvTerms(TvTerms.ACCEPTED)
        assertFalse(row.has(TV_TERMS_PENDING))
    }

    @Test
    fun localSwitchIsPerTvAndIndependentOfAcceptanceAndSavedShortcuts() {
        val first = add("first")
        assertTrue(publicDevices(store.snapshot()).activeTv!!.appsAllowed)
        store.update {
            it.put("home_app", "saved")
            it.put("shortcuts", JSONArray().put(json("app" to "saved")))
        }
        val off = access.setEnabled(first, false).activeTv!!
        assertFalse(off.appsEnabled)
        assertFalse(off.appsAllowed)
        assertFalse(off.termsPending)
        assertEquals(Guidance(R.string.tv_apps_paused), access.launchBlock(first))
        assertTrue(checks.isEmpty())
        val second = add("second")
        val saved = open().snapshot()
        val roster = publicDevices(saved)
        assertEquals(second, roster.activeTv!!.id)
        assertTrue(roster.activeTv!!.appsAllowed)
        assertFalse(roster.devices.single { it.id == first }.appsEnabled)
        assertEquals("saved", saved.string("home_app"))
        assertEquals("saved", saved.rows("shortcuts").single().string("app"))
        assertThrows(IllegalArgumentException::class.java) { access.setEnabled(first, true) }
        store.update { selectDevice(it, first) }
        access.check(first)
        val enabled = access.setEnabled(first, true).activeTv!!
        assertTrue(enabled.termsPending)
        assertTrue(enabled.appsEnabled)
        assertFalse(enabled.appsAllowed)
        read = { true }
        assertNull(access.launchBlock(first))
        assertTrue(publicDevices(open().snapshot()).activeTv!!.appsAllowed)
        assertFalse(open().snapshot().rows("devices").first().has(TV_APPS_ENABLED))
    }

    @Test
    fun aNewTvStartsWithTvAppsOffAndSmartCastHomeUntilTheyAreAllowed() {
        val id = add("new")
        store.update { state -> state.rows("devices").first { it.string("id") == id }.startWithTvAppsOff() }
        val fresh = publicDevices(open().snapshot()).activeTv!!
        assertFalse(fresh.appsAllowed)
        assertEquals("", fresh.homeInput)
        assertNull(fresh.returnInput)
        val allowed = access.setEnabled(id, true).activeTv!!
        assertTrue(allowed.appsAllowed)
        assertNull(allowed.homeInput)
        val waiting = json(TV_TERMS_PENDING to true)
        waiting.startWithTvAppsOff()
        assertNull(waiting.effectiveHomeInput())
    }

    @Test
    fun onlySelectedPairedTvsCanChangeTheSwitchAndFailedSavesDoNotUpdateIt() {
        val first = add("first")
        file.fail = true
        assertThrows(IOException::class.java) { access.setEnabled(first, false) }
        file.fail = false
        assertTrue(publicDevices(store.snapshot()).activeTv!!.appsEnabled)
        val bar = add("speaker", "soundbar")
        assertThrows(IllegalStateException::class.java) { access.setEnabled(bar, false) }
        store.saveGroupVisible(true)
        store.update { selectDevice(it, "all") }
        assertThrows(IllegalStateException::class.java) { access.setEnabled("all", false) }
        assertThrows(IllegalArgumentException::class.java) { access.setEnabled(first, false) }
        store.update { selectDevice(it, first) }
        access.setEnabled(first, false)
        store.update { removeDevice(it, first) }
        assertThrows(IllegalArgumentException::class.java) { access.setEnabled(first, true) }
        add("first")
        assertTrue(publicDevices(open().snapshot()).activeTv!!.appsAllowed)
        assertTrue(checks.isEmpty())
    }

    @Test
    fun switchingOffDuringTermsCheckStillBlocksTheLaunch() {
        val id = add("first")
        read = {
            access.setEnabled(id, false)
            true
        }
        assertEquals(Guidance(R.string.tv_apps_paused), access.launchBlock(id))
        assertFalse(publicDevices(open().snapshot()).activeTv!!.appsAllowed)
        assertFalse(pending(id))
    }
}
