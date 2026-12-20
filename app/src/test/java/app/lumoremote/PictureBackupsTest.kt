/**
 * Verifies named picture backups and restore on a simulated TV. JVM tests run synchronously on
 * in-memory settings and archives. Any unintended device write or missing copy fails the test.
 */
package app.lumoremote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PictureBackupsTest {
    private val tv = TvBackupFixture()
    private val brightness = "picture/brightness"
    private val sound = "audio/tv_speakers"
    private val save = "$EDIT_MODES/$SAVE_MODE"
    private val title = "Movie night"

    private fun observe() = tv.backups.observe(tv.target, tv.input) { true }

    private fun missingMode(): SettingsCopy {
        val modes = tv.modes
        tv.modes += "$title*"
        tv.values[BACKUP_MODE] = "$title*"
        tv.values[brightness] = 35
        val saved = tv.save()
        tv.modes = modes
        tv.values[BACKUP_MODE] = "Standard"
        tv.values[brightness] = 50
        return saved
    }

    @Test
    fun changingModesOnOneInputKeepsEachAutomaticCopyWithoutSendingKeys() {
        tv.modes += "Evening"
        observe()
        val first = tv.archive.all().single()
        assertEquals(false, first.customMode)
        tv.values[BACKUP_MODE] = "Evening"
        tv.values[brightness] = 35
        observe()
        assertEquals(listOf("Evening", "Cinema"), tv.archive.all().map { it.pictureMode })
        assertEquals(true, tv.archive.all().first().customMode)
        tv.values[BACKUP_MODE] = "EVENING*"
        tv.values[brightness] = 45
        tv.backups.changed(tv.target)
        observe()
        val saved = SettingsArchive(tv.file).all()
        assertEquals(2, saved.size)
        assertEquals(first, saved.last())
        assertEquals("45", saved.first().settings.single { it.path == brightness }.value)
        tv.values[BACKUP_MODE] = "Cinema*"
        tv.values[brightness] = 40
        observe()
        assertEquals(2, tv.archive.all().size)
        assertEquals("40", tv.archive.all().first().settings.single { it.path == brightness }.value)
        assertEquals(saved.first(), tv.archive.all().last())
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun anIncompleteFactoryListIsNotEvidenceForCreatingACustomMode() {
        fun names(vararg values: Any) = json("SYSTEM_PICTURE_MODES" to JSONArray(values.toList())).picturePresets()
        assertEquals(listOf("Standard", "Cinema"), names("Standard", "Cinema"))
        assertTrue(names("Standard", 42).isEmpty())
        assertTrue(names("Cinema", "bad\nname").isEmpty())
        assertEquals(listOf("Cinema"), names("Cinema*"))
        assertTrue(JSONObject().picturePresets().isEmpty())
    }

    @Test
    fun oldArchiveWithoutModeClassificationStillKnowsTheName() {
        val copy = tv.save()
        val json = JSONObject(tv.file.read().decodeToString())
        json.getJSONArray("copies").getJSONObject(0).remove("customMode")
        tv.file.replace(json.toString().toByteArray())
        val saved = SettingsArchive(tv.file).all().single()
        assertEquals(copy.copy(customMode = null), saved)
        assertEquals("Cinema", saved.pictureMode)
    }

    @Test
    fun manualAutomaticAndBeforeResetCopiesNeverSwitchToReadOtherModes() {
        tv.modes += listOf("Day", "Night")
        tv.values[BACKUP_MODE] = "Day"
        tv.save()
        observe()
        tv.values[BACKUP_MODE] = "Night"
        tv.backups.save(tv.target, { true }, reset = true)
        assertEquals(listOf("Night", "Day", "Day"), tv.archive.all().map { it.pictureMode })
        assertTrue(tv.writes.isEmpty())
        assertTrue(tv.reads.none { it.contains(EDIT_MODES) })
    }

    @Test
    fun recreatesAnOlderMissingModeWithoutEditingTheCurrentPreset() {
        val original = missingMode()
        val copy = tv.archive.save(original.copy(id = uid(), customMode = null))
        val plan = tv.preview(copy)
        assertEquals(title, plan.newMode)
        assertEquals("Standard", plan.base)
        assertEquals(listOf("Standard", "Cinema"), plan.bases)
        assertTrue(tv.writes.isEmpty())
        val result = tv.restore(plan)
        assertEquals(2, result.updated)
        assertEquals(title, result.createdMode)
        assertTrue(result.problems.isEmpty())
        assertEquals(listOf(title), tv.saveNames)
        assertEquals(listOf("Standard" to save, title to brightness), tv.writesByMode)
        assertEquals(title, tv.values[BACKUP_MODE])
        assertEquals(35, tv.values[brightness])
        val recovery = tv.archive.all().first()
        assertEquals(CopyKind.BEFORE_RESTORE, recovery.kind)
        assertEquals("Standard", recovery.pictureMode)
        assertTrue(tv.restore(tv.preview(recovery)).problems.isEmpty())
        assertEquals("Standard", tv.values[BACKUP_MODE])
        assertEquals(50, tv.values[brightness])
        assertTrue(title in tv.modes)
    }

    @Test
    fun matchingSlidersOnAModifiedFactoryPresetStillRestoreTheMissingName() {
        val copy = missingMode()
        tv.values[BACKUP_MODE] = "Cinema*"
        tv.values[brightness] = 35
        tv.requiresEdit = true
        val plan = tv.preview(copy)
        assertEquals("Cinema", plan.base)
        val result = tv.restore(plan)
        assertEquals(1, result.updated)
        assertEquals(listOf("Cinema*" to save), tv.writesByMode)
        assertTrue(result.problems.isEmpty())
        assertEquals(title, tv.values[BACKUP_MODE])
        assertEquals(35, tv.values[brightness])
        assertEquals("Cinema", tv.archive.all().first().pictureMode)
    }

    @Test
    fun aLockedSelectorStillIdentifiesTheSnapshotButCannotSwitchNames() {
        tv.readonly = BACKUP_MODE
        val saved = tv.save()
        assertEquals("Cinema", saved.pictureMode)
        tv.values[brightness] = 22
        val same = tv.preview(saved)
        assertFalse(BACKUP_MODE in same.selectable)
        assertTrue(brightness in same.selectable)
        tv.values[BACKUP_MODE] = "Standard"
        val other = tv.preview(saved)
        assertFalse(brightness in other.selectable)
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun missingNamesAndInvalidNamesCannotBecomeActions() {
        val saved = missingMode()
        for (name in listOf(null, "x".repeat(25), "Reserved*", " Name with spaces ")) {
            val settings = saved.settings.mapNotNull {
                if (it.path != BACKUP_MODE) it else name?.let { label -> it.copy(value = label) }
            }
            val copy = tv.archive.save(saved.copy(id = uid(), settings = settings, customMode = null))
            val plan = tv.preview(copy)
            assertNull(plan.newMode)
            assertFalse(brightness in plan.selectable)
            assertThrows(IllegalArgumentException::class.java) { tv.restore(plan, setOf(BACKUP_MODE)) }
        }
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun switchingDuringAPictureReadRejectsTheEntireSnapshot() {
        val first = tv.save()
        tv.afterMenu = { if (it == "picture") tv.values[BACKUP_MODE] = "Standard" }
        assertThrows(IllegalArgumentException::class.java) { tv.save() }
        assertEquals(listOf(first), tv.archive.all())
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun changingInputBeforeConfirmationOrFailingToSaveRecoveryPreventsModeCreation() {
        val plan = tv.preview(missingMode())
        tv.input = "hdmi2"
        assertThrows(IllegalArgumentException::class.java) { tv.restore(plan) }
        tv.input = "hdmi1"
        tv.file.fail = true
        assertThrows(IllegalStateException::class.java) { tv.restore(plan) }
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun selectingAChangedLevelAlsoSelectsTheModeAndClearingItDropsAllPictureSettings() {
        val plan = tv.preview(missingMode())
        val selected = plan.choose(setOf(sound), setOf(brightness), true)
        assertEquals(setOf(BACKUP_MODE, brightness, sound), selected)
        assertEquals(setOf(sound), plan.choose(plan.selectable, setOf(BACKUP_MODE), false).intersect(selected))
        assertThrows(IllegalArgumentException::class.java) { tv.restore(plan, setOf(brightness)) }
        assertThrows(IllegalArgumentException::class.java) { tv.restore(plan.copy(base = "Unlisted")) }
        assertThrows(IllegalArgumentException::class.java) { plan.choose(emptySet(), setOf(save), true) }
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun selectingOnlySoundNeverCreatesOrSwitchesModes() {
        val copy = missingMode()
        tv.values[sound] = "On"
        val result = tv.restore(tv.preview(copy), setOf(sound))
        assertEquals(1, result.updated)
        assertEquals(listOf(sound), tv.writes)
        assertEquals("Standard", tv.values[BACKUP_MODE])
        assertEquals(50, tv.values[brightness])
    }

    @Test
    fun restoresTheSelectedStartingPresetAndHandlesALostSaveReplyOnlyOnce() {
        val copy = missingMode()
        tv.requiresEdit = true
        tv.loseReply = true
        val plan = tv.preview(copy).copy(base = "Cinema")
        val report = tv.restore(plan)
        assertTrue(report.problems.isEmpty())
        assertEquals(listOf(title), tv.saveNames)
        assertEquals(listOf(BACKUP_MODE, brightness, save, BACKUP_MODE, brightness, BACKUP_MODE), tv.writes)
        assertEquals(title, tv.values[BACKUP_MODE])
        assertEquals(35, tv.values[brightness])
        assertEquals("Cinema*" to brightness, tv.writesByMode[4])
        assertNull(tv.preview(copy).newMode)
        assertEquals(0, tv.restore(tv.preview(copy)).updated)
        assertEquals(1, tv.saveNames.size)
    }

    @Test
    fun aDeclinedSaveRestoresTheBaseAndNeverFallsThroughToTheWrongMode() {
        val copy = missingMode()
        tv.requiresEdit = true
        tv.rejectSave = true
        tv.values[sound] = "On"
        val result = tv.restore(tv.preview(copy))
        assertEquals(R.string.issue_device_busy, result.modeProblem?.id)
        assertTrue(result.problems.any { it.path == BACKUP_MODE })
        assertEquals(listOf(brightness, save, brightness), tv.writes)
        assertEquals(50, tv.values[brightness])
        assertEquals("Standard", tv.values[BACKUP_MODE])
        assertEquals("On", tv.values[sound])
    }

    @Test
    fun disabledSaveWithoutAnApprovedLevelFailsWithoutTouchingSliders() {
        val copy = missingMode()
        tv.requiresEdit = true
        val result = tv.restore(tv.preview(copy), setOf(BACKUP_MODE))
        assertEquals(R.string.backup_save_disabled, result.modeProblem?.id)
        assertTrue(tv.writes.isEmpty())
        assertEquals("Standard", tv.values[BACKUP_MODE])
    }

    @Test
    fun existingNameUsesTheExactDeviceSpellingAndRechecksSettingsAfterSwitch() {
        val copy = missingMode()
        tv.values[brightness] = 35
        tv.modes += "MOVIE NIGHT*"
        val plan = tv.preview(copy)
        assertNull(plan.newMode)
        assertTrue(plan.fields.single { it.saved.path == brightness }.checkAfterSwitch)
        val result = tv.restore(plan)
        assertTrue(result.problems.isEmpty())
        assertNull(result.createdMode)
        assertTrue(tv.saveNames.isEmpty())
        assertEquals(listOf(BACKUP_MODE, brightness), tv.writes)
        assertEquals("MOVIE NIGHT*", tv.values[BACKUP_MODE])
        assertEquals(35, tv.values[brightness])
        val copies = tv.archive.all().filter { it.kind == CopyKind.BEFORE_RESTORE }
        assertEquals(listOf("MOVIE NIGHT", "Standard"), copies.map { it.pictureMode })
        val backup = copies.first()
        assertTrue(backup.settings.all { it.group == "picture" })
        assertEquals("50", backup.settings.single { it.path == brightness }.value)
        assertTrue(tv.restore(tv.preview(backup)).problems.isEmpty())
        assertEquals(50, tv.values[brightness])
    }

    @Test
    fun disappearedBuiltInIsNeverRecreatedAndItsControlsStayUnavailable() {
        val builtIn = tv.save()
        tv.modes = listOf("Standard")
        tv.values[BACKUP_MODE] = "Standard"
        tv.presets = tv.modes
        val plan = tv.preview(builtIn)
        assertNull(plan.newMode)
        assertTrue(plan.fields.filter { it.saved.group == "picture" }.none { it.available })
        assertThrows(IllegalArgumentException::class.java) { tv.restore(plan, setOf(brightness)) }
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun missingCapabilityOrAmbiguousNameNeverPermitsAWrongModeAdjustment() {
        val copy = missingMode()
        fun unavailable() {
            val plan = tv.preview(copy)
            assertNull(plan.newMode)
            assertFalse(brightness in plan.selectable)
            assertFalse(BACKUP_MODE in plan.selectable)
            assertTrue(sound in plan.selectable)
        }
        tv.offersSave = false
        unavailable()
        tv.offersSave = true
        tv.readonly = save
        unavailable()
        tv.readonly = ""
        tv.hidden = save
        unavailable()
        tv.hidden = ""
        val original = tv.presets
        tv.presets = emptyList()
        unavailable()
        tv.presets = original
        tv.readonly = BACKUP_MODE
        unavailable()
        tv.readonly = ""
        tv.modes += listOf(title, title.uppercase())
        unavailable()
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun aCustomNameThatNowMeansAFactoryPresetIsNotOverwritten() {
        val copy = missingMode()
        tv.presets += title
        tv.modes += title
        val plan = tv.preview(copy)
        assertFalse(BACKUP_MODE in plan.selectable)
        assertFalse(brightness in plan.selectable)
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun secondRecoverySaveFailureStopsBeforeEditingTheSelectedMode() {
        val copy = missingMode()
        tv.modes += title
        tv.afterWrite = { tv.file.fail = true }
        val result = tv.restore(tv.preview(copy))
        assertEquals(listOf(BACKUP_MODE), tv.writes)
        assertEquals(R.string.backup_save_failed, result.modeProblem?.id)
        assertTrue(result.problems.any { it.path == brightness })
        assertEquals(50, tv.values[brightness])
        assertEquals("Standard", tv.archive.all().first().pictureMode)
    }

    @Test
    fun anUnexpectedModeAppearingOrDisappearingAfterReviewCancelsRestore() {
        val copy = missingMode()
        val create = tv.preview(copy)
        tv.modes += title
        assertThrows(IllegalArgumentException::class.java) { tv.restore(create) }
        val select = tv.preview(copy)
        tv.modes -= title
        assertThrows(IllegalArgumentException::class.java) { tv.restore(select) }
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun changeOfInputDuringSaveStopsAllFurtherWrites() {
        val copy = missingMode()
        tv.afterWrite = { tv.input = "hdmi2" }
        val report = tv.restore(tv.preview(copy))
        assertEquals(listOf(save), tv.writes)
        assertTrue(report.problems.any { it.path == brightness })
        assertNotNull(report.modeProblem)
    }
}
