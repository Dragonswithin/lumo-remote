/**
 * Checks how app settings travel in the settings file on the JVM. Storage is in memory. Loading must keep
 * choices made on the phone, and a damaged file or failed save must change nothing.
 */
package app.lumoremote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AppPreferencesTest {
    private val file = MemoryFile()
    private val appearance = RemoteAppearance(HandsetTheme.AURORA, true)
    private val placement = RemotePlacement(flipped = true, bottom = true)
    private fun open(file: MemoryFile = MemoryFile()) = DeviceStore(file, { "fixture" }, { null }, {})
    private fun library(store: DeviceStore) =
        BackupLibrary(MemoryFile(), MemoryFile(), MemoryFile(), ShortcutBackup(store), PreferenceBackup(store))
    private fun roster(store: DeviceStore) = publicDevices(store.snapshot())

    private fun customized() = open().apply {
        saveAppearance(appearance)
        savePlacement(placement)
        saveAutoDim(false)
        saveAutoDimLevel(12)
        saveFullScreen(false)
        saveShowChannels(true)
        saveGroupVisible(true)
    }

    @Test
    fun everyAppSettingReturnsOnANewPhone() {
        val source = customized()
        val saved = library(source).inventory()
        assertEquals(9, saved.preferences.values.size)
        val fresh = open()
        assertTrue(library(fresh).inventory().empty)
        val loaded = library(fresh).merge(saved.encode())
        assertTrue(loaded.preferences && loaded.changed)
        assertEquals(roster(source), roster(fresh))
        assertEquals(saved.preferences, loaded.inventory.preferences)
        val revision = fresh.revision
        assertFalse(library(fresh).merge(saved.encode()).changed)
        assertEquals(revision, fresh.revision)
    }

    @Test
    fun choicesMadeOnThisPhoneStayAndTheRestAreFilledIn() {
        val phone = open()
        phone.saveAppearance(RemoteAppearance(HandsetTheme.DAYLIGHT))
        phone.saveAutoDimLevel(20)
        library(phone).merge(library(customized()).inventory().encode())
        val result = roster(phone)
        assertEquals(RemoteAppearance(HandsetTheme.DAYLIGHT, true), result.appearance)
        assertEquals(20, result.autoDimLevel)
        assertEquals(placement, result.placement)
        assertFalse(result.autoDim || result.fullScreen)
        assertTrue(result.showAllDevices)
    }

    @Test
    fun defaultsAndOlderFilesChangeNothing() {
        val store = customized()
        val before = roster(store)
        val defaults = open().apply { saveAppearance(RemoteAppearance()); saveAutoDim(true); saveFullScreen(true) }
        assertTrue(library(defaults).inventory().empty)
        assertFalse(library(store).merge(BackupInventory().encode()).changed)
        assertEquals(before, roster(store))
    }

    @Test
    fun aMistypedSettingRefusesTheFileAndAnUnknownOneIsSkipped() {
        val body = JSONObject(library(customized()).inventory().encode().decodeToString())
        fun with(preferences: Any) =
            JSONObject(body.toString()).put("preferences", preferences).toString().toByteArray()
        for (damaged in listOf("true", json("flip_controls" to "true"), json("auto_dim_level" to true)))
            assertThrows(IllegalStateException::class.java) { decodeBackupFile(with(damaged)) }
        val newer = json("remote_theme" to "future", "auto_dim_level" to 99, "future" to 1, "align_bottom" to true)
        assertEquals(mapOf("align_bottom" to true), decodeBackupFile(with(newer)).preferences.values)
    }

    @Test
    fun aFailedSaveKeepsThePhonesSettings() {
        val store = open(file)
        val before = roster(store)
        val bytes = library(customized()).inventory().encode()
        file.fail = true
        val error = runCatching { library(store).merge(bytes) }.exceptionOrNull()
        assertEquals(R.string.backup_save_failed, (error as GuidedFailure).reason.id)
        assertEquals(before, roster(store))
    }
}
