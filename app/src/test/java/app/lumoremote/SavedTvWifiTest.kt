/**
 * Exercises paired TV Wi-Fi moves on the JVM using a simulated LAN and in-memory store.
 * No external devices, files or real credentials. Protocol violations fail the test.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SavedTvWifiTest {
    private val old = "10.0.2.2"
    private val next = "10.0.2.3"
    private val display = SetupDisplay()
    private val store = DeviceStore(MemoryFile(), { "phone" }, { null }, {})
    private var clock = 1L
    private val id =
        DeviceSetup(display, store) { clock }.run {
            finishTv(startTv(old, "Display").session, "0123")
        }
    private var address = old
    private var ssid = "Original"
    private var serial = "fixture"
    private var pin = display.pin
    private var connected = true
    private val writes = mutableListOf<String>()
    private val network =
        object : SetupNetwork by display {
            override fun discover(
                type: WifiDevice,
                budget: DiscoveryBudget,
                heard: (List<DiscoveredDevice>) -> Unit,
            ): List<DiscoveredDevice> {
                assertEquals(WifiDevice.TV, type)
                return listOf(
                    DiscoveredDevice("192.0.2.4", "Off LAN"),
                    DiscoveredDevice(next, "Display"),
                )
            }

            override fun exchange(
                device: Endpoint,
                method: String,
                path: String,
                body: JSONObject?,
            ): DeviceReply {
                assertEquals(display.pin, device.pin)
                assertTrue(isLanIpv4(device.host))
                fun reply(item: JSONObject) =
                    DeviceReply(json("ITEMS" to JSONArray().put(item)), pin)
                if (path == INFO) {
                    assertNull(device.auth)
                    if (device.host != address) throw IOException()
                    val info = json("SETTINGS_ROOT" to "tv_settings", "SERIAL_NUMBER" to serial)
                    return reply(json("VALUE" to info))
                }
                if (device.host != address) throw IOException("Old address disconnected")
                assertEquals("fixture-token", device.auth)
                assertTrue(path.startsWith("/menu_native/dynamic/tv_settings/network/"))
                val name = path.substringAfterLast('/')
                if (method == "PUT") {
                    writes.add(name)
                    if (name == "current_access_point")
                        assertEquals("New", body!!.rows("VALUE").single().string("NAME"))
                    if (name == "set_wifi_password") {
                        assertEquals("example-only", body!!.string("VALUE"))
                        address = next
                        throw IOException("Link dropped during the switch")
                    }
                }
                val value =
                    when (name) {
                        "wireless_access_points" -> JSONArray().put(json("NAME" to "New", "EM" to "WPA2"))
                        "connection_type" -> "Wireless"
                        "connection_status" -> if (connected) "Connected" else "Disconnected"
                        "current_ssid_name" -> ssid
                        else -> 1
                    }
                return reply(
                    json("CNAME" to name, "HASHVAL" to 7, "TYPE" to "T_ACTION_V1", "VALUE" to value)
                )
            }
        }
    private val setup = DeviceSetup(network, store) { clock }

    @Test
    fun switchAndRediscoverChangesOnlyTheAddressAfterVerification() {
        store.update { it.rows("devices").single().put("show_channels", true) }
        val original = store.snapshot()
        val token = setup.openSavedTvWifi(id)
        assertEquals(listOf(HomeNetwork("New", WifiSecurity.SECURED)), setup.scanNetworks(token))
        assertEquals(listOf("start_ap_search", "stop_ap_search"), writes)
        setup.joinNetwork(token, "New", "example-only")
        assertEquals(1, writes.count { it == "set_wifi_password" })
        fun verify() = setup.verifyDevice(token, "", true)
        assertThrows(IllegalArgumentException::class.java) { verify() }
        ssid = "New"
        connected = false
        assertThrows(IllegalArgumentException::class.java) { verify() }
        connected = true
        serial = "different"
        assertThrows(IllegalArgumentException::class.java) { verify() }
        serial = "fixture"
        pin = "different"
        assertThrows(IllegalArgumentException::class.java) { verify() }
        pin = display.pin
        assertEquals(original.toString(), store.snapshot().toString())
        verify()
        original.rows("devices").single().put("host", next)
        assertEquals(original.toString(), store.snapshot().toString())
        assertThrows(IllegalArgumentException::class.java) { verify() }
    }

    @Test
    fun changedOrExpiredSessionCannotSendCredentials() {
        assertThrows(IllegalArgumentException::class.java) { setup.openSavedTvWifi("other") }
        serial = "different"
        assertThrows(IllegalArgumentException::class.java) { setup.openSavedTvWifi(id) }
        serial = "fixture"
        val token = setup.openSavedTvWifi(id)
        fun join() = setup.joinNetwork(token, "New", "example-only")
        store.update { it.rows("devices").single().put("auth", "changed") }
        assertThrows(IllegalArgumentException::class.java) { join() }
        store.update { it.rows("devices").single().put("auth", "fixture-token") }
        clock += 600_001
        assertThrows(IllegalArgumentException::class.java) { join() }
        assertTrue(writes.isEmpty())
    }

    @Test
    fun manualAddressKeepsTheSameRemote() {
        val token = setup.openSavedTvWifi(id)
        setup.joinNetwork(token, "New", "example-only")
        ssid = "New"
        setup.verifyDevice(token, next, true)
        val state = store.snapshot()
        assertEquals(id, state.string("selected"))
        assertEquals(next, state.rows("devices").single().string("host"))
        assertFalse(state.toString().contains("example-only"))
    }

    @Test
    fun manualAddressCannotReplaceAnotherRemoteOrAChangedPairing() {
        val token = setup.openSavedTvWifi(id)
        setup.joinNetwork(token, "New", "example-only")
        ssid = "New"
        store.update {
            val other = it.rows("devices").single().copyJson().put("id", "other").put("host", next)
            it.getJSONArray("devices").put(other)
        }
        fun verify() = setup.verifyDevice(token, next, true)
        assertThrows(IllegalArgumentException::class.java) { verify() }
        store.update {
            it.getJSONArray("devices").remove(1)
            it.rows("devices").single().put("auth", "changed")
        }
        assertThrows(IllegalArgumentException::class.java) { verify() }
        assertEquals(old, store.snapshot().rows("devices").single().string("host"))
    }
}
