/**
 * Checks the first-contact budget for already paired TVs with synthetic LAN replies.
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

    @Test
    fun stockSmartCastIsCheckedOnceUntilRepaired() {
        repeat(5) { assertFalse(discovery.check(pair, network).lumo) }
        assertEquals(0, requests)
        assertEquals(1, about)
        lumo = true
        val next = BluetoothPairing(tv, "two", null)
        repeat(3) {
            val state = discovery.check(next, network)
            assertTrue(state.lumo)
            assertEquals(BluetoothStatus.UNSUPPORTED, state.status)
        }
        assertEquals(1, requests)
    }

    @Test
    fun tvMenuSwitchIsRecheckedWithoutOptingInThePhone() {
        lumo = true
        offered = true
        assertEquals(BluetoothStatus.TV_OFF, discovery.check(pair, network).status)
        switchedOn = true
        val state = discovery.check(pair, network)
        assertEquals(BluetoothStatus.READY, state.status)
        assertFalse(state.enabled)
        assertEquals(2, requests)
        assertEquals(1, about)
    }
}
