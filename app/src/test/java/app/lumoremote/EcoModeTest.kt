/**
 * Checks when a TV or group power off waits for a warning about Eco Mode, on the JVM with synthetic
 * menu rows and in-memory TVs. Test workers are shut down after use. Failures mean that a warning is
 * missed, power off is blocked, or a change is misreported.
 */
package app.lumoremote

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class EcoModeTest {
    private val eco = EcoReading(true, "Eco Mode", "Quick Start", true)
    private val quick = eco.copy(on = false)
    private val warning = EcoWarning()
    private var off = 0

    private fun tap() = warning.beforePowerOff { off++ }

    @Test
    fun theTvsOwnMenuNamesBothModes() {
        fun row(value: String, vararg choices: String) =
            listOf(MenuEntry("power_mode", "Power Mode", true, ControlKind.CHOICE, value, choices = choices.toList()))
        assertEquals(eco, row("Eco Mode", "Eco Mode", "Quick Start").ecoReading())
        assertEquals(quick, row("Quick Start", "Eco Mode", "Quick Start").ecoReading())
        val only = checkNotNull(row("ECO MODE", "ECO MODE").ecoReading())
        assertTrue(only.on)
        assertFalse(only.changeable)
        assertNull(emptyList<MenuEntry>().ecoReading())
    }

    @Test
    fun ecoModeAsksFirstAndQuickStartOrAnUnknownModeTurnsOffAtOnce() {
        tap()
        assertEquals(1, off)
        warning.read()(quick)
        tap()
        assertEquals(2, off)
        warning.read()(eco)
        tap()
        assertEquals(2, off)
        assertTrue(warning.shown)
        warning.dismiss()
        assertEquals(2, off)
        tap()
        warning.confirm()
        assertEquals(3, off)
        assertFalse(warning.shown)
    }

    @Test
    fun aGroupNamesOnlyTvsThatAreOnInEcoModeAndNeverWaitsForASlowOne() {
        fun member(id: String, kind: String = "tv") =
            PairedDevice(id, kind, "Fixture", Endpoint("192.0.2.$id", 7345, "pin", "token"))
        val asked = ConcurrentHashMap.newKeySet<String>()
        val released = CountDownLatch(1)
        val transport = DeviceTransport { peer, method, path, _ ->
            assertEquals("GET", method)
            val id = peer.host.substringAfterLast('.')
            asked.add(id)
            if (id == "4") released.await(5, TimeUnit.SECONDS)
            if (id == "5") throw IOException("Offline")
            val item =
                if (path.startsWith("/state/")) json("CNAME" to "power_mode", "VALUE" to if (id == "3") 0 else 1)
                else json(
                    "CNAME" to "power_mode", "TYPE" to "T_LIST_V1", "HASHVAL" to 7,
                    "VALUE" to if (id == "2") "Quick Start" else "Eco Mode",
                    "ELEMENTS" to JSONArray(listOf("Eco Mode", "Quick Start")),
                )
            DeviceReply(json("ITEMS" to JSONArray(listOf(item))), "pin")
        }
        val pool = Executors.newFixedThreadPool(6)
        try {
            val members = (1..5).map { member(it.toString()) } + member("6", "soundbar")
            val group = GroupRemote(transport, pool, SoundbarStandby { 0L })
            assertEquals(setOf("1"), group.inEcoMode(members, waitMs = 1000))
            assertEquals(setOf("1", "2", "3", "4", "5"), asked)
        } finally {
            released.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun aTapDuringTheReadingWaitsForItButNeverForever() {
        val receive = warning.read()
        assertTrue(tap())
        assertTrue(warning.waiting)
        assertFalse(tap())
        receive(eco)
        assertEquals(0, off)
        assertTrue(warning.shown)
        warning.clear()
        val late = warning.read()
        assertTrue(tap())
        warning.resume()
        assertEquals(1, off)
        late(eco)
        warning.resume()
        assertEquals(1, off)
        assertFalse(warning.shown)
    }

    @Test
    fun theSwitchShowsWhatTheTvKeptAndIgnoresAnOldTv() {
        warning.read()(eco)
        tap()
        assertEquals("Quick Start", warning.value(false))
        warning.change(false)(null)
        assertTrue(warning.on && warning.failed)
        warning.change(false)(eco)
        assertTrue(warning.on && warning.failed)
        val done = warning.change(false)
        assertTrue(warning.changing)
        done(quick)
        assertFalse(warning.on || warning.failed || warning.changing)
        assertTrue(warning.shown)
        val old = warning.change(true)
        warning.clear()
        old(eco)
        assertFalse(warning.on || warning.shown)
        assertEquals(0, off)
    }
}
