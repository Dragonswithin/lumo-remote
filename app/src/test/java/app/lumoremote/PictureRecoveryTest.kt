/**
 * Checks recovery across interrupted preset edits on synthetic TVs. Synchronous in-memory scans
 * and storage never contact a device. JUnit fails if an unprotected write escapes.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class PictureRecoveryTest {
    private val tv = TvBackupFixture()
    private val brightness = "picture/brightness"
    private val color = "picture/more_picture/color_temperature"

    @Test
    fun anInterruptedTemporaryEditShouldHaveARecoveryCopyOfItsActualBase() {
        val initial = tv.modes
        tv.modes += "Evening"
        tv.values[BACKUP_MODE] = "Evening"
        tv.values[brightness] = 35
        val source = tv.save()
        tv.modes = initial
        tv.values[BACKUP_MODE] = "Standard"
        tv.values[brightness] = 60
        tv.requiresEdit = true
        val plan = tv.preview(source).copy(base = "Cinema")
        var active = true
        tv.afterWrite = { if (tv.writes.last() == brightness) active = false }
        tv.backups.restore(tv.target, plan, plan.selectable, { active }) { _, _ -> }
        assertEquals("Cinema*", tv.values[BACKUP_MODE])
        assertTrue(tv.saveNames.isEmpty())
        val reopened = SettingsBackups(tv.store, tv, SettingsArchive(tv.file), Any())
        tv.input = "hdmi2"
        assertNull(reopened.observe(tv.target, tv.input) { true })
        tv.input = "hdmi1"
        val offer = checkNotNull(reopened.observe(tv.target, tv.input) { true })
        assertTrue(offer.recovery)
        assertEquals("Cinema", offer.copy.pictureMode)
        tv.afterWrite = {}
        val planAgain = reopened.preview(tv.target, offer.copy.id) { true }
        val report = reopened.restore(tv.target, planAgain, setOf(brightness), { true }) { _, _ -> }
        assertTrue(report.problems.isEmpty())
        assertEquals(50, tv.values[brightness])
        val savedLevels = tv.archive.all().filter { it.kind == CopyKind.BEFORE_RESTORE }
            .associate { copy -> copy.pictureMode to copy.settings.find { it.path == brightness }?.value }
        assertTrue(
            "Live brightness = ${tv.values[brightness]}, recorded levels = $savedLevels",
            tv.values[brightness] == 50 || savedLevels["Cinema"] == "50",
        )
    }

    @Test
    fun restoreShouldNotWriteAValueMissingFromTheDestinationModeRecoveryCopy() {
        val source = tv.save()
        tv.values[BACKUP_MODE] = "Standard"
        tv.values[color] = "Cool"
        val plan = tv.preview(source)
        tv.afterWrite = { if (tv.writes.last() == BACKUP_MODE) tv.missingFolder = "picture/more_picture" }
        // Simulate a single unavailable menu during the second recovery scan.
        val transport = DeviceTransport { peer, method, path, body ->
            try {
                tv.exchange(peer, method, path, body)
            } catch (e: RemoteException) {
                tv.missingFolder = ""
                throw e
            }
        }
        val backups = SettingsBackups(tv.store, transport, tv.archive, Any())
        val result = backups.restore(tv.target, plan, setOf(BACKUP_MODE, color), { true }) { _, _ -> }
        assertTrue("The simulated device completed all updates", result.problems.isEmpty() && result.recoverySaved)
        val recovery = tv.archive.all().find { it.kind == CopyKind.BEFORE_RESTORE && it.pictureMode == "Cinema" }
        assertTrue(
            "Writes = ${tv.writes}, destination recovery = ${recovery?.settings?.map { it.path }}",
            color !in tv.writes || recovery?.settings?.any { it.path == color } == true,
        )
    }

    @Test
    fun aSilentWriteFailureWhileSavingTheDestinationSnapshotBlocksAllLevelChanges() {
        val copy = tv.save()
        tv.values[BACKUP_MODE] = "Standard"
        tv.values[color] = "Cool"
        val preview = tv.preview(copy)
        val storage = object : SavedFile by tv.file {
            override fun replace(bytes: ByteArray) {
                if (tv.writes.isEmpty()) tv.file.replace(bytes)
            }
        }
        val backups = SettingsBackups(tv.store, tv, SettingsArchive(storage), Any())
        val result = backups.restore(tv.target, preview, setOf(BACKUP_MODE, color), { true }) { _, _ -> }
        assertEquals(R.string.backup_save_failed, result.modeProblem?.id)
        assertEquals(listOf(BACKUP_MODE), tv.writes)
        assertEquals("Cool", tv.values[color])
    }

    @Test
    fun permanentlyMissingMenuStopsBeforeChangingAnyLevels() {
        val copy = tv.save()
        tv.values[BACKUP_MODE] = "Standard"
        tv.values[color] = "Cool"
        val preview = tv.preview(copy)
        tv.afterWrite = { tv.missingFolder = "picture/more_picture" }
        val result = tv.restore(preview, setOf(BACKUP_MODE, color))
        assertEquals(R.string.backup_mode_incomplete, result.modeProblem?.id)
        assertEquals(listOf(BACKUP_MODE), tv.writes)
        assertTrue(result.problems.any { it.path == color })
    }

    @Test
    fun cancellationAtEachStageLeavesARecoveryForEveryTemporaryWrite() {
        for (cut in 1..6) {
            val display = TvBackupFixture()
            val original = display.modes
            display.modes += "Evening"
            display.values[BACKUP_MODE] = "Evening"
            display.values[brightness] = 35
            val saved = display.save()
            display.modes = original
            display.values[BACKUP_MODE] = "Standard"
            display.values[brightness] = 60
            display.requiresEdit = true
            val preview = display.preview(saved).copy(base = "Cinema")
            display.backups.restore(
                display.target, preview, preview.selectable, { display.writes.size < cut },
            ) { _, _ -> }
            assertEquals(cut, display.writes.size)
            val recovery = display.archive.all().filter { it.kind == CopyKind.BEFORE_RESTORE }
            fun level(name: String) = recovery.single { it.pictureMode == name }
                .settings.single { it.path == brightness }.value
            assertEquals("60", level("Standard"))
            if (cut >= 2) assertEquals("50", level("Cinema"))
        }
    }
}
