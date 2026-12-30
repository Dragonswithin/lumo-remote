/**
 * Verifies rediscovery of a moved, paired TV and identity checks against a simulated LAN.
 * Synchronous JVM tests with private in-memory files only. Unexpected requests, stale writes
 * and disclosure of a pairing to an unverified address fail the test.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TvReconnectTest {
    private val wifi = "10.0.2.2"
    private val wired = "10.0.2.3"
    private val other = "10.0.2.4"
    private val display = SetupDisplay()
    private val file = MemoryFile()
    private fun load() = DeviceStore(file, { "phone" }, { null }, {})
    private val store = load()
    private val id = DeviceSetup(display, store) { 1L }.run {
        finishTv(startTv(wifi, "").session, "0123")
    }
    private var active = true
    private var announced = listOf(wired)
    private var discoveries = 0
    private var afterInfo: () -> Unit = {}
    private var afterInputs: () -> Unit = {}
    private val inspected = mutableListOf<String>()
    private val authorized = mutableListOf<String>()
    private val numbers = mutableMapOf(wired to "fixture")
    private var certificate = display.pin
    private var root = "tv_settings"
    private val net = object : SetupNetwork by display {
        override fun discover(
            type: WifiDevice,
            budget: DiscoveryBudget,
            heard: (List<DiscoveredDevice>) -> Unit,
        ): List<DiscoveredDevice> {
            discoveries++
            assertEquals(WifiDevice.TV, type)
            return announced.map { DiscoveredDevice(it, "Display") }
        }

        override fun exchange(device: Endpoint, method: String, path: String, body: JSONObject?): DeviceReply {
            assertTrue(isLanIpv4(device.host))
            assertEquals(display.pin, device.pin)
            assertEquals("GET", method)
            assertNull(body)
            if (path == INFO) {
                inspected += device.host
                if (device.auth != null) assertEquals(wifi, device.host)
                val number = numbers[device.host] ?: throw IOException()
                afterInfo()
                val info = json(
                    "SETTINGS_ROOT" to root, "SYSTEM_INFO" to json("SERIAL_NUMBER" to number),
                    "MODEL_NAME" to "Display",
                )
                return DeviceReply(json("ITEMS" to JSONArray().put(json("VALUE" to info))), certificate)
            }
            assertEquals(INPUT + "s", path)
            assertEquals("fixture", numbers[device.host])
            assertEquals("fixture-token", device.auth)
            assertEquals(display.pin, certificate)
            authorized += device.host
            afterInputs()
            return display.exchange(device, method, path, body)
        }
    }

    private fun reconnect(host: String = wifi) = net.reconnectDevice(store, id, host, id) { active }

    @Test
    fun wifiToEthernetAndBackChangesOnlyTheHostAndSurvivesRestart() {
        store.update { state ->
            selectedDeviceRecord(state, id).put(POWER_ON_OPEN, true).put("screen_off_input", "hdmi1")
            state.put("shortcuts", JSONArray().put(json("id" to "example")))
        }
        val expected = store.snapshot()
        announced = listOf(wifi, "192.0.2.1", "example.invalid", other, wired, wired)
        numbers[other] = "another-serial"
        assertEquals(wired, reconnect())
        assertEquals(listOf(other, wired), inspected)
        assertEquals(listOf(wired), authorized)
        selectedDeviceRecord(expected, id).put("host", wired)
        assertEquals(expected.toString(), load().snapshot().toString())
        numbers.remove(wired)
        numbers[wifi] = "fixture"
        assertEquals(wifi, reconnect(wired))
        selectedDeviceRecord(expected, id).put("host", wifi)
        assertEquals(expected.toString(), load().snapshot().toString())
        assertEquals(listOf(wired, wifi), authorized)
    }

    /** Every network path takes its address from this function. Linux connects 0.0.0.0 to itself. */
    @Test
    fun aTvWithoutANetworkAddressIsNeverConnectedOverTheNetwork() {
        for (host in listOf(NO_ADDRESS, "127.0.0.1"))
            assertThrows(ConnectionProblem::class.java) { networkAddress(host) }
        assertEquals(wired, networkAddress(wired).hostAddress)
    }

    @Test
    fun aTvSetUpWithoutWifiGetsItsAddressOnlyFromItsOwnCertificateAndSerial() {
        store.update { selectedDeviceRecord(it, id).put("host", NO_ADDRESS) }
        announced = listOf(other, wired)
        numbers[other] = "another-serial"
        assertEquals(wired, reconnect(NO_ADDRESS))
        assertEquals(listOf(wired), authorized)
        assertEquals(wired, load().snapshot().rows("devices").single().getString("host"))
    }

    @Test
    fun sameModelWrongSerialCertificateOrDeviceTypeNeverGetsPairingData() {
        val expected = store.snapshot().toString()
        for (number in listOf("another", "", "unknown")) {
            numbers[wired] = number
            assertNull(reconnect())
        }
        numbers[wired] = "fixture"
        certificate = "untrusted"
        assertNull(reconnect())
        certificate = display.pin
        root = "audio_settings"
        assertNull(reconnect())
        assertTrue(authorized.isEmpty())
        assertEquals(expected, store.snapshot().toString())
    }

    @Test
    fun unavailableOldOrAmbiguousAdvertisementsCannotMoveTheRemote() {
        val expected = store.snapshot().toString()
        announced = listOf(wifi, other)
        assertNull(reconnect())
        numbers[other] = "fixture"
        announced = listOf(other, wired)
        assertNull(reconnect())
        announced = emptyList()
        assertNull(reconnect())
        assertTrue(authorized.isEmpty())
        assertEquals(expected, store.snapshot().toString())
    }

    @Test
    fun anAddressAlreadyUsedByAnotherRemoteIsSkipped() {
        store.update { state ->
            val second = selectedDeviceRecord(state, id).copyJson()
                .put("id", "second").put("serial", "another").put("host", wired)
            state.getJSONArray("devices").put(second)
        }
        assertNull(reconnect())
        assertTrue(inspected.isEmpty())
        assertTrue(authorized.isEmpty())
    }

    @Test
    fun cancelledOrReplacedPairingStopsBeforeAuthentication() {
        active = false
        assertNull(reconnect())
        active = true
        assertNull(reconnect(other))
        assertEquals(0, discoveries)
        afterInfo = { active = false }
        assertNull(reconnect())
        active = true
        afterInfo = { store.update { selectedDeviceRecord(it, id).put(BACKUP_PAIR, uid()) } }
        assertNull(reconnect())
        afterInfo = { store.update { it.put("selected", "all") } }
        assertNull(reconnect())
        assertTrue(authorized.isEmpty())
        assertEquals(wifi, store.snapshot().rows("devices").single().string("host"))
    }

    @Test
    fun cancellingInsideDiscoveryDiscardsEvenAnAlreadyResolvedAddress() {
        val earlier = store.snapshot().toString()
        val searching = object : SetupNetwork by net {
            override fun discover(
                type: WifiDevice,
                budget: DiscoveryBudget,
                heard: (List<DiscoveredDevice>) -> Unit,
            ): List<DiscoveredDevice> {
                assertTrue(budget.current())
                active = false
                assertFalse(budget.current())
                return listOf(DiscoveredDevice(wired, "Display"))
            }
        }
        assertNull(searching.reconnectDevice(store, id, wifi, id) { active })
        assertTrue(authorized.isEmpty())
        assertTrue(inspected.isEmpty())
        assertEquals(earlier, load().snapshot().toString())
        active = true
        assertEquals(wired, reconnect())
    }

    @Test
    fun expiredAuthorizationFailedSaveOrLateReplyKeepsOriginalAddress() {
        val expected = store.snapshot().toString()
        display.authenticate = false
        assertThrows(RemoteException::class.java) { reconnect() }
        display.authenticate = true
        file.fail = true
        assertThrows(IOException::class.java) { reconnect() }
        file.fail = false
        afterInputs = { active = false }
        assertNull(reconnect())
        assertEquals(expected, store.snapshot().toString())
        assertEquals(expected, load().snapshot().toString())
    }

    @Test
    fun legacyPairingLearnsSerialOnlyAtThePinnedAddressWithWorkingAuthorization() {
        for (number in listOf("000000", "unknown", "N/A", "", "x\u0001")) {
            store.update { selectedDeviceRecord(it, id).put("serial", number) }
            assertNull(reconnect())
        }
        assertEquals(0, discoveries)
        store.update { selectedDeviceRecord(it, id).remove("serial") }
        numbers[wifi] = "fixture"
        display.authenticate = false
        assertThrows(RemoteException::class.java) { net.identify(store, id) }
        assertTrue(publicDevices(store.snapshot()).current!!.needsIdentity)
        display.authenticate = true
        assertFalse(net.identify(store, id).current!!.needsIdentity)
        assertEquals("fixture", selectedDeviceRecord(load().snapshot(), id).string("serial"))
        assertEquals(wired, reconnect())
    }
}
