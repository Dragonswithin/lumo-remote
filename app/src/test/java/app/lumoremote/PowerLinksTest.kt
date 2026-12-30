/**
 * Verifies linked, opening and independent power with a manual clock and simulated SmartCast devices.
 * Runs synchronously on the JVM, with no disk or network access. JUnit reports unexpected keys.
 */
package app.lumoremote

import java.io.IOException
import java.util.ArrayDeque
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class PowerLinksTest {
    private var now = 0L
    private val power = SoundbarStandby { now }
    private val tv = PairedDevice("tv", "tv", "Display", Endpoint("display", 7345, "pin", "paired"))
    private val bar = PairedDevice("bar", "soundbar", "Soundbar", Endpoint("speaker", 9000, "pin"))
    private val second = PairedDevice("second", "soundbar", "Soundbar", Endpoint("other", 9000, "pin"))
    private val events = mutableListOf<String>()
    private val states = mutableMapOf("speaker" to 1, "other" to 1, "display" to 1)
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

    private val jobs = ArrayDeque<Runnable>()
    private val unpaired = mutableSetOf<String>()
    private val failures = mutableListOf<String>()
    private val links = PowerLinks(
        { it.id !in unpaired },
        { device ->
            power.read(device.id) {
                try { device.connect(net).power() } catch (_: IOException) { DevicePower.UNKNOWN }
            }
        },
        { device, wanted, _ -> press(device, wanted) },
        { task, _ -> jobs.add(task) },
    )

    private fun press(device: PairedDevice, wanted: DevicePower) =
        power.send(device.id, device.kind, device.connect(net), wanted.command)

    private fun follow(device: PairedDevice, wanted: DevicePower) =
        links.follow(listOf(device), wanted) { failed, _ -> failures += failed.id }

    private fun step() = jobs.remove().run()

    @Test
    fun aBluetoothSwitchOrNewPrimaryCommandCancelsPendingPartners() {
        var wifi = true
        val owns = links.replace(tv.id)
        links.follow(listOf(bar), DevicePower.OFF, { wifi && owns() }) { _, _ -> fail() }
        links.replace(tv.id)
        step()
        states["display"] = 0
        states["speaker"] = 0
        val opening = listOf(PowerLinks.Opening(tv, listOf(bar)))
        links.open(opening) { wifi }
        step()
        assertEquals(listOf("display 1"), events)
        wifi = false
        step()
        links.open(opening) { wifi }
        step()
        assertTrue(jobs.isEmpty())
        assertEquals(listOf("display 1"), events)
    }

    @Test
    fun aLinkedDeviceGetsOneKeyUnlessItAlreadyFollowed() {
        follow(second, DevicePower.OFF)
        step()
        assertEquals(listOf("other 0"), events)
        states["other"] = 0
        follow(second, DevicePower.ON)
        step()
        follow(second, DevicePower.OFF)
        step()
        assertEquals("HDMI-CEC already did the work", listOf("other 0", "other 1"), events)
        follow(tv, DevicePower.OFF)
        step()
        assertEquals("display 0", events.last())
        assertTrue(jobs.isEmpty() && failures.isEmpty())
    }

    @Test
    fun aLinkedWakeWaitsUntilTheSoundbarHasSettled() {
        follow(bar, DevicePower.OFF)
        step()
        follow(bar, DevicePower.ON)
        now = 15_000
        step()
        assertEquals(listOf("speaker 0"), events)
        states["speaker"] = 0
        step()
        assertEquals(listOf("speaker 0", "speaker 1"), events)
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun aNewerCommandOrAChangedPairingEndsAnOlderFollowUp() {
        follow(bar, DevicePower.OFF)
        links.replace(bar.id)
        step()
        follow(bar, DevicePower.OFF)
        unpaired += bar.id
        step()
        assertTrue(events.isEmpty() && jobs.isEmpty())
        unpaired.clear()
        follow(bar, DevicePower.OFF)
        follow(bar, DevicePower.ON)
        repeat(2) { step() }
        assertTrue("The soundbar is already on", events.isEmpty())
    }

    @Test
    fun openingWakesOnlyDevicesThatAreOffAndTheOnesLinkedToThem() {
        states["display"] = 1
        states["speaker"] = 0
        val opening = listOf(PowerLinks.Opening(tv, listOf(bar)))
        links.open(opening)
        step()
        assertTrue("A TV that is on needs nothing", events.isEmpty() && jobs.isEmpty())
        states["display"] = 0
        links.open(opening)
        repeat(2) { step() }
        assertEquals(listOf("display 1", "speaker 1"), events)
        assertTrue(jobs.isEmpty())
    }

    @Test
    fun openingWaitsBrieflyForWifiThenGivesUpWithoutSendingAnything() {
        states["display"] = 0
        offline = tv.endpoint
        links.open(listOf(PowerLinks.Opening(tv, emptyList())))
        step()
        offline = null
        step()
        assertEquals(listOf("display 1"), events)
        offline = tv.endpoint
        links.open(listOf(PowerLinks.Opening(tv, emptyList())))
        var checks = 0
        while (jobs.isNotEmpty()) { step(); checks++ }
        assertEquals(5, checks)
        assertEquals(listOf("display 1"), events)
    }

    @Test
    fun slowStandbyDoesNotTimeOutEarlyOrSendAnotherCommandDuringTheTransition() {
        press(bar, DevicePower.OFF)
        assertFalse(power.read(second.id) { DevicePower.ON }.enteringStandby)
        now = 34_000
        assertTrue(power.read(bar.id) { DevicePower.ON }.enteringStandby)
        assertTrue(power.read(bar.id) { DevicePower.UNKNOWN }.enteringStandby)
        for (state in listOf(DevicePower.ON, DevicePower.OFF))
            assertThrows(IllegalStateException::class.java) { press(bar, state) }
        assertEquals(listOf("speaker 0"), events)
        now = 35_000
        assertEquals(PowerReading(DevicePower.OFF), power.read(bar.id) { DevicePower.OFF })
        press(bar, DevicePower.ON)
        assertEquals(listOf("speaker 0", "speaker 1"), events)
    }

    @Test
    fun failedOrUnconfirmedRequestsDoNotLeavePowerLocked() {
        offline = bar.endpoint
        follow(bar, DevicePower.OFF)
        step()
        assertEquals(listOf(bar.id), failures)
        assertFalse(power.read(bar.id) { DevicePower.ON }.enteringStandby)
        assertThrows(IllegalStateException::class.java) { press(tv, DevicePower.UNKNOWN) }
        offline = null
        press(bar, DevicePower.OFF)
        now = 48_000
        assertEquals(PowerReading(DevicePower.ON), power.read(bar.id) { DevicePower.ON })
        assertEquals(listOf("speaker 0"), events)
    }
}
