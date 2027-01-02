/**
 * Tests Samsung pins, token renewal and separation from SmartCast settings at the DeviceStore boundary.
 * Synchronous JVM tests use only a private in-memory file. JUnit reports failures.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SamsungPinsTest {
    private val file = MemoryFile()
    private fun load() = DeviceStore(file, { "phone" }, { null }, {})
    private val store = load()
    private val browser = SamsungApp("org.example.browser", "Browser", false)
    private val video = SamsungApp("11", "Film", true)

    init {
        store.update { state ->
            for ((index, id) in listOf("first", "second", "old").withIndex()) {
                val row = json(
                    "id" to id,
                    "kind" to "tv",
                    "host" to "10.0.2.${index + 5}",
                    "port" to if (id == "old") 7345 else 8002,
                    "pin" to "cert",
                    "auth" to "key",
                )
                if (id != "old") row.put("maker", "samsung")
                state.getJSONArray("devices").put(row)
            }
            state.put("selected", "first").put("shortcuts", JSONArray().put(json("app" to "11")))
        }
    }

    @Test
    fun wakeAddressesArePrivateToTheSelectedSamsungAndIgnoredOnSmartCast() {
        store.saveSamsungWake("first", "02005e1000ff")
        store.update { it.put("selected", "second") }
        assertEquals("", store.snapshot().samsungWakeMac("second"))
        assertThrows(Exception::class.java) { store.saveSamsungWake("first", null) }
        store.update {
            it.put("selected", "old")
            it.rows("devices").last().put(SAMSUNG_WAKE_MAC, "02:00:5e:10:00:01")
        }
        assertNull(publicDevices(store.snapshot()).current!!.samsungWake)
        assertTrue(publicDevices(store.snapshot()).current!!.canEditPowerOnOpen)
        assertEquals("", store.snapshot().samsungWakeMac("old"))
        assertThrows(Exception::class.java) { store.saveSamsungWake("old", "02005e1000ff") }
        assertThrows(Exception::class.java) { store.allowSamsungWake("old", true) }
        assertEquals("02:00:5e:10:00:ff", store.snapshot().samsungWakeMac("first"))
    }

    @Test
    fun eachTvKeepsItsOwnPinsWithoutChangingTheOtherRemotes() {
        val before = store.snapshot()
        assertTrue(store.samsungPins("first").isEmpty())
        store.saveSamsungPin("first", browser, true)
        store.saveSamsungPin("first", browser, true)
        store.saveSamsungPin("first", video, true)
        assertEquals(listOf(browser, video), load().samsungPins("first"))
        store.update { it.put("selected", "second") }
        assertTrue(store.samsungPins("second").isEmpty())
        assertThrows(Exception::class.java) { store.saveSamsungPin("first", browser, false) }
        store.update { it.put("selected", "old") }
        assertThrows(Exception::class.java) { store.saveSamsungPin("old", video, true) }
        assertThrows(Exception::class.java) { store.samsungPins("old") }
        store.update { it.put("selected", "first") }
        assertEquals(listOf(video), store.saveSamsungPin("first", browser, false))
        assertTrue(store.saveSamsungPin("first", video, false).isEmpty())
        assertEquals(before.toString(), store.snapshot().toString())
    }

    @Test
    fun onlySmartCastTvsUseSoundbarRoutesInputPreferencesAndBackgroundControls() {
        val state = store.snapshot()
        val rows = state.getJSONArray("devices")
        rows.put(json("id" to "bar", "kind" to "soundbar", "host" to "10.0.2.8", "model" to "Audio"))
        val samsung = rows.getJSONObject(0)
        val before = samsung.toString()
        val roster = publicDevices(state)
        assertNull(roster.activeTv)
        assertFalse(roster.monitorPlan(homeAvailable = true, allowed = true, volumeKeys = true).active)
        assertNull(roster.volumeBar)
        assertNull(roster.current!!.volume)
        assertTrue(roster.current!!.powerWith.isEmpty())
        assertFalse(state.activeRemote("bar", "soundbar", "first"))
        assertThrows(Exception::class.java) { saveVolumeRoute(state, "first", VolumeRoute()) }
        assertThrows(Exception::class.java) { returnToLastInput(state, "first", true) }

        selectDevice(state, "old")
        assertEquals("bar", publicDevices(state).volumeBar?.id)
        assertTrue(state.activeRemote("bar", "soundbar", "old"))
        state.put(SHOW_ALL_DEVICES, true)
        state.put("home_app", "11")
        selectDevice(state, "all")
        val group = publicDevices(state)
        assertEquals("old", group.activeTv?.id)
        assertEquals("bar", group.phoneRoute()?.activeBarId)
        assertEquals("11", state.homeApp())
        assertTrue(group.monitorPlan(homeAvailable = true, allowed = true).home)
        retainVolumeRoutes(state)
        removeDevice(state, "bar")
        assertEquals(before, samsung.toString())
    }

    @Test
    fun smartCastSettingsAndInputTrackingCannotChangeASamsungRemote() {
        val before = store.snapshot().toString()
        val apps = TvAppAccess(store, DeviceTransport { _, _, _, _ -> throw AssertionError("Unexpected request") })
        assertThrows(Exception::class.java) { apps.setEnabled("first", false) }
        assertThrows(Exception::class.java) { apps.choices.begin("first") }
        assertThrows(Exception::class.java) { selectedDeviceRecord(store.snapshot(), "first") }
        store.saveScreenOff("first", "hdmi1")
        store.saveLastInput("first", "hdmi1")
        assertNull(store.screenOffInput("first"))
        assertNull(store.lastInput("first"))
        assertNull(store.bluetooth("first"))
        assertEquals(before, store.snapshot().toString())
    }

    @Test
    fun lumoSetupCodeNeverReusesASamsungPairingWithTheSameCertificate() {
        val code = setupCode()
        store.update { it.rows("devices").first().put("pin", code.pin) }
        val original = store.snapshot().rows("devices").first().toString()
        assertNull(store.codeTv(code))
        val roster = store.saveCodeTv(code, CodeTv("token", "Display", "S-4"), "Lumo Remote")
        val added = checkNotNull(roster.current)
        assertTrue(added.smartCast)
        assertFalse(added.hasAddress)
        assertEquals(added.id, store.codeTv(code)?.id)
        assertEquals(original, store.snapshot().rows("devices").first().toString())
    }

    @Test
    fun aSamsungPairingPreservesLegacyJellyfinAliasesButReservesItsOwnAddress() {
        val state = store.snapshot()
        val addresses = JSONArray().put("10.0.2.9").put("10.0.2.5")
        val app = json("jellyfin" to json("addresses" to addresses))
        fun aliases() = JellyfinAddresses(state).forTv(app).getJSONObject("jellyfin").getJSONArray("addresses")

        assertEquals(0, aliases().length())
        selectDevice(state, "old")
        assertEquals(listOf("10.0.2.9"), aliases().values())
        removeDevice(state, "second")
        assertEquals(listOf("10.0.2.9"), aliases().values())
    }

    @Test
    fun legacyPinsAndBackupsFollowOnlyTheSmartCastRemote() {
        store.saveSamsungPin("first", browser, true)
        val state = store.snapshot().put("home_app", "11").put("linked_volume", true)
        val stock = state.rows("devices").last()
        val backup = collectShortcuts(state)
        assertEquals(setOf(BackupProfile.savedIdentity(stock)), backup.pins.keys)
        assertEquals("", state.homeApp())
        removeDevice(state, "second")
        assertTrue(state.getBoolean("linked_volume"))
        selectDevice(state, "old")
        assertEquals("11", state.homeApp())
        assertEquals(backup, collectShortcuts(state))
        removeDevice(state, "old")
        assertFalse(state.has("home_app"))
        assertFalse(state.has("shortcuts"))
        assertTrue(collectShortcuts(state).empty)
        assertEquals(browser.id, state.rows("devices").single().rows("samsung_pins").single().string("id"))
    }

    @Test
    fun rejectsBadPinsAndNeverPublishesAFailedWrite() {
        store.update { state ->
            val data = JSONArray().put(json("id" to "x", "name" to "No type"))
            data.put(json("id" to "../", "name" to "Path", "deep_link" to true))
            state.rows("devices").first().put("samsung_pins", data)
        }
        assertTrue(load().samsungPins("first").isEmpty())
        assertThrows(Exception::class.java) { store.saveSamsungPin("first", video.copy(id = ".."), true) }
        store.saveSamsungPin("first", browser, true)
        file.fail = true
        assertThrows(IOException::class.java) { store.saveSamsungPin("first", video, true) }
        assertEquals(listOf(browser), store.samsungPins("first"))
        assertEquals(listOf(browser), load().samsungPins("first"))
    }

    @Test
    fun pinLimitLeavesTheSavedListIntact() {
        val apps = (1..MAX_PINS).map { video.copy(id = it.toString()) }
        for (app in apps) store.saveSamsungPin("first", app, true)
        val error = assertThrows(Exception::class.java) { store.saveSamsungPin("first", browser, true) }
        assertEquals(Guidance(R.string.issue_pin_limit), error.userMessage())
        assertEquals(apps, load().samsungPins("first"))
    }

    @Test
    fun appLaunchFollowsTokenRenewalButStopsOnMoveSwitchOrPairAgain() {
        val original = PairedDevice.read(store.snapshot().rows("devices").first())
        store.saveSamsungToken(original, "renewed")
        assertEquals("renewed", store.currentSamsung(original, "")?.endpoint?.auth)
        store.update { it.put("selected", "old") }
        assertNull(store.currentSamsung(original, ""))
        store.update { it.put("selected", "first").rows("devices").first().put("host", "10.0.2.10") }
        assertNull(store.currentSamsung(original, ""))
        store.update { it.rows("devices").first().put("host", original.endpoint.host).put(BACKUP_PAIR, "replaced") }
        assertNull(store.currentSamsung(original, ""))
    }

    @Test
    fun aLateTokenCannotReplaceANewerPairing() {
        val first = PairedDevice.read(store.snapshot().rows("devices").first())
        store.saveSamsungToken(first, "renewed")
        assertThrows(Exception::class.java) { store.saveSamsungToken(first, "stale") }
        val stock = PairedDevice.read(store.snapshot().rows("devices").last())
        assertThrows(Exception::class.java) { store.saveSamsungToken(stock, "invalid") }
        assertEquals(listOf("renewed", "key", "key"), load().snapshot().rows("devices").map { it.string("auth") })
    }
}
