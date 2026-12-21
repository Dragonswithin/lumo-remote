/**
 * Drives InputRecovery against a simulated TV with a fake clock: learning inputs without restarting
 * the monitor, returning after a power cycle, and standing aside for another phone's choice, a paused
 * Home or a turned-off opt-in. In-memory pairing records only; no Android runtime or live device.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class InputRecoveryTest {
    private val store = DeviceStore(MemoryFile(), { "local" }, { null }, {})
    private val tv = store.update {
        remember(it, "tv", json("host" to "tv", "pin" to "test", "auth" to "test", "model" to "Example"))
    }
    private val names = mapOf("hdmi1" to "HDMI-1", "hdmi2" to "HDMI-2", "cast" to "SmartCast")
    private var now = 0L
    private var power = 1
    private var reachable = true
    private var selected = "hdmi2"
    private var beforeList: () -> Unit = {}
    private val writes = mutableListOf<String>()
    private val recovery = InputRecovery(store) { now }

    private val network = DeviceTransport { _, method, path, body ->
        if (!reachable) throw IOException()
        val item = when (path) {
            "/state/device/power_mode" -> json("CNAME" to "power_mode", "VALUE" to power)
            INPUT + "s" -> {
                beforeList()
                json("VALUE" to JSONArray(names.map { (id, name) ->
                    json("CNAME" to id, "NAME" to name, "SELECTED" to (id == selected), "ENABLED" to true)
                }))
            }
            INPUT -> {
                if (method == "PUT") {
                    selected = names.entries.single { it.value == body!!.string("VALUE") }.key
                    writes.add(selected)
                }
                json("HASHVAL" to 7, "VALUE" to names.getValue(selected))
            }
            else -> error("Unexpected device operation")
        }
        DeviceReply(json("ITEMS" to JSONArray().put(item)), "test")
    }

    init {
        store.update { returnToLastInput(it, tv, true) }
    }

    private fun check(): Long {
        now += InputTracker.WATCH_MS
        return recovery.check(network) { true }
    }

    private fun restart(boot: String = "hdmi1") {
        check()
        power = 0
        check()
        power = 1
        selected = boot
    }

    @Test
    fun learnsInputsFromAnyRemoteWithoutRestartingTheMonitor() {
        val revision = store.revision
        assertEquals(InputTracker.STEADY_MS, check())
        assertEquals("hdmi2", store.lastInput(tv))
        selected = "cast"
        check()
        assertEquals("cast", store.lastInput(tv))
        assertEquals(revision, store.revision)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun returnsToTheLastInputAfterThePhoneSawTheTvTurnOffAndOn() {
        restart()
        check()
        assertEquals(listOf("hdmi2"), writes)
        check()
        assertEquals(listOf("hdmi2"), writes)
        assertFalse(recovery.settling)
        assertEquals("hdmi2", store.lastInput(tv))
    }

    @Test
    fun aRestartThatDropsTheTvFromTheNetworkAlsoReturns() {
        check()
        reachable = false
        check()
        recovery.lost()
        reachable = true
        selected = "hdmi1"
        check()
        assertEquals(listOf("hdmi2"), writes)
    }

    @Test
    fun anotherPhonesChoiceBeforeTheSwitchIsLeftInPlace() {
        restart()
        // The other phone switches after this phone's reading but before it rechecks the input.
        var lists = 0
        beforeList = { if (++lists == 2) selected = "cast" }
        check()
        assertEquals(2, lists)
        assertTrue(writes.isEmpty())
        assertEquals("cast", selected)
        check()
        assertEquals("cast", store.lastInput(tv))
    }

    @Test
    fun pausedHomeOrATurnedOffOptInNeverSwitches() {
        restart()
        HomePause.casting = tv
        try {
            check()
        } finally {
            HomePause.casting = null
        }
        assertTrue(writes.isEmpty())

        store.update { returnToLastInput(it, tv, false) }
        power = 0
        check()
        power = 1
        check()
        assertTrue(writes.isEmpty())
        assertNull(store.lastInput(tv))
    }
}
