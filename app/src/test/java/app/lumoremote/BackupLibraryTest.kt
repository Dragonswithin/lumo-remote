/**
 * Host regression expectations for copies and recovery. All devices and private storage are
 * simulated on the JUnit worker. JUnit rejects incomplete or ambiguous results.
 */
package app.lumoremote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BackupLibraryTest {
    private val tv = TvBackupFixture()
    private val bar = WifiDevice.SOUNDBAR

    private fun fileWithOneTv() = encodeBackupFile(mapOf(WifiDevice.TV to listOf(tv.save())))

    private fun barCopy(index: Int) = SettingsCopy(
        "%032x".format(index), BackupProfile(bar, "b".repeat(64), "Example", "d".repeat(64)),
        1000L + index, CopyKind.SAVED, "",
        listOf(SavedSetting(bar, "audio/bass", "Bass", ControlKind.RANGE, "1")), 0,
    )

    @Test
    fun wrongSectionTypeShouldRejectTheFile() {
        val damaged = JSONObject(fileWithOneTv().decodeToString()).put("soundbar", JSONObject())
        assertThrows(IllegalStateException::class.java) { decodeBackupFile(damaged.toString().toByteArray()) }
    }

    @Test
    fun aHeaderWithoutAnySectionsShouldFail() {
        val damaged = JSONObject(fileWithOneTv().decodeToString()).also { it.remove("tv") }
        assertThrows(IllegalStateException::class.java) { decodeBackupFile(damaged.toString().toByteArray()) }
    }

    @Test
    fun aFractionalVersionShouldNotBeReadAsVersionOne() {
        val damaged = JSONObject(fileWithOneTv().decodeToString()).put("version", 1.9)
        assertThrows(IllegalStateException::class.java) { decodeBackupFile(damaged.toString().toByteArray()) }
    }

    @Test
    fun oversizedSecondArchiveIsRejectedBeforeEitherDiskWrite() {
        val fields = List(480) { SavedSetting(bar, "input/port$it", "名".repeat(90), ControlKind.TEXT, "Receiver") }
        val copies = (1..40).map { barCopy(it).copy(settings = fields) }
        val first = MemoryFile()
        val second = MemoryFile()
        val journal = MemoryFile()
        val library = BackupLibrary(first, second, journal)
        library.tv.save(tv.save())
        library.bar.save(barCopy(90))
        val previous = listOf(first, second).map { it.read() }
        val bytes = encodeBackupFile(mapOf(WifiDevice.TV to listOf(tv.save()), bar to copies))
        val error = runCatching { library.merge(bytes) }.exceptionOrNull()
        assertEquals(R.string.backup_full, (error as GuidedFailure).reason.id)
        assertArrayEquals(previous[0], first.read())
        assertArrayEquals(previous[1], second.read())
        assertEquals(2, BackupLibrary(first, second, journal).inventory().count)
    }

    private fun testBoth(full: Boolean) {
        val incoming = TvBackupFixture().save()
        val bytes = encodeBackupFile(mapOf(WifiDevice.TV to listOf(incoming), bar to listOf(barCopy(200))))
        val barFile = MemoryFile()
        val library = BackupLibrary(tv.file, barFile, MemoryFile())
        if (full) library.merge(encodeBackupFile(mapOf(bar to (1..96).map(::barCopy)))) else barFile.fail = true

        val error = runCatching { library.merge(bytes) }.exceptionOrNull()
        val expected = if (full) R.string.backup_full else R.string.backup_save_failed
        assertEquals(expected, (error as GuidedFailure).reason.id)
        assertEquals(if (full) 96 else 0, SettingsArchive(barFile, bar).all().size)
        assertEquals("TV copies after a combined import failed", 0, SettingsArchive(tv.file).all().size)
    }

    @Test
    fun aFullSecondArchiveShouldLeaveTheFirstUnchanged() = testBoth(true)

    @Test
    fun aSecondWriteFailureShouldLeaveTheFirstUnchanged() = testBoth(false)

    @Test
    fun aNewAutomaticCopyShouldNotHideAnImportedRecoveryOffer() {
        val incoming = TvBackupFixture().save()
        val fresh = TvBackupFixture()
        fun offer() = fresh.backups.observe(fresh.target, fresh.input) { true }
        assertNull(offer())
        assertEquals(CopyKind.AUTOMATIC, fresh.archive.all().single().kind)
        val bytes = encodeBackupFile(mapOf(WifiDevice.TV to listOf(incoming)))
        val library = BackupLibrary(fresh.file, MemoryFile(), MemoryFile())
        assertEquals(1, library.merge(bytes).added)
        val reopened = SettingsBackups(fresh.store, fresh, library.tv, Any())
        assertEquals(2, library.tv.all().size)
        val offer = reopened.observe(fresh.target, fresh.input) { true }
        assertEquals("Imported copy offered to the new pairing", incoming.id, offer?.copy?.id)
    }

    @Test
    fun importBeforeAutomaticCopyShouldOfferRecovery() {
        val incoming = TvBackupFixture().save()
        val bytes = encodeBackupFile(mapOf(WifiDevice.TV to listOf(incoming)))
        val library = BackupLibrary(tv.file, MemoryFile(), MemoryFile())
        assertEquals(1, library.merge(bytes).added)
        val reopened = SettingsBackups(tv.store, tv, library.tv, Any())
        val offer = reopened.observe(tv.target, tv.input) { true }
        assertEquals(incoming, offer?.copy)
    }

    @Test
    fun nullSectionOrNonIntegerVersionFailsBeforeAnyWrite() {
        val bytes = fileWithOneTv()
        val library = BackupLibrary(MemoryFile(), MemoryFile(), MemoryFile())
        for ((key, value) in listOf("soundbar" to JSONObject.NULL, "version" to "1", "version" to 1.25)) {
            val broken = JSONObject(bytes.decodeToString()).put(key, value).toString().toByteArray()
            assertThrows(IllegalStateException::class.java) { library.merge(broken) }
            assertEquals(0, library.inventory().count)
        }
    }

    @Test
    fun aLateWriteErrorReportsSuccessOnlyAfterBothFilesVerify() {
        val first = MemoryFile()
        val second = MemoryFile()
        val journal = MemoryFile()
        val unreliable = object : SavedFile by second {
            override fun replace(bytes: ByteArray) {
                second.replace(bytes)
                throw java.io.IOException("Lost confirmation")
            }
        }
        val library = BackupLibrary(first, unreliable, journal)
        val bytes = encodeBackupFile(mapOf(WifiDevice.TV to listOf(tv.save()), bar to listOf(barCopy(55))))
        val result = library.merge(bytes)
        assertEquals(2, result.added)
        assertEquals(result.inventory, BackupLibrary(first, second, journal).inventory())
        assertTrue(journal.read().isEmpty())
    }

    @Test
    fun crashBetweenArchiveCommitsUndoesTheFirstButCompletedPairSurvives() {
        for (committed in listOf(false, true)) {
            val first = MemoryFile()
            val second = MemoryFile()
            val journal = MemoryFile()
            val interrupted = object : SavedFile by second {
                override fun replace(bytes: ByteArray) {
                    if (committed) second.replace(bytes)
                    throw AssertionError("Simulated process exit")
                }
            }
            val initial = tv.save()
            val other = tv.save()
            val library = BackupLibrary(first, interrupted, journal)
            library.tv.save(initial)
            val previous = first.read()
            val bytes = encodeBackupFile(mapOf(WifiDevice.TV to listOf(other), bar to listOf(barCopy(55))))
            assertThrows(AssertionError::class.java) { library.merge(bytes) }
            val reopened = BackupLibrary(first, second, journal)
            val inventory = reopened.inventory()
            assertEquals(if (committed) 3 else 1, inventory.count)
            if (!committed) assertArrayEquals(previous, first.read())
            assertTrue(journal.read().isEmpty())
            assertEquals(if (committed) 0 else 2, reopened.merge(bytes).added)
        }
    }
}
