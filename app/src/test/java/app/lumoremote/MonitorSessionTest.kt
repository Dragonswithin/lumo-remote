/**
 * Advances the serial monitor with a fake clock, in-memory pairings and simulated LAN replies.
 * No Android runtime or live devices are used. Extra reads, late writes and stale schedules fail.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class MonitorSessionTest {
    private val store = DeviceStore(MemoryFile(), { "local" }, { null }, {})
    private fun pair(kind: String) = store.update {
        remember(it, kind, json("host" to kind, "model" to "Example", "pin" to "test", "auth" to "test"))
    }

    private val bar = pair("soundbar")
    private val tv = pair("tv")
    private var now = 0L
    private var active = true
    private var smartCast = false
    private var bluetooth = false
    private var output = BluetoothVolume.TV
    private var offline = ""
    private var onRead: () -> Unit = {}
    private val requests = mutableListOf<String>()
    private val panels = mutableListOf<Boolean>()
    private val combined = MonitorPlan(input = true, sync = true, volumeKeys = true)
    private val controls = VolumeControls()

    init {
        store.update {
            saveVolumeRoute(it, tv, VolumeRoute(VolumeOutput.BOTH, bar, sync = true))
            selectedDeviceRecord(it, tv).put(HOME_INPUT, "hdmi1").put(HOME_PREFERS_INPUT, true)
        }
    }

    private val network = DeviceTransport { peer, method, path, _ ->
        assertEquals("GET", method)
        requests.add(peer.host)
        onRead()
        if (peer.host == offline) throw IOException()
        val item = when (path) {
            "/state/device/power_mode" -> json("CNAME" to "power_mode", "VALUE" to 1)
            INPUT + "s" -> {
                val selected = json(
                    "CNAME" to if (smartCast) "cast" else "hdmi1",
                    "NAME" to if (smartCast) "SmartCast" else "HDMI-1",
                    "SELECTED" to true, "ENABLED" to true,
                )
                json("VALUE" to JSONArray().put(selected))
            }
            "/app/current" -> return@DeviceTransport DeviceReply(
                json("ITEM" to json("VALUE" to json("NAME_SPACE" to "4", "APP_ID" to "example"))), "test",
            )
            else -> when (path.substringAfterLast('/')) {
                "audio" -> json("CNAME" to "volume", "VALUE" to if (peer.host == "tv") 10 else 20, "MAXIMUM" to 100)
                "tv_speakers" -> json("CNAME" to "tv_speakers", "VALUE" to "On")
                else -> error("Unexpected read")
            }
        }
        DeviceReply(json("ITEMS" to JSONArray().put(item)), "test")
    }
    private val phone = PhoneVolume(store, network, controls, { bluetooth }, { output })
    private val recovery = InputRecovery(store) { now }

    private fun session(plan: MonitorPlan, homeDelay: Long = 0) = MonitorSession(
        plan, store.revision, store, phone.target(), network, phone, controls,
        { transport, current ->
            val access = TvAppAccess(store, transport)
            if (plan.input) {
                val selected = checkNotNull(publicDevices(store.snapshot()).activeTv)
                TvHome(store, access).go(selected, automatic = true, current)
            } else access.device(tv).visibleApp()
            homeDelay
        },
        recovery,
        { now },
        { bluetooth },
    )

    private fun MonitorSession.tick() = poll({ active }) { panels.add(it != null) }

    @Test
    fun bluetoothRetiresLanWorkAndKeepsOnlyOptedInVolumeButtons() {
        smartCast = true
        val wifi = session(combined)
        onRead = { bluetooth = true }
        assertNull(wifi.tick())
        assertEquals(listOf("tv"), requests)
        requests.clear()
        onRead = {}
        val idle = session(combined.copy(volumeKeys = false, lastInput = true))
        assertNotNull(idle.tick())
        assertTrue(requests.isEmpty())
        val buttons = session(combined.copy(lastInput = true))
        assertEquals(6_000L, buttons.tick())
        assertEquals(listOf("tv", "tv"), requests)
        assertEquals(listOf(true), panels)
        bluetooth = false
        assertNull(buttons.tick())
        assertNull(idle.tick())
        requests.clear()
        session(combined).tick()
        assertTrue("Wi-Fi restored soundbar sync", "soundbar" in requests)
    }

    @Test
    fun changingTheBluetoothOutputDuringPowerReadRetiresThePollBeforeInputOrPublication() {
        smartCast = true
        bluetooth = true
        val previous = session(combined)
        onRead = { output = BluetoothVolume.SOUNDBAR }
        assertNull(previous.tick())
        assertEquals(listOf("tv"), requests)
        assertTrue(panels.isEmpty())
        onRead = {}
        val next = session(combined)
        assertEquals(previous.revision, next.revision)
        assertEquals(6_000L, next.poll({ true }) { assertEquals(output, it?.route?.bluetooth) })
        output = BluetoothVolume.NONE
        assertNull(next.tick())
        requests.clear()
        for (unconfirmed in listOf(BluetoothVolume.NONE, BluetoothVolume.CHECKING)) {
            output = unconfirmed
            assertNotNull(session(combined).tick())
        }
        assertEquals(listOf(false, false), panels)
        assertTrue(requests.isEmpty())
    }

    private fun minute(plan: MonitorPlan): Pair<Int, Int> {
        val monitor = session(plan)
        now = 0
        requests.clear()
        panels.clear()
        var passes = 0
        while (now < 60_000) {
            val delay = monitor.tick() ?: break
            assertTrue(delay >= 1_500)
            now += delay
            passes++
        }
        return passes to requests.size
    }

    @Test
    fun slowTasksRunOnlyWhenDueAndFastControlsKeepTheirCadence() {
        assertEquals(0 to 0, minute(MonitorPlan()))
        assertEquals(10 to 20, minute(MonitorPlan(volumeKeys = true)))
        assertEquals(List(10) { false }, panels)
        assertEquals(14 to 14, minute(MonitorPlan(home = true)))
        assertEquals(20 to 34, minute(MonitorPlan(home = true, volumeKeys = true)))
        assertEquals(40 to 80, minute(MonitorPlan(input = true)))
        assertEquals(40 to 200, minute(MonitorPlan(sync = true)))
        assertEquals(40 to 300, minute(combined))
        smartCast = true
        assertEquals(40 to 340, minute(combined))
        assertEquals(List(10) { true }, panels)
    }

    @Test
    fun unconfirmedHomeLaunchWaitsWithoutDelayingTheVolumeButtons() {
        val monitor = session(MonitorPlan(home = true, volumeKeys = true), homeDelay = 30_000)
        repeat(5) { now += checkNotNull(monitor.tick()) }
        assertEquals(30_000L, now)
        assertEquals(5, panels.size)
        assertEquals(11, requests.size)
    }

    @Test
    fun offlineTvGetsOneAttemptPerRetryAndRecoversOnTheNextSuccessfulPass() {
        offline = "tv"
        assertEquals(5 to 5, minute(combined))
        assertEquals(List(5) { false }, panels)
        val monitor = session(combined)
        for (delay in listOf(3_000L, 6_000L, 12_000L, 24_000L, 30_000L, 30_000L)) {
            assertEquals(delay, monitor.tick())
            now += delay
        }
        offline = ""
        assertEquals(1_500L, monitor.tick())
        now += 1_500L
        offline = "tv"
        assertEquals(3_000L, monitor.tick())
    }

    @Test
    fun aMissingBarSlowsOnlySyncAndSkipsItsPreparatoryTvReads() {
        offline = "soundbar"
        assertEquals(40 to 100, minute(MonitorPlan(sync = true, input = true)))
        assertEquals(5, requests.count { it == "soundbar" })
        assertEquals(5 to 20, minute(MonitorPlan(sync = true)))
    }

    @Test
    fun stoppingAtEveryReadEndsThePassAndPreventsAllSubsequentTraffic() {
        for (stopAt in 1..9) {
            requests.clear()
            active = true
            val monitor = session(combined)
            onRead = { if (requests.size == stopAt) active = false }
            assertNull(monitor.tick())
            assertNull(monitor.tick())
            assertEquals(stopAt, requests.size)
        }
    }

    @Test
    fun changingTheRouteDuringSyncAlsoStopsTheFollowingHomeCheck() {
        val monitor = session(combined)
        onRead = {
            if (requests.size == 4) store.update { saveVolumeRoute(it, tv, VolumeRoute()) }
        }
        assertNull(monitor.tick())
        assertNull(monitor.tick())
        assertEquals(4, requests.size)
    }

    @Test
    fun foregroundDelaysAreBoundedAndAFreshScreenRestoresNormalPolling() {
        val interval = PollInterval(4_000)
        assertEquals(4_000L, interval.next(true))
        assertEquals(listOf(8_000L, 16_000L, 30_000L, 30_000L), List(4) { interval.next(false) })
        assertEquals(4_000L, interval.next(true))
        interval.record(25, false)
        assertEquals(8_025L, interval.retryAt)
        interval.reset()
        assertEquals(0L, interval.retryAt)
        assertEquals(8_000L, interval.next(false))
    }

    @Test
    fun slowReadsNeverCreateACatchUpLoop() {
        onRead = { now += 4_000 }
        assertEquals(6_000L, session(MonitorPlan(volumeKeys = true)).tick())
        assertEquals(1_500L, session(combined).tick())
    }
}
