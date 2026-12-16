/**
 * Exercises TV and soundbar setup broadcasts on the JVM with a synchronous in-memory transport.
 * No disk or network access. JUnit reports unexpected commands and incorrect state.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

@org.junit.runner.RunWith(org.junit.runners.Parameterized::class)
internal class DeviceAccessPointTest(private val type: WifiDevice) {
    companion object {
        @JvmStatic
        @org.junit.runners.Parameterized.Parameters(name = "{0}")
        fun devices() = WifiDevice.entries
    }
    private val tv = type == WifiDevice.TV
    private val root = if (tv) "/menu_native/dynamic/tv_settings/" else BAR_AUDIO
    private val peer = Endpoint("192.0.2.11", if (tv) 7345 else 9000, "pin", if (tv) "paired" else null)
    private var supported = true
    private var wrongAction = false
    private var state = "Off"
    private var details = true
    private var writable = true
    private val actions = mutableListOf<String>()
    private val transport = DeviceTransport { endpoint, method, path, body ->
        assertEquals(peer, endpoint)
        assertTrue(path.startsWith(root))
        val name = path.removePrefix(root)
        val item = when (name) {
            "cast/soft_ap_status" -> if (supported) json("VALUE" to state) else throw IOException()
            "network/connection_type" -> if (details) json("VALUE" to "Ethernet") else throw IOException()
            "network/connection_status" -> json("VALUE" to "Connected")
            "cast/start_soft_ap", "cast/stop_soft_ap" -> json(
                "CNAME" to if (wrongAction) "unrelated" else name.substringAfter('/'),
                "TYPE" to "T_ACTION_V1",
                "ENABLED" to writable,
                "HASHVAL" to 17,
                "VALUE" to 0,
            )
            else -> error("Unexpected request")
        }
        if (method == "PUT") {
            assertEquals("ACTION", body!!.getString("REQUEST"))
            assertEquals(17, body.getInt("HASHVAL"))
            actions.add(name)
            state = if (name == "cast/start_soft_ap") "On" else "Off"
        }
        DeviceReply(json("ITEMS" to JSONArray().put(item)), "pin")
    }
    private val wifi = DeviceWifi(Device(transport, peer), type)

    @Test
    fun readsNeverSendCommandsAndChangesAreVerified() {
        assertEquals(SetupWifiStatus(false, WifiConnection("Ethernet", "Connected", ""), true), wifi.wifiStatus())
        assertTrue(actions.isEmpty())
        assertEquals(true, wifi.setHotspot(true).hotspot)
        assertEquals(false, wifi.setHotspot(false).hotspot)
        assertEquals(listOf("cast/start_soft_ap", "cast/stop_soft_ap"), actions)
    }

    @Test
    fun expiredBroadcastAndMissingConnectionDetailsCannotCauseAnAccidentalStart() {
        details = false
        state = "ON"
        assertEquals(SetupWifiStatus(true, null, true), wifi.wifiStatus())
        state = "Off"
        assertEquals(false, wifi.setHotspot(false).hotspot)
        assertTrue(actions.isEmpty())
    }

    @Test
    fun unknownAndReadOnlyStatesCannotBeChanged() {
        state = "Starting"
        assertNull(wifi.wifiStatus().hotspot)
        assertThrows(IllegalArgumentException::class.java) { wifi.setHotspot(false) }
        state = "On"
        writable = false
        assertFalse(wifi.wifiStatus().canChange)
        assertThrows(IllegalArgumentException::class.java) { wifi.setHotspot(false) }
        assertTrue(actions.isEmpty())
    }

    @Test
    fun aMissingStatusOrUnexpectedActionDoesNotHideConnectionDetailsOrAllowAWrongCommand() {
        supported = false
        assertEquals(SetupWifiStatus(null, WifiConnection("Ethernet", "Connected", ""), false), wifi.wifiStatus())
        supported = true
        state = "On"
        wrongAction = true
        assertFalse(wifi.wifiStatus().canChange)
        assertThrows(IllegalArgumentException::class.java) { wifi.setHotspot(false) }
        assertTrue(actions.isEmpty())
    }
}
