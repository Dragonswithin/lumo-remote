/**
 * Drives synthetic pairing sessions, clock changes, and power and storage errors in memory.
 * Synchronous JVM assertions reject writes before a saved, verified TV is on, duplicate pairings
 * and ambiguous serial matches. No hardware or real credentials are involved.
 */
package app.lumoremote

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class PairingRecoveryTest {
    private val display = SetupDisplay()
    private val file = MemoryFile()
    private val store = DeviceStore(file, { "test phone" }, { null }, {})
    private var time = 0L
    private val setup = DeviceSetup(display, store) { time }

    @Test
    fun acceptedPinCanRetrySavingWithoutAnotherPinAfterStorageRecovers() {
        val token = setup.startTv("screen", "").session
        file.fail = true
        assertThrows(IOException::class.java) { setup.finishTv(token, "0123") }
        assertTrue(setup.canRetrySave(token))
        assertThrows(IllegalArgumentException::class.java) { setup.requestNewPin(token) }
        assertEquals(0, display.modeWrites + display.writes)
        assertTrue(store.snapshot().rows("devices").isEmpty())
        file.fail = false
        val id = setup.finishTv(token, "")
        assertFalse(setup.canRetrySave(token))
        assertEquals(id, setup.finishTv(token, ""))
        assertEquals(1, display.paths.count { it == "/pairing/pair" })
        assertEquals(1, publicDevices(store.snapshot()).devices.size)
    }

    @Test
    fun expirationAfterFailedVerificationAllowsFreshChallengeAndDiscardsAcceptedSession() {
        val prompt = setup.startTv("screen", "")
        display.authenticate = false
        assertThrows(RemoteException::class.java) { setup.finishTv(prompt.session, "0123") }
        assertTrue(setup.canRetrySave(prompt.session))
        assertEquals(0, display.modeWrites + display.writes)
        display.authenticate = true
        time = prompt.expiresAt
        assertFalse(setup.canRetrySave(prompt.session))
        assertThrows(IllegalStateException::class.java) { setup.finishTv(prompt.session, "") }
        val next = setup.requestNewPin(prompt.session)
        assertNotEquals(prompt.session, next.session)
        assertThrows(IllegalStateException::class.java) { setup.finishTv(prompt.session, "0123") }
        assertThrows(IllegalArgumentException::class.java) { setup.finishTv(next.session, "") }
        setup.finishTv(next.session, "0123")
        assertEquals(2, display.paths.count { it == "/pairing/pair" })
        assertEquals(1, publicDevices(store.snapshot()).devices.size)
    }

    @Test
    fun unknownOffAndFailedPowerReadDeferAllChangesUntilAnExplicitRetry() {
        for (power in listOf(0, 9, null)) {
            val tv = SetupDisplay().apply {
                this.power = power
                if (power == null) powerRead = { throw IOException() }
            }
            val state = DeviceStore(MemoryFile(), { "phone" }, { null }, {})
            val wizard = DeviceSetup(tv, state) { time }
            val id = wizard.finishTv(wizard.startTv("screen", "").session, "0123")
            assertEquals(0, tv.writes + tv.modeWrites)
            assertTrue(publicDevices(state.snapshot()).activeTv?.privacy?.deferred == true)
            val epoch = selectedDeviceRecord(state.snapshot(), id).string(BACKUP_PAIR)
            tv.powerRead = {}
            tv.power = 1
            assertThrows(IllegalArgumentException::class.java) {
                applySetupDefaults(state, tv, id, epoch) { false }
            }
            assertEquals(0, tv.writes + tv.modeWrites)
            applySetupDefaults(state, tv, id, epoch) { true }
            assertEquals(1, tv.modeWrites)
            assertEquals(1, tv.writes)
            val confirmed = checkNotNull(publicDevices(state.snapshot()).activeTv?.privacy)
            assertFalse(confirmed.deferred)
            assertEquals(QuickStartState.VERIFIED, confirmed.quickStart)
            assertEquals(1, confirmed.confirmed)
            assertThrows(IllegalArgumentException::class.java) {
                applySetupDefaults(state, tv, id, epoch) { true }
            }
        }
    }

    @Test
    fun losingPowerBeforeAWriteOrLosingTheFinalStatusSaveLeavesAVerifiedRetry() {
        for (dropPower in listOf(true, false)) {
            val tv = SetupDisplay()
            val disk = MemoryFile()
            val state = DeviceStore(disk, { "phone" }, { null }, {})
            val wizard = DeviceSetup(tv, state) { time }
            var reads = 0
            tv.powerRead = {
                ++reads
                if (dropPower && reads > 1) tv.power = 0
                if (!dropPower) disk.fail = true
            }
            val id = wizard.finishTv(wizard.startTv("screen", "").session, "0123")
            val expected = if (dropPower) 0 else 1
            assertEquals(expected, tv.modeWrites)
            assertEquals(expected, tv.writes)
            disk.fail = false
            val reopened = DeviceStore(disk, { "phone" }, { null }, {})
            assertTrue(publicDevices(reopened.snapshot()).current?.privacy?.deferred == true)
            tv.powerRead = {}
            tv.power = 1
            applySetupDefaults(reopened, tv, id, checkNotNull(reopened.tvEpoch(id))) { true }
            assertTrue(publicDevices(reopened.snapshot()).current?.privacy?.deferred == false)
            assertEquals(1, tv.modeWrites)
            assertEquals(1, tv.writes)
            assertEquals(1, tv.paths.count { it == "/pairing/pair" })
        }
    }

    @Test
    fun repeatPairingNeverChangesDeliberateEcoPrivacyOrTvAppChoices() {
        fun pair() = setup.finishTv(setup.startTv("screen", "").session, "0123")
        val id = pair()
        assertFalse(publicDevices(store.snapshot()).activeTv!!.appsEnabled)
        TvAppAccess(store, display).setEnabled(id, true)
        display.powerMode = "Eco Mode"
        display.viewing = "On"
        assertEquals(id, pair())
        assertTrue(publicDevices(store.snapshot()).activeTv!!.appsEnabled)
        assertEquals("Eco Mode", display.powerMode)
        assertEquals("On", display.viewing)
        assertEquals(1, display.writes)
        assertEquals(1, display.modeWrites)
    }

    @Test
    fun placeholdersNeverMergeIndependentDevicesOrBypassSameAddressTrust() {
        for (value in listOf("0000", "Unknown", "n/a", "none", "null", "")) {
            val state = json("devices" to org.json.JSONArray())
            fun add(host: String, pin: String, number: String) =
                remember(state, "tv", json("host" to host, "pin" to pin, "serial" to number))
            val a = add("first", "first-pin", value)
            assertNotEquals(a, add("second", "second-pin", value))
            assertThrows(IllegalArgumentException::class.java) { add("first", "other-pin", value) }
            assertEquals(a, add("first", "first-pin", "real"))
            assertEquals(a, add("moved", "first-pin", "real"))
            assertThrows(IllegalArgumentException::class.java) { add("again", "other-pin", "real") }
            assertEquals(2, publicDevices(state).devices.size)
        }
    }

    @Test
    fun savedPlaceholderCanBeEnrichedFromAStableNestedReading() {
        val id = setup.finishTv(setup.startTv("screen", "").session, "0123")
        store.update { selectedDeviceRecord(it, id).put("serial", "0000") }
        display.info.put("SERIAL_NUMBER", "unknown")
            .put("SYSTEM_INFO", json("SERIAL_NUMBER" to "verified"))
        assertTrue(checkNotNull(publicDevices(store.snapshot()).current).needsIdentity)
        assertFalse(checkNotNull(display.identify(store, id).current).needsIdentity)
        assertEquals("verified", selectedDeviceRecord(store.snapshot(), id).savedSerial())
    }
}
