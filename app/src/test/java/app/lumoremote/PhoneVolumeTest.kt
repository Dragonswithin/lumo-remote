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
                "audio" -> json("CNAME" to "volume", "VALUE" to level, "MAXIMUM" to 100)
                "tv_speakers" -> json("CNAME" to "tv_speakers", "VALUE" to "On")
                else -> error("Unexpected call to $path")
            }
        }
        DeviceReply(json("ITEMS" to JSONArray().put(item)), "test")
    }, VolumeControls())

    private fun group() = store.update {
        setGroupVisible(it, true)
        selectDevice(it, "all")
    }

    private fun active() = volume.target()?.takeIf(volume::showingApp)

    private fun eligible() = publicDevices(store.snapshot()).monitorPlan(false, true, true).volumeKeys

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
    fun burstWritesDoNotWaitForTheMeterAndOldResultsCannotOverwriteANewRoute() {
        val tv = add("tv", "first")
        val keys = Queue()
        val reads = Queue()
        val main = Queue()
        val levels = mutableListOf<Int>()
        val panel = VolumePanel(keys, reads, main, { volume }, levels::add)
        panel.show(active())
        repeat(3) { panel.send("up") }
        repeat(3) { keys.next() }
        assertEquals(listOf("first", "first", "first"), writes)
        repeat(3) { main.next() }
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
        add("soundbar", "audio")
        store.update { selectDevice(it, tv) }
        panel.show(active())
        keys.next()
        main.next()
        main.next()
        level = 18
        reads.next()
        main.next()
        assertEquals(listOf(24, 34, 18), levels)
        assertEquals(3, writes.size)
        panel.show(active())
        panel.show(null)
        reads.next()
        main.next()
        assertTrue(reads.pending.isEmpty())
        assertEquals(3, levels.size)
    }
}
