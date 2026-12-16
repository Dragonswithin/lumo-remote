/**
 * Verifies linked and independent standby with a manual clock and simulated SmartCast devices.
 * Runs synchronously on the JVM, with no disk or network access. JUnit reports unexpected keys.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class SoundbarStandbyTest {
    private var now = 0L
    private val power = SoundbarStandby { now }
    private val tv = PairedDevice("tv", "tv", "Display", Endpoint("display", 7345, "pin", "paired"))
    private val bar = PairedDevice("bar", "soundbar", "Soundbar", Endpoint("speaker", 9000, "pin"))
    private val second = PairedDevice("second", "soundbar", "Soundbar", Endpoint("other", 9000, "pin"))
    private val events = mutableListOf<String>()
    private val states = mutableMapOf("speaker" to 1, "other" to 1)
    private var offline: Endpoint? = null
    private val net = DeviceTransport { peer, method, path, data ->
        if (peer == offline) throw IOException("Unavailable")
        when (method) {
            "GET" -> {
                assertEquals("/state/device/power_mode", path)
                val item = json("CNAME" to "power_mode", "VALUE" to states.getValue(peer.host))
                DeviceReply(json("ITEMS" to JSONArray().put(item)), "pin")
            }
            else -> {
                assertEquals("PUT", method)
                assertEquals("/key_command/", path)
                val key = data!!.rows("KEYLIST").single()
                assertEquals(11, key.getInt("CODESET"))
                assertEquals("KEYPRESS", key.string("ACTION"))
                events.add("${peer.host} ${key.getInt("CODE")}")
                DeviceReply(json(), "pin")
            }
        }
    }

    @Test
    fun oneTvOperatesOnlyItsOwnBarAndChecksWhetherItAlreadyFollowed() {
        val standby = power.request(tv, second, DevicePower.OFF, net)!!
        assertTrue(power.follow(standby, net) { true })
        assertEquals(listOf("display 0", "other 0"), events)
        states["other"] = 0
        val wake = power.request(tv, second, DevicePower.ON, net)!!
        assertTrue(power.follow(wake, net) { true })
        assertEquals(listOf("display 0", "other 0", "display 1", "other 1"), events)
        states["other"] = 1
        val cec = power.request(tv, second, DevicePower.OFF, net)!!
        states["other"] = 0
        assertTrue(power.follow(cec, net) { true })
        assertEquals(5, events.size)
        assertEquals("display 0", events.last())
    }

    @Test
    fun standalonePowerControlsNeverCascadeOrInferANearbyDevice() {
        assertNull(power.request(tv, null, DevicePower.ON, net))
        assertNull(power.request(bar, second, DevicePower.OFF, net))
        assertNull(power.request(second, null, DevicePower.ON, net))
        assertTrue(power.read(bar.id) { DevicePower.ON }.enteringStandby)
        assertFalse(power.read(second.id) { DevicePower.ON }.enteringStandby)
        states["speaker"] = 0
        assertNull(power.request(bar, null, DevicePower.ON, net))
        assertEquals(listOf("display 1", "speaker 0", "other 1", "speaker 1"), events)
        assertThrows(IllegalStateException::class.java) { power.request(tv, bar, DevicePower.UNKNOWN, net) }
    }

    @Test
    fun slowStandbyDoesNotTimeOutEarlyOrSendAnotherCommandDuringTheTransition() {
        power.request(bar, null, DevicePower.OFF, net)
        now = 34_000
        assertTrue(power.read(bar.id) { DevicePower.ON }.enteringStandby)
        assertTrue(power.read(bar.id) { DevicePower.UNKNOWN }.enteringStandby)
        for (state in listOf(DevicePower.ON, DevicePower.OFF))
            assertThrows(IllegalStateException::class.java) { power.request(bar, null, state, net) }
        assertEquals(listOf("speaker 0"), events)
        now = 35_000
        assertEquals(PowerReading(DevicePower.OFF), power.read(bar.id) { DevicePower.OFF })
        power.request(bar, null, DevicePower.ON, net)
        assertEquals(listOf("speaker 0", "speaker 1"), events)
    }

    @Test
    fun rapidTvWakeWaitsForConfirmedBarStandby() {
        val down = power.request(tv, bar, DevicePower.OFF, net)!!
        assertTrue(power.follow(down, net) { true })
        val up = power.request(tv, bar, DevicePower.ON, net)!!
        now = 15_000
        assertFalse(power.follow(up, net) { true })
        assertEquals(listOf("display 0", "speaker 0", "display 1"), events)
        states["speaker"] = 0
        assertTrue(power.follow(up, net) { true })
        assertEquals("speaker 1", events.last())
    }

    @Test
    fun failedOrUnconfirmedRequestsDoNotLeavePowerLocked() {
        offline = bar.endpoint
        assertThrows(IOException::class.java) { power.request(bar, null, DevicePower.OFF, net) }
        assertFalse(power.read(bar.id) { DevicePower.ON }.enteringStandby)
        val follow = power.request(tv, bar, DevicePower.OFF, net)!!
        assertThrows(IOException::class.java) { power.follow(follow, net) { true } }
        assertEquals(listOf("display 0"), events)
        offline = tv.endpoint
        assertThrows(IOException::class.java) { power.request(tv, bar, DevicePower.ON, net) }
        power.request(bar, null, DevicePower.OFF, net)
        now = 48_000
        assertEquals(PowerReading(DevicePower.ON), power.read(bar.id) { DevicePower.ON })
        assertEquals(listOf("display 0", "speaker 0"), events)
    }

    @Test
    fun staleFollowUpsCannotSendPowerAfterSwitchingRemotesOrChangingTheAudioRoute() {
        val request = power.request(tv, bar, DevicePower.OFF, net)!!
        assertTrue(power.follow(request, net) { false })
        var reads = 0
        assertTrue(power.follow(request, net) { ++reads == 1 })
        assertEquals(2, reads)
        assertEquals(listOf("display 0"), events)
    }
}
