/**
 * Checks group opt-in, migration, editing and command scope with a private in-memory store.
 * Synchronous JVM tests use a bounded worker pool for simulated key delivery. Failed assertions
 * expose invalid selections, stale membership or unexpected devices. No real device is used.
 */
package app.lumoremote

import java.util.Collections
import java.util.concurrent.Executors
import org.junit.Assert.*
import org.junit.Test

class DeviceGroupsTest {
    private val file = MemoryFile()
    private fun open() = DeviceStore(file, { "phone" }, { null }, {})
    private val store = open()

    private fun add(kind: String, host: String) = store.update {
        remember(it, kind, json("host" to host, "model" to kind, "pin" to "pin", "auth" to "test"))
    }

    private val tv = add("tv", "one")
    private val bar = add("soundbar", "bar")
    private val other = add("tv", "two")

    private fun create(name: String, vararg ids: String): DeviceGroup = store.update {
        it.saveGroup(null, name, ids.toSet())
        it.groups().last()
    }

    private fun select(group: DeviceGroup) = store.update {
        selectDevice(it, "all")
        it.chooseGroup(group.id)
        publicDevices(it)
    }

    @Test
    fun hiddenByDefaultAndLegacyGroupSelectionReturnsToLastTv() {
        val roster = publicDevices(open().snapshot())
        assertFalse(roster.showAllDevices)
        assertFalse(roster.groupAvailable)
        assertEquals(tv, roster.adjacentRemote(true))
        assertEquals(other, roster.copy(selected = tv).adjacentRemote(false))
        assertNull(roster.copy(selected = "all").adjacentRemote(true))
        assertThrows(IllegalArgumentException::class.java) { store.update { selectDevice(it, "all") } }
        assertThrows(IllegalArgumentException::class.java) { create("Room", tv) }
        store.update { it.put("selected", "all") }
        assertEquals(other, open().snapshot().string("selected"))
        assertFalse(open().snapshot().has("before_group"))
    }

    @Test
    fun unknownSavedTargetRequiresAnExplicitRemoteChoiceBeforeBroadcasting() {
        store.saveGroupVisible(true)
        val room = create("Kitchen", tv, bar)
        select(room)
        store.update { it.put("active_group", "missing") }
        val recovered = open()
        assertEquals(other, recovered.snapshot().string("selected"))
        assertNull(recovered.snapshot().groupTarget())
        assertEquals(listOf(room), recovered.snapshot().groups())
        assertFalse(recovered.snapshot().has("active_group"))
        recovered.update { selectDevice(it, "all") }
        assertTrue(recovered.snapshot().groupTarget()!!.everyone)
    }

    @Test
    fun switchPersistsAndHidingTheOpenGroupReturnsToTheLastIndividualRemote() {
        store.saveGroupVisible(true)
        store.update { selectDevice(it, bar) }
        val screen = create("Room", tv, bar)
        val roster = select(screen)
        assertEquals(screen, roster.groupTarget)
        assertEquals(tv, roster.activeTv?.id)
        assertEquals(screen, publicDevices(open().snapshot()).groupTarget)
        val hidden = store.saveGroupVisible(false)
        assertEquals(bar, hidden.selected)
        assertNull(hidden.groupTarget)
        assertFalse(publicDevices(open().snapshot()).showAllDevices)
        assertEquals(listOf(screen), store.saveGroupVisible(true).groups)
        assertEquals(screen, select(screen).groupTarget)
    }

    @Test
    fun validNamesAndMembersPersistAcrossEditsAndNetworkMoves() {
        store.saveGroupVisible(true)
        val original = create("  Main room ", tv, bar)
        assertEquals("Main room", original.name)
        val second = create("Evening", bar, other)
        for (name in listOf("", "  ", "A\nB", "x".repeat(25), "MAIN ROOM", "All devices"))
            assertThrows(IllegalArgumentException::class.java) { create(name, tv) }
        assertThrows(IllegalArgumentException::class.java) { create("New") }
        assertThrows(IllegalArgumentException::class.java) { create("New", tv, "gone") }
        assertThrows(IllegalArgumentException::class.java) { store.update { it.chooseGroup(original.id) } }
        select(original)
        store.update {
            it.saveGroup(original, "Day", setOf(bar))
            it.rows("devices").single { row -> row.string("id") == bar }.put("host", "wired")
        }
        val edited = publicDevices(open().snapshot())
        assertNull(edited.activeTv)
        assertEquals(original.copy(name = "Day", members = setOf(bar)), edited.groupTarget)
        assertEquals(second, edited.groups.last())
        assertThrows(IllegalArgumentException::class.java) { store.update { it.deleteGroup(original) } }
        assertThrows(IllegalArgumentException::class.java) { store.update { it.chooseGroup("gone") } }
        store.update { it.deleteGroup(edited.groupTarget!!) }
        val after = publicDevices(open().snapshot())
        assertEquals(other, after.selected)
        assertEquals(listOf(second), after.groups)
        assertEquals(3, after.devices.size)
        assertNull(after.groupTarget)
    }

    @Test
    fun removingDevicesShrinksGroupsAndNeverExpandsAnEmptyGroupToEveryone() {
        store.saveGroupVisible(true)
        val room = create("Room", tv, bar)
        val additional = add("soundbar", "spare")
        select(room)
        store.update { removeDevice(it, bar) }
        assertEquals(setOf(tv), open().snapshot().groupTarget()?.members)
        store.update { removeDevice(it, tv) }
        val left = publicDevices(open().snapshot())
        assertEquals(additional, left.selected)
        assertTrue(left.groups.isEmpty())
        assertNull(left.groupTarget)
        store.update { selectDevice(it, "all") }
        store.update { removeDevice(it, additional) }
        assertEquals(other, store.snapshot().string("selected"))
        assertTrue(publicDevices(store.snapshot()).showAllDevices)
        assertFalse(store.snapshot().groupAvailable())
        assertNull(store.snapshot().groupTarget())
    }

    @Test
    fun groupKeysReachExactlyTheCheckedDevicesAndRejectStaleOrDuplicateTargets() {
        store.saveGroupVisible(true)
        val room = create("TVs", tv, other)
        val speaker = create("Sound", bar)
        select(room)
        val calls = Collections.synchronizedList(mutableListOf<String>())
        val net = DeviceTransport { peer, method, path, _ ->
            assertEquals("PUT", method)
            assertEquals("/key_command/", path)
            calls.add(peer.host)
            DeviceReply(json(), "pin")
        }
        val pool = Executors.newFixedThreadPool(3)
        try {
            val remote = GroupRemote(net, pool, SoundbarStandby { 0L })
            val paired = store.snapshot().rows("devices").map(PairedDevice::read)
            val members = paired.filter { it.id in room.members }
            for (key in groupKeys) {
                calls.clear()
                assertTrue(remote.send(members, key, room).all { it.error == null })
                assertEquals(listOf("one", "two"), calls.sorted())
            }
            calls.clear()
            assertThrows(IllegalArgumentException::class.java) { remote.send(paired, "power-on", room) }
            assertThrows(IllegalArgumentException::class.java) { remote.send(members, "mute", room) }
            val duplicate = listOf(members[0], members[0])
            assertThrows(IllegalArgumentException::class.java) { remote.send(duplicate, "power-on", room) }
            assertTrue(calls.isEmpty())
            select(speaker)
            remote.send(paired.filter { it.id == bar }, "power-on", speaker)
            assertEquals(listOf("bar"), calls)
            store.update { it.chooseGroup("all") }
            assertEquals(setOf(tv, other, bar), store.snapshot().groupTarget()?.members)
        } finally {
            pool.shutdownNow()
        }
    }
}
