/**
 * Checks the settings file saved outside Lumo: TV and soundbar copies survive a round trip, foreign
 * or damaged files are rejected whole, unsafe settings cannot enter through a file, and loading merges
 * into an archive by copy id without overfilling it. Pure JVM checks on synthetic copies and an
 * in-memory archive file; no device, network or Android storage is used.
 */
package app.lumoremote

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupFileTest {
    private val tvOwner = BackupProfile(WifiDevice.TV, "a".repeat(64), "Model-1", "b".repeat(64))
    private val barOwner = BackupProfile(WifiDevice.SOUNDBAR, "c".repeat(64), "Bar-1", "d".repeat(64))

    private fun tvCopy(id: Char, created: Long = 1000) =
        SettingsCopy(
            id.toString().repeat(32),
            tvOwner,
            created,
            CopyKind.SAVED,
            "hdmi5",
            listOf(
                SavedSetting(WifiDevice.TV, BACKUP_MODE, "Picture Mode", ControlKind.CHOICE, "PC"),
                SavedSetting(WifiDevice.TV, "picture/backlight", "Backlight", ControlKind.RANGE, "100"),
            ),
            0,
        )

    private val barCopy =
        SettingsCopy(
            "e".repeat(32),
            barOwner,
            2000,
            CopyKind.AUTOMATIC,
            "",
            listOf(SavedSetting(WifiDevice.SOUNDBAR, "audio/bass", "Bass", ControlKind.RANGE, "3")),
            0,
        )

    private fun rejected(bytes: ByteArray) {
        val failure = assertThrows(IllegalStateException::class.java) { decodeBackupFile(bytes) }
        assertEquals(Guidance(R.string.backup_file_invalid), (failure as GuidedFailure).reason)
    }

    @Test
    fun bothDeviceTypesSurviveARoundTrip() {
        val copies = mapOf(WifiDevice.TV to listOf(tvCopy('1')), WifiDevice.SOUNDBAR to listOf(barCopy))
        assertEquals(copies, decodeBackupFile(encodeBackupFile(copies)).copies)
        val tvOnly = decodeBackupFile(encodeBackupFile(mapOf(WifiDevice.TV to listOf(tvCopy('1'))))).copies
        assertEquals(emptyList<SettingsCopy>(), tvOnly[WifiDevice.SOUNDBAR])
    }

    @Test
    fun foreignDamagedOrUnsafeFilesAreRejectedWhole() {
        val good = JSONObject(encodeBackupFile(mapOf(WifiDevice.TV to listOf(tvCopy('1')))).decodeToString())
        rejected("not json".toByteArray())
        rejected(JSONObject(good.toString()).put("format", "other").toString().toByteArray())
        rejected(JSONObject(good.toString()).put("version", 2).toString().toByteArray())
        rejected((good.toString() + "{}").toByteArray())
        rejected(ByteArray(BACKUP_FILE_MAX_BYTES + 1) { ' '.code.toByte() })
        val duplicate = JSONObject(good.toString())
        duplicate.getJSONArray("tv").put(duplicate.getJSONArray("tv").getJSONObject(0))
        rejected(duplicate.toString().toByteArray())
        // A hand-edited file cannot smuggle in a network secret or another device type's setting.
        val secret = JSONObject(good.toString())
        secret.getJSONArray("tv").getJSONObject(0).getJSONArray("settings").getJSONObject(1)
            .put("path", "network/wifi_password")
        rejected(secret.toString().toByteArray())
        val misplaced = JSONObject(good.toString()).put("soundbar", good.getJSONArray("tv"))
        rejected(misplaced.toString().toByteArray())
    }

    @Test
    fun loadingMergesByIdNewestFirstAndRefusesToOverfill() {
        val file = MemoryFile()
        val library = BackupLibrary(file, MemoryFile(), MemoryFile())
        val archive = library.tv
        fun import(incoming: List<SettingsCopy>) =
            library.merge(encodeBackupFile(mapOf(WifiDevice.TV to incoming))).added
        archive.save(tvCopy('1', created = 1000))
        assertEquals(1, import(listOf(tvCopy('1', created = 1000), tvCopy('2', created = 3000))))
        assertEquals(0, import(listOf(tvCopy('2', created = 3000))))
        assertEquals(listOf('2', '1').map { it.toString().repeat(32) }, SettingsArchive(file).all().map { it.id })
        val before = file.read()
        val many = (1..96).map { tvCopy('f', created = it.toLong()).copy(id = "%032x".format(it + 16)) }
        val failure = assertThrows(IllegalArgumentException::class.java) { import(many) }
        assertEquals(Guidance(R.string.backup_full), (failure as GuidedFailure).reason)
        assertArrayEquals(before, file.read())
        assertTrue(SettingsArchive(file).all().size == 2)
    }
}
