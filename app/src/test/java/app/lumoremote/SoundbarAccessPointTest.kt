/**
 * Exercises soundbar setup broadcasts on the JVM with a synchronous in-memory transport.
 * No disk or network access. JUnit reports unexpected commands and incorrect state.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SoundbarAccessPointTest {
    private var state = "Off"
    private var details = true
    private var writable = true
    private val actions = mutableListOf<String>()
    private val transport = DeviceTransport { _, method, path, body ->
        val name = path.removePrefix(BAR_AUDIO)
        val item = when (name) {
            "cast/soft_ap_status" -> json("VALUE" to state)
            "network/connection_type" -> if (details) json("VALUE" to "Ethernet") else throw IOException()
            "network/connection_status" -> json("VALUE" to "Connected")
            "cast/start_soft_ap", "cast/stop_soft_ap" -> json(
                "CNAME" to name.substringAfter('/'),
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
    private val bar = Soundbar(Device(transport, Endpoint("192.0.2.11", 9000, "pin")))

    @Test
    fun readsNeverSendCommandsAndChangesAreVerified() {
        assertEquals(BarWifi(false, WifiConnection("Ethernet", "Connected", "")), bar.wifiStatus())
        assertTrue(actions.isEmpty())
        assertEquals(true, bar.setHotspot(true).hotspot)
        assertEquals(false, bar.setHotspot(false).hotspot)
        assertEquals(listOf("cast/start_soft_ap", "cast/stop_soft_ap"), actions)
    }

    @Test
    fun expiredBroadcastAndMissingConnectionDetailsCannotCauseAnAccidentalStart() {
        details = false
        state = "ON"
        assertEquals(BarWifi(true, null), bar.wifiStatus())
        state = "Off"
        assertEquals(false, bar.setHotspot(false).hotspot)
        assertTrue(actions.isEmpty())
    }

    @Test
    fun unknownAndReadOnlyStatesCannotBeChanged() {
        state = "Starting"
        assertNull(bar.wifiStatus().hotspot)
        assertThrows(IllegalArgumentException::class.java) { bar.setHotspot(false) }
        state = "On"
        writable = false
        assertThrows(IllegalArgumentException::class.java) { bar.setHotspot(false) }
        assertTrue(actions.isEmpty())
    }
}
