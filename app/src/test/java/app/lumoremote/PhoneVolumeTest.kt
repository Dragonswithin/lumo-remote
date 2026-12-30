/**
 * Exercises phone volume routing with a memory-only store and simulated SmartCast replies. Worker
 * and main callbacks are stepped on the JUnit thread. Unexpected keys, targets and readings fail.
 */
package app.lumoremote

import java.util.concurrent.Executor
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class PhoneVolumeTest {
    private val store = DeviceStore(MemoryFile(), { "local" }, { null }, {})
    private val writes = mutableListOf<String>()
    private var hdmiName = "second"
    private var level = 21
    private var afterWrite: () -> Unit = {}
    private var duringInputs: () -> Unit = {}
    private var duringAudio: (String) -> Unit = {}
    private var audioOffline = false
    private var bluetooth = false
    private var output = BluetoothVolume.TV

    private fun add(kind: String, name: String): String = store.update {
        remember(it, kind, json("host" to name, "model" to "Panel", "pin" to "test", "auth" to "fixture"))
    }

    private val volume = PhoneVolume(store, DeviceTransport { peer, method, path, _ ->
        val item = when (path) {
            "/state/device/power_mode" -> json("CNAME" to "power_mode", "VALUE" to 1)
            INPUT -> json("VALUE" to "SmartCast")
            INPUT + "s" -> {
                val hdmi = peer.host == hdmiName
                val selected = json(
                    "CNAME" to if (hdmi) "hdmi1" else "cast",
                    "NAME" to if (hdmi) "HDMI-1" else "SmartCast",
                    "CUSTOM_NAME" to if (hdmi) "SmartCast" else "",
                    "SELECTED" to true,
                    "ENABLED" to true,
                )
                duringInputs()
                json("VALUE" to JSONArray().put(selected))
            }
            "/key_command/" -> {
                assertEquals("PUT", method)
                writes.add(peer.host)
                afterWrite()
                json()
            }
            else -> when (path.substringAfterLast('/')) {
                "audio" -> {
                    if (audioOffline) throw java.net.SocketTimeoutException()
                    duringAudio(peer.host)
                    json("CNAME" to "volume", "VALUE" to level, "MAXIMUM" to 100)
                }
                "tv_speakers" -> json("CNAME" to "tv_speakers", "VALUE" to "On")
                else -> error("Unexpected call to $path")
            }
        }
        DeviceReply(json("ITEMS" to JSONArray().put(item)), "test")
    }, VolumeControls(), { bluetooth && it.host == "first" }, { output })

    private fun group() = store.update {
        setGroupVisible(it, true)
        selectDevice(it, "all")
    }

    private fun active() = volume.target()?.takeIf(volume::showingApp)

    private fun eligible() = publicDevices(store.snapshot()).monitorPlan(false, true, true).volumeKeys

    @Test
    fun bluetoothUsesOnlyTheTvAndRestoresTheExactWifiRoute() {
        val tv = add("tv", "first")
        val bar = add("soundbar", "speaker")
        for (route in listOf(
            VolumeRoute(VolumeOutput.SOUNDBAR, bar),
            VolumeRoute(VolumeOutput.BOTH, bar, sync = true, share = 40),
        )) {
            writes.clear()
            store.update {
                selectDevice(it, tv)
                saveVolumeRoute(it, tv, route)
            }
            val wifi = checkNotNull(active())
            assertEquals(route, wifi.route)
            bluetooth = true
            assertNotNull(volume.press(wifi, "up") { true }.soundbarError)
            assertTrue(writes.isEmpty())
            val current = checkNotNull(active())
            assertNull(current.bar)
            assertNull(current.barPairing)
            assertEquals(VolumeRoute(share = route.share, bluetooth = BluetoothVolume.TV), current.route)
            for (action in listOf("up", "down", "mute")) volume.press(current, action) { true }
            assertEquals(listOf("first", "first", "first"), writes)
            assertEquals(route, publicDevices(store.snapshot()).activeTv?.volume)
            bluetooth = false
            assertTrue(runCatching { volume.press(current, "down") { true } }.isFailure)
            assertEquals(wifi, active())
            volume.press(wifi, "down") { true }
            assertEquals("speaker", writes.last())
        }
    }

    @Test
    fun onlyConfirmedBluetoothOutputsUseTheTvForBothKeysAndReadings() {
        val tv = add("tv", "first")
        add("soundbar", "speaker")
        store.update { selectDevice(it, tv) }
        bluetooth = true
        val original = checkNotNull(active())
        for (missing in listOf(BluetoothVolume.CHECKING, BluetoothVolume.NONE)) {
            output = missing
            assertNull(volume.target())
            assertFalse(volume.showingApp(original))
            assertTrue(runCatching { volume.press(original, "up") { true } }.isFailure)
        }
        assertTrue(writes.isEmpty())
        output = BluetoothVolume.SOUNDBAR
        val cec = checkNotNull(active())
        assertNull(cec.bar)
        assertEquals(VolumeOutput.SOUNDBAR, cec.route.meterOutput)
        duringAudio = { assertEquals("first", it) }
        assertEquals(level, volume.level(cec) { true }?.level)
        volume.press(cec, "mute") { true }
        assertEquals(listOf("first"), writes)
        duringInputs = { output = BluetoothVolume.TV }
        assertFalse(volume.showingApp(cec))
        assertTrue(runCatching { volume.press(cec, "down") { true } }.isFailure)
        assertEquals(listOf("first"), writes)
    }

    @Test
    fun aChangeOnTheFinalLevelResponseDiscardsThePreviousOutputsValue() {
        add("tv", "first")
        bluetooth = true
        val original = checkNotNull(active())
        var reads = 0
        duringAudio = { if (++reads == 2) output = BluetoothVolume.SOUNDBAR }
        assertNull(volume.level(original) { true })
        assertEquals(2, reads)
    }

    @Test
    fun oneBoundTransportOwnsEveryOperationInTheAdjustment() {
        val tv = add("tv", "first")
        val bar = add("soundbar", "speaker")
        store.update {
            selectDevice(it, tv)
            saveVolumeRoute(it, tv, VolumeRoute(VolumeOutput.BOTH, bar))
        }
        val target = checkNotNull(active())
        var bound = 0
        val fallback = DeviceTransport { _, _, _, _ -> error("Unexpected fallback") }
        val commands = PhoneVolume(store, fallback, VolumeControls(), writes = { route ->
            assertEquals(target, route)
            bound++
            DeviceTransport { peer, method, path, _ ->
                if (method == "PUT") writes.add(peer.host) else assertTrue(path.endsWith("/tv_speakers"))
                DeviceReply(json("ITEMS" to JSONArray().put(json("VALUE" to "On"))), "test")
            }
        })
        assertEquals(VolumeResult(null, null), commands.press(target, "up") { true })
        assertEquals(1, bound)
        assertEquals(listOf("speaker", "first"), writes)
    }

    @Test
    fun everyTvUsesItsOwnInputListIncludingWhenItsPortsAreRenamed() {
        add("tv", "first")
        val first = checkNotNull(active())
        volume.press(first, "up") { true }
        assertEquals(listOf("first"), writes)
        add("tv", "second")
        assertFalse(volume.showingApp(first))
        assertNull(active())
        hdmiName = "first"
        assertNotNull(active())
        hdmiName = "second"
        assertNull(active())
        group()
        assertFalse(eligible())
        assertNull(volume.target())
    }

    @Test
    fun changingRemotesWhileInputsAreInFlightInvalidatesEvenAReturnToTheFirstTv() {
        val first = add("tv", "first")
        val target = checkNotNull(active())
        duringInputs = { add("tv", "second") }
        assertFalse(volume.showingApp(target))
        duringInputs = {}
        assertNull(active())
        store.update { selectDevice(it, first) }
        duringInputs = {
            val other = publicDevices(store.snapshot()).devices.single { it.id != first }
            store.update { selectDevice(it, other.id) }
            store.update { selectDevice(it, first) }
        }
        assertFalse(volume.showingApp(target))
        duringInputs = {}
        assertEquals(target, active())
        assertTrue(writes.isEmpty())
    }

    @Test
    fun onlyTheSelectedGroupsUniqueTvAndLinkedOutputCanReceiveButtons() {
        val tv = add("tv", "first")
        val bar = add("soundbar", "audio")
        group()
        assertTrue(eligible())
        volume.press(checkNotNull(active()), "up") { true }
        assertEquals(listOf("audio"), writes)
        store.update { saveVolumeRoute(it, tv, VolumeRoute()) }
        val old = checkNotNull(active())
        volume.press(old, "up") { true }
        assertEquals(listOf("audio", "first"), writes)
        store.update {
            it.saveGroup(null, "Screen", setOf(tv))
            it.chooseGroup(it.groups().single().id)
        }
        assertTrue(eligible())
        assertTrue(runCatching { volume.press(old, "up") { true } }.isFailure)
        volume.press(checkNotNull(active()), "down") { true }
        store.update { saveVolumeRoute(it, tv, VolumeRoute(VolumeOutput.SOUNDBAR, bar)) }
        assertFalse(eligible())
        assertNull(active())
        assertEquals(listOf("audio", "first", "first"), writes)
    }

    @Test
    fun changingGroupDuringABothOutputsAdjustmentCancelsTheSecondDevice() {
        val tv = add("tv", "first")
        val bar = add("soundbar", "audio")
        store.update { saveVolumeRoute(it, tv, VolumeRoute(VolumeOutput.BOTH, bar, sync = true)) }
        group()
        volume.press(checkNotNull(active()), "up") { true }
        assertEquals(listOf("audio", "first"), writes)
        afterWrite = { store.update { selectDevice(it, tv) } }
        val result = volume.press(checkNotNull(active()), "up") { true }
        assertNotNull(result.televisionError)
        assertEquals(listOf("audio", "first", "audio"), writes)
    }

    private class Queue : Executor {
        val pending = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) = pending.addLast(command)
        fun next() = pending.removeFirst().run()
    }

    @Test
    fun retirementRejectsQueuedKeysAndLevelsEvenWhenTheSameOutputReturnsBeforeMainRuns() {
        add("tv", "first")
        bluetooth = true
        val first = checkNotNull(active())
        val keys = Queue()
        val reads = Queue()
        val main = Queue()
        val published = mutableListOf<Int>()
        val panel = VolumePanel(keys, reads, main, { _, _ -> }, { volume }, published::add)
        panel.show(first)
        reads.next()
        panel.send("up")
        output = BluetoothVolume.SOUNDBAR
        panel.retire()
        panel.send("down")
        output = BluetoothVolume.TV
        assertEquals(first, active())
        keys.next()
        assertTrue(keys.pending.isEmpty())
        assertTrue(writes.isEmpty())
        main.next()
        main.next()
        assertTrue(published.isEmpty())
        panel.show(null)
        panel.show(active())
        level = 33
        reads.next()
        main.next()
        assertEquals(listOf(33), published)
    }

    @Test
    fun aBluetoothSoundbarCannotBorrowTheTvHandsetLevelOrPublishAfterRetirement() {
        val tv = add("tv", "first")
        bluetooth = true
        val current = checkNotNull(active())
        val reads = Queue()
        val main = Queue()
        val published = mutableListOf<Int>()
        val panel = VolumePanel(Queue(), reads, main, { _, _ -> }, { volume }, published::add)
        val samples = ArrayDeque<VolumeReadback.Read>()
        val handset = VolumeFeedback({ _, _ -> }, samples::addLast)
        handset.refresh()
        assertTrue(handset.receive(samples.removeFirst(), VolumeReading(76, 100, true)))
        panel.attach(tv, current.route, handset)
        panel.show(current)
        panel.retire()
        handset.press("up")(true)
        assertEquals(listOf(76), published)
        output = BluetoothVolume.SOUNDBAR
        panel.show(active())
        reads.next()
        main.next()
        assertEquals(listOf(76, 21), published)
    }

    @Test
    fun offlinePanelMeterDoesNotDelayAKeyOrItsReadback() {
        val tv = add("tv", "first")
        add("soundbar", "audio")
        store.update { selectDevice(it, tv) }
        val target = checkNotNull(active())
        val keys = Queue()
        val reads = Queue()
        val main = Queue()
        val timers = Queue()
        var now = 0L
        val panel = VolumePanel(keys, reads, main, { task, _ -> timers.execute(task) }, { volume }, {}, { now })
        audioOffline = true
        panel.show(target)
        reads.next()
        main.next()
        now = 6_000
        panel.show(target)
        assertTrue(reads.pending.isEmpty())
        now = 12_000
        panel.show(target)
        reads.next()
        main.next()
        now = 24_000
        panel.show(target)
        assertTrue(reads.pending.isEmpty())
        audioOffline = false
        panel.send("up")
        keys.next()
        main.next()
        assertEquals(listOf("audio"), writes)
        timers.next()
        reads.next()
        main.next()
        now = 30_000
        panel.show(target)
        assertEquals(1, reads.pending.size)
        panel.show(null)
        reads.next()
        main.next()
        assertTrue(reads.pending.isEmpty())
    }

    @Test
    fun thePhonePanelAndMatchingHandsetShareStepsAndOneRecheck() {
        val tv = add("tv", "first")
        val bar = add("soundbar", "speaker")
        store.update { selectDevice(it, tv) }
        val target = checkNotNull(active())
        assertEquals(bar, target.route.activeBarId)
        val keys = Queue()
        val reads = Queue()
        val main = Queue()
        val timers = Queue()
        val published = mutableListOf<Int>()
        val samples = ArrayDeque<VolumeReadback.Read>()
        val schedule = { task: Runnable, _: Long -> timers.execute(task) }
        val handset = VolumeFeedback(schedule, samples::addLast)
        val panel = VolumePanel(keys, reads, main, schedule, { volume }, published::add)
        handset.refresh()
        assertTrue(handset.receive(samples.removeFirst(), VolumeReading(12, 35, false)))
        val screen = panel.attach(tv, target.route, handset)
        assertTrue(published.isEmpty())
        panel.show(target)
        assertEquals(listOf(34), published)
        val first = handset.press("down")
        panel.send("down")
        assertEquals("10", handset.display.number)
        assertEquals(listOf(34, 31, 29), published)
        assertTrue(writes.isEmpty())
        panel.show(target)
        assertTrue(reads.pending.isEmpty())
        first(true)
        keys.next()
        main.next()
        assertEquals(listOf("speaker"), writes)
        timers.next()
        assertTrue(timers.pending.isEmpty())
        assertTrue(handset.receive(samples.removeFirst(), VolumeReading(10, 35, false)))
        assertTrue(reads.pending.isEmpty())
        screen.close()
        assertEquals(1, reads.pending.size)
        reads.next()
        main.next()
        assertEquals(21, published.last())
        handset.press("up")(true)
        assertEquals(21, published.last())
        panel.show(null)
    }

    @Test
    fun anUnrelatedRouteNeverReceivesThePanelsPredictedVolume() {
        val tv = add("tv", "first")
        val target = checkNotNull(active())
        val keys = Queue()
        val reads = Queue()
        val main = Queue()
        val timers = Queue()
        val published = mutableListOf<Int>()
        val schedule = { task: Runnable, _: Long -> timers.execute(task) }
        val panel = VolumePanel(keys, reads, main, schedule, { volume }, published::add)
        val screen = VolumeFeedback(schedule) { error("Read on the wrong remote") }
        val first = panel.attach("elsewhere", target.route, screen)
        panel.show(target)
        reads.next()
        main.next()
        assertEquals(listOf(21), published)
        val changed = panel.attach(tv, VolumeRoute(VolumeOutput.SOUNDBAR, "other"), screen)
        first.close()
        panel.send("up")
        assertEquals(listOf(21, 22), published)
        assertNull(screen.display.number)
        assertTrue(writes.isEmpty())
        keys.next()
        main.next()
        assertEquals(listOf("first"), writes)
        changed.close()
        panel.show(null)
        timers.next()
        assertTrue(reads.pending.isEmpty())
    }

    @Test
    fun burstWritesDoNotWaitForTheMeterAndOldResultsCannotOverwriteANewRoute() {
        val tv = add("tv", "first")
        val keys = Queue()
        val reads = Queue()
        val main = Queue()
        val levels = mutableListOf<Int>()
        val timers = Queue()
        val panel = VolumePanel(keys, reads, main, { task, _ -> timers.execute(task) }, { volume }, levels::add)
        panel.show(active())
        repeat(3) { panel.send("up") }
        repeat(3) { keys.next() }
        assertEquals(listOf("first", "first", "first"), writes)
        repeat(3) { main.next() }
        timers.next()
        assertTrue(timers.pending.isEmpty())
        assertEquals(1, reads.pending.size)
        reads.next()
        main.next()
        assertTrue(levels.isEmpty())
        assertEquals(1, reads.pending.size)
        level = 24
        reads.next()
        main.next()
        level = 34
        panel.show(active())
        reads.next()
        main.next()
        assertEquals(listOf(24, 34), levels)
        panel.show(active())
        reads.next()
        panel.send("down")
        // The old route displays the requested step before any key can leave the queue.
        assertEquals(listOf(24, 34, 33), levels)
        add("soundbar", "audio")
        store.update { selectDevice(it, tv) }
        panel.show(active())
        keys.next()
        main.next()
        main.next()
        level = 18
        reads.next()
        main.next()
        assertEquals(listOf(24, 34, 33, 18), levels)
        assertEquals(3, writes.size)
        panel.show(active())
        panel.show(null)
        reads.next()
        main.next()
        assertTrue(reads.pending.isEmpty())
        assertEquals(listOf(24, 34, 33, 18), levels)
    }
}
