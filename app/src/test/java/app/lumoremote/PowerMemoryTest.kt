/**
 * Drives power and per-TV input memory through a worker pool with fake TVs and an in-memory file.
 * A manual scheduler replaces the real wake timers. JUnit rejects duplicate keys, cross-TV inputs
 * and a lost power reading after a storage failure. A refused key is told from every other failure.
 */
package app.lumoremote

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class PowerMemoryTest {
    private val file = MemoryFile()
    private val store = DeviceStore(file, { "local" }, { null }, {})
    private fun add(host: String) = store.update { state ->
        val id = remember(state, "tv", json("host" to host, "pin" to "test", "auth" to "fixture"))
        returnToLastInput(state, id, true)
        PairedDevice.read(selectedDeviceRecord(state, id))
    }
    private val tv = add("first")
    private var powered = false
    private var failRead = false
    private var powerFailure: Exception? = null
    private val selected = ConcurrentHashMap(mapOf("first" to "hdmi1", "second" to "hdmi2"))
    private val commands = ConcurrentLinkedQueue<String>()
    private val jobs = ConcurrentLinkedQueue<Runnable>()
    private val transport = DeviceTransport { peer, method, path, body ->
        val host = peer.host
        val item = when (path) {
            "/state/device/power_mode" -> {
                powerFailure?.let { throw it }
                json("CNAME" to "power_mode", "VALUE" to if (powered) 1 else 0)
            }
            "/key_command/" -> {
                assertEquals("PUT", method)
                commands.add(host)
                json()
            }
            INPUT + "s" -> {
                if (failRead) throw IOException()
                val entries = listOf("hdmi1", "hdmi2", "cast").map {
                    json("CNAME" to it, "NAME" to it, "ENABLED" to true, "SELECTED" to (selected[host] == it))
                }
                json("VALUE" to JSONArray(entries))
            }
            INPUT -> {
                if (body != null) selected[host] = body.string("VALUE")
                json("HASHVAL" to 3, "VALUE" to selected[host])
            }
            else -> error("Unexpected operation $path")
        }
        DeviceReply(json("ITEMS" to JSONArray().put(item)), "test")
    }
    private val standby = SoundbarStandby { 0L }
    private val lifetime = PollingLifetime().apply { update(visible = true, background = false) }
    private val auto = LastInput(store, TvAppAccess(store, transport), lifetime) { task, _ -> jobs.add(task) }
    private val screens = ScreenRequests(store)
    private val power = PowerCommands(transport, standby, auto, screens)

    @Test
    fun offReadingSurvivesAFailedScreenFlagWriteAndRecovers() {
        store.saveScreenOff(tv.id, "hdmi1")
        file.fail = true
        val reading = power.read(tv)
        assertEquals(DevicePower.OFF, reading.state)
        assertFalse(reading.memorySaved)
        assertFalse(screens.read(tv.id).off)
        file.fail = false
        assertTrue(power.read(tv).memorySaved)
        assertNull(store.screenOffInput(tv.id))
        assertTrue(commands.isEmpty())
    }

    @Test
    fun onlyAnUnknownKeyIsReportedAsRefused() {
        fun read(failure: Exception?) = power.also { powerFailure = failure }.read(tv)
        assertEquals(PowerReading(DevicePower.OFF), read(null))
        for (result in listOf("REQUIRES_PAIRING", "AUTH_TOKEN_INVALID", "UNAUTHORIZED"))
            assertEquals(PowerReading(DevicePower.UNKNOWN, refused = true), read(RemoteException("", result)))
        val others = listOf("BUSY", "BLOCKED", "FAILURE", null).map { RemoteException("", it) } + IOException()
        for (failure in others) assertEquals(PowerReading(DevicePower.UNKNOWN), read(failure))
    }

    @Test
    fun aSoundbarHasNoKeyToRefuse() {
        val bar = PairedDevice("bar", "soundbar", "", Endpoint("first", 9000, "test"))
        powerFailure = RemoteException("", "REQUIRES_PAIRING")
        repeat(2) { assertEquals(PowerReading(DevicePower.UNKNOWN), power.read(bar)) }
    }

    @Test
    fun ordinaryPowerOffSavesBothFlagsAndSendsExactlyOneKey() {
        store.saveScreenOff(tv.id, "hdmi1")
        val memorySaved = power.request(tv, DevicePower.OFF, { TvInput("hdmi1", "HDMI-1", "", true, true) })
        assertTrue(memorySaved)
        val reopened = DeviceStore(file, { "local" }, { null }, {})
        assertEquals("hdmi1", reopened.lastInput(tv.id))
        assertNull(reopened.screenOffInput(tv.id))
        assertEquals(listOf("first"), commands.toList())
    }

    @Test
    fun lastInputFailureStillSendsOnePowerCommandAndRetriesOnlyTheSave() {
        val source = TvInput("hdmi1", "HDMI-1", "", true, true)
        file.fail = true
        val memorySaved = power.request(tv, DevicePower.OFF, { source })
        assertFalse(memorySaved)
        assertFalse(power.read(tv).memorySaved)
        file.fail = false
        assertTrue(power.read(tv).memorySaved)
        assertEquals(source.id, store.lastInput(tv.id))
        assertEquals(listOf("first"), commands.toList())
    }

    @Test
    fun aReplacementPairingNeverReceivesAnOldRetry() {
        file.fail = true
        val memorySaved = power.request(tv, DevicePower.OFF, { TvInput("hdmi1", "HDMI-1", "", true, true) })
        assertFalse(memorySaved)
        file.fail = false
        store.update { selectedDeviceRecord(it, tv.id).put(BACKUP_PAIR, uid()) }
        assertTrue(power.read(tv).memorySaved)
        assertNull(store.lastInput(tv.id))
        assertEquals(listOf("first"), commands.toList())
    }

    @Test
    fun groupOffCapturesEachLiveSourceAndCancelsEarlierWakeJobsIndependently() {
        val other = add("second")
        val members = listOf(tv, other)
        val target = DeviceGroup("all", "", members.map { it.id }.toSet())
        val pool = Executors.newFixedThreadPool(2)
        val group = GroupRemote(transport, pool, standby)
        fun send(key: String) = group.send(members, key, target) { row, wanted ->
            power.group(row, wanted) { true }
        }
        try {
            for (row in members) store.saveLastInput(row.id, "cast")
            send("power-on")
            assertEquals(2, jobs.size)
            assertTrue(send("power-off").all { it.error == null && it.memorySaved })
            assertEquals("hdmi1", store.lastInput(tv.id))
            assertEquals("hdmi2", store.lastInput(other.id))
            powered = true
            repeat(2) { jobs.remove().run() }
            assertTrue(jobs.isEmpty())
            selected.replaceAll { _, _ -> "cast" }
            send("power-on")
            repeat(2) { jobs.remove().run() }
            assertEquals(mapOf("first" to "hdmi1", "second" to "hdmi2"), selected)
            failRead = true
            assertTrue(send("power-off").all { it.error == null && !it.memorySaved })
            repeat(2) { jobs.remove().run() }
            assertTrue(jobs.isEmpty())
            assertEquals(4, commands.count { it == "first" })
            assertEquals(4, commands.count { it == "second" })
        } finally {
            pool.shutdownNow()
        }
    }
}
