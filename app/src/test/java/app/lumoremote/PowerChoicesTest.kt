/**
 * Checks each device's power choices and how they travel in the settings file, on the JVM with in-memory
 * storage. Loading must never replace a choice made on the phone or link the wrong device.
 */
package app.lumoremote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PowerChoicesTest {
    private fun open() = DeviceStore(MemoryFile(), { "fixture" }, { null }, {})
    private fun library(store: DeviceStore) =
        BackupLibrary(MemoryFile(), MemoryFile(), MemoryFile(), ShortcutBackup(store), PreferenceBackup(store))

    private fun DeviceStore.add(kind: String, host: String) = update {
        remember(it, kind, json("host" to host, "pin" to host, "auth" to "token", "serial" to "serial-$host"))
    }

    private fun DeviceStore.device(id: String) = publicDevices(snapshot()).devices.single { it.id == id }

    @Test
    fun aTvFollowsItsVolumeSoundbarUntilTheLinkIsChosen() {
        val store = open()
        val bar = store.add("soundbar", "bar")
        val tv = store.add("tv", "tv")
        assertEquals(setOf(bar), store.device(tv).powerWith)
        assertTrue(store.device(bar).powerWith.isEmpty())
        store.update { saveVolumeRoute(it, tv, VolumeRoute(VolumeOutput.TV, bar)) }
        assertTrue(store.device(tv).powerWith.isEmpty())
        store.update { setPowerPartner(it, tv, bar, true) }
        assertEquals("The TV keeps its own volume", setOf(bar), store.device(tv).powerWith)
        store.update { setPowerPartner(it, tv, bar, false) }
        store.update { saveVolumeRoute(it, tv, VolumeRoute(VolumeOutput.SOUNDBAR, bar)) }
        assertTrue("An unlinked soundbar stays unlinked", store.device(tv).powerWith.isEmpty())
    }

    @Test
    fun aSamsungTvStartsUnlinked() {
        val store = open()
        val bar = store.add("soundbar", "bar")
        val tv = store.add("tv", "tv")
        store.update { state -> state.rows("devices").single { it.string("id") == tv }.put("maker", "samsung") }
        assertTrue(store.device(tv).powerWith.isEmpty())
        store.update { setPowerPartner(it, tv, bar, true) }
        assertEquals(setOf(bar), store.device(tv).powerWith)
    }

    @Test
    fun onlyTheSelectedRemoteChangesAndLinksJoinATvAndASoundbar() {
        val store = open()
        val bar = store.add("soundbar", "bar")
        val other = store.add("tv", "other")
        val tv = store.add("tv", "tv")
        fun refused(change: (JSONObject) -> Unit) =
            assertThrows(IllegalArgumentException::class.java) { store.update(change) }
        refused { setPowerOnOpen(it, bar, true) }
        refused { setPowerPartner(it, bar, tv, true) }
        refused { setPowerPartner(it, tv, other, true) }
        refused { setPowerPartner(it, tv, "missing", true) }
        store.update { setPowerOnOpen(it, tv, true) }
        assertEquals(listOf(tv), publicDevices(store.snapshot()).devices.filter { it.powerOnOpen }.map { it.id })
        store.update { setPowerPartner(it, tv, bar, true) }
        store.update { removeDevice(it, bar) }
        assertTrue(store.device(tv).powerWith.isEmpty())
    }

    private fun customized() = open().apply {
        val bar = add("soundbar", "bar")
        val tv = add("tv", "tv")
        update { setPowerOnOpen(it, tv, true) }
        update { selectDevice(it, bar); setPowerPartner(it, bar, tv, true) }
    }

    @Test
    fun choicesReturnToTheSameDevicesOnceBothArePaired() {
        val bytes = library(customized()).inventory().encode()
        assertFalse("Pairing IDs stay private", "serial-tv" in bytes.decodeToString())
        val phone = open()
        val bar = phone.add("soundbar", "bar")
        phone.add("tv", "stranger")
        assertFalse(library(phone).merge(bytes).changed)
        val tv = phone.add("tv", "tv")
        assertTrue(library(phone).merge(bytes).preferences)
        assertTrue(phone.device(tv).powerOnOpen)
        assertEquals(setOf(tv), phone.device(bar).powerWith)
        val revision = phone.revision
        assertFalse(library(phone).merge(bytes).changed)
        assertEquals(revision, phone.revision)
    }

    @Test
    fun loadingKeepsChoicesMadeOnThisPhone() {
        val phone = open()
        val bar = phone.add("soundbar", "bar")
        val tv = phone.add("tv", "tv")
        phone.update { setPowerOnOpen(it, tv, true); setPowerOnOpen(it, tv, false) }
        phone.update { selectDevice(it, bar); setPowerPartner(it, bar, tv, false) }
        assertFalse(library(phone).merge(library(customized()).inventory().encode()).changed)
        assertFalse(phone.device(tv).powerOnOpen)
        assertTrue(phone.device(bar).powerWith.isEmpty())
    }

    @Test
    fun aDamagedChoiceRefusesTheFile() {
        val body = JSONObject(library(customized()).inventory().encode().decodeToString())
        val key = "a".repeat(64)
        for (power in listOf<Any>("on", json("tv" to json("on_open" to true)), json(key to json("on_open" to "yes")),
            json(key to json("on_open" to true, "with" to "all")))) {
            body.put("preferences", json("power" to power))
            assertThrows(IllegalStateException::class.java) { decodeBackupFile(body.toString().toByteArray()) }
        }
    }
}
