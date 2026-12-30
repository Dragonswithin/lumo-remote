/**
 * Checks stock detection, Settings lifetime and TV switch changes with synthetic LAN replies.
 * No disk or radio use. Requests outside the advertised contract fail the test.
 */
package app.lumoremote

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class BluetoothDiscoveryTest {
    private val tv = PairedDevice("fixture", "tv", "", Endpoint("192.168.3.4", 7345, "pin", "auth"))
    private val pair = BluetoothPairing(tv, "one", null)
    private val discovery = BluetoothDiscovery()
    private val visit = BluetoothVisit(tv.id)
    private var requests = 0
    private var about = 0
    private var offered = false
    private var switchedOn = false
    private var lumo = false
    private val network = DeviceTransport { peer, method, path, _ ->
        assertEquals(tv.endpoint, peer)
        assertEquals("GET", method)
        val data = when (path) {
            BLUETOOTH_PATH -> {
                requests++
                if (!offered) throw RemoteException("Missing", "URI_NOT_FOUND")
                val item = if (switchedOn) BluetoothAddress("CD:04:08:84:B2:F2", 221).item()
                else json("ENABLED" to false)
                json("ITEM" to item)
            }
            "/menu_native/dynamic/tv_settings/$TV_INFORMATION" -> {
                about++
                val rows = JSONArray()
                if (lumo) rows.put(json("CNAME" to TV_SOFTWARE, "VALUE" to LUMO_TV))
                json("ITEMS" to rows)
            }
            else -> error("Unexpected request")
        }
        DeviceReply(data, "pin")
    }

    private fun open(visible: BluetoothVisit = visit): BluetoothDiscovery.Opening {
        visible.showSettings(true)
        return checkNotNull(visible.settings)
    }

    private fun checkOffer(pairing: BluetoothPairing = pair) = discovery.check(pairing, network, open())

    @Test
    fun stockSmartCastIsCheckedOnceUntilRepaired() {
        repeat(5) {
            assertFalse(checkOffer().lumo)
            visit.showSettings(false)
        }
        assertEquals(0, requests)
        assertEquals(1, about)
        lumo = true
        val next = BluetoothPairing(tv, "two", null)
        repeat(3) {
            val state = checkOffer(next)
            assertTrue(state.lumo)
            assertEquals(BluetoothStatus.UNSUPPORTED, state.status)
        }
        assertEquals(1, requests)
        assertEquals(2, about)
    }

    @Test
    fun updatedTvIsDiscoveredOnReopeningSettingsWithoutPairingAgain() {
        lumo = true
        repeat(3) { assertEquals(BluetoothStatus.UNSUPPORTED, checkOffer().status) }
        assertEquals(1, requests)
        offered = true
        assertEquals(BluetoothStatus.UNSUPPORTED, checkOffer().status)
        assertEquals(1, requests)
        visit.showSettings(false)
        assertNull(visit.settings)
        assertEquals(BluetoothStatus.TV_OFF, checkOffer().status)
        assertEquals(2, requests)
        assertEquals(1, about)
        visit.showSettings(false)
        offered = false
        repeat(3) { assertEquals(BluetoothStatus.UNSUPPORTED, checkOffer().status) }
        assertEquals(3, requests)
    }

    @Test
    fun lateMissingReplyCannotHideTheOfferInARecreatedActivity() {
        lumo = true
        val old = open()
        val recreated = BluetoothVisit(tv.id)
        val delayed = DeviceTransport { peer, method, path, body ->
            if (path != BLUETOOTH_PATH) network.exchange(peer, method, path, body)
            else {
                visit.ended = true
                offered = true
                switchedOn = true
                val state = discovery.check(pair, network, open(recreated))
                assertEquals(BluetoothStatus.READY, state.status)
                throw RemoteException("Missing", "URI_NOT_FOUND")
            }
        }
        assertEquals(BluetoothStatus.UNSUPPORTED, discovery.check(pair, delayed, old).status)
        assertEquals(BluetoothStatus.READY, recreated.settings?.status)
        assertEquals(BluetoothStatus.READY, discovery.check(pair, network, open(recreated)).status)
        assertEquals(2, requests)
        assertEquals(1, about)
    }

    @Test
    fun tvMenuSwitchIsRecheckedWithoutOptingInThePhone() {
        lumo = true
        offered = true
        assertEquals(BluetoothStatus.TV_OFF, checkOffer().status)
        switchedOn = true
        val state = checkOffer()
        assertEquals(BluetoothStatus.READY, state.status)
        assertFalse(state.enabled)
        switchedOn = false
        assertEquals(BluetoothStatus.TV_OFF, checkOffer().status)
        assertEquals(3, requests)
        assertEquals(1, about)
    }
}
