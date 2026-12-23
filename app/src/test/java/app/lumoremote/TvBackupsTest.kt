/**
 * Drives backup and restore with a synchronously simulated TV and memory files on the JVM.
 * Nothing is sent to a LAN device. Tests fail on unexpected writes, identity confusion, stale
 * restores, lost copies, missing status or invalid settings crossing the persistence boundary.
 */
package app.lumoremote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TvBackupsTest {
    private val tv = TvBackupFixture()
    private val backups = tv.backups
    private val archive = tv.archive
    private val brightness = "picture/brightness"

    private fun observe() = backups.observe(tv.target, tv.input) { true }

    @Test
    fun readsLiveSettingsWithoutLeakingPairingActionsOrTemporaryState() {
        val copy = tv.save()
        assertEquals(tv.values.keys, copy.settings.map { it.path }.toSet())
        assertEquals("Cinema", copy.settings.single { it.path == BACKUP_MODE }.value)
        assertEquals("Player", copy.settings.single { it.kind == ControlKind.TEXT }.value)
        assertEquals(2, copy.settings.count { it.privacy })
        assertTrue(tv.writes.isEmpty())
        val stored = tv.file.read().decodeToString()
        for (private in listOf("private-", "STATIC", "METADATA", "HASHVAL", tv.serial, tv.peer.host + ":")) {
            assertFalse(stored.contains(private))
        }
        assertEquals(listOf(copy), SettingsArchive(tv.file).all())
    }

    @Test
    fun pairingTheSameTvAgainOffersTheOldCopyBeforeSavingFactoryDefaults() {
        assertNull(observe())
        val first = archive.all().single()
        assertEquals(CopyKind.AUTOMATIC, first.kind)
        assertNull(observe())
        assertEquals(first, archive.all().single())
        tv.values[brightness] = 30
        tv.pair()
        val offer = checkNotNull(observe())
        assertEquals(first, offer.copy)
        assertEquals(listOf(first), archive.all())
        assertTrue(tv.writes.isEmpty())
        archive.acknowledge(offer.owner)
        assertNull(observe())
        assertEquals(2, archive.all().size)
        assertEquals(first, archive.all().last())
        assertNull(SettingsArchive(tv.file).returning(offer.owner, tv.input))
    }

    @Test
    fun verifiedPinPairingCreatesExactlyOneNewRecoveryOpportunityPerSession() {
        val state = DeviceStore(MemoryFile(), { "test" }, { null }, {})
        val display = SetupDisplay()
        val setup = DeviceSetup(display, state) { 1000L }
        val info = json("SETTINGS_ROOT" to "tv_settings", "SERIAL_NUMBER" to "fixture", "MODEL_NAME" to "Display")
        fun paired(id: String) = BackupProfile.verified(selectedDeviceRecord(state.snapshot(), id), info)
        val initial = setup.startTv("192.0.2.10", "")
        val id = setup.finishTv(initial.session, "0123")
        val first = paired(id)
        val saved = archive.save(tv.save().copy(id = uid(), owner = first))
        assertEquals(id, setup.finishTv(initial.session, "0123"))
        assertEquals(first, paired(id))
        val again = setup.startTv("192.0.2.10", "")
        assertThrows(IllegalStateException::class.java) { setup.finishTv(again.session, "0000") }
        assertEquals(first, paired(id))
        assertEquals(id, setup.finishTv(again.session, "0123"))
        val next = paired(id)
        assertNotEquals(first.pairing, next.pairing)
        assertEquals(first.identity, next.identity)
        assertEquals(saved, archive.returning(next, "hdmi1"))
        archive.acknowledge(next)
        assertNull(archive.returning(next, "hdmi1"))
    }

    @Test
    fun manualCopiesSurviveForgettingTheRemoteAndAChangedAddress() {
        val first = tv.save()
        tv.store.update { removeDevice(it, tv.target) }
        tv.pair(host = "new-address")
        assertEquals(first, observe()?.copy)
        tv.values[brightness] = 0
        val plan = tv.preview(first)
        val report = tv.restore(plan)
        assertEquals(1, report.updated)
        assertEquals(first.settings.size - 1, report.matched)
        assertEquals(61, tv.values[brightness])
        assertTrue(archive.all().contains(first))
    }

    @Test
    fun secondTvOfSameModelCanSelectOneSettingWithItsOwnHashesAndCredentials() {
        val first = tv.save()
        tv.pair("fixture-b", "PANEL 100", "other")
        tv.values[brightness] = 18
        tv.values["audio/tv_speakers"] = "On"
        assertNull(observe())
        assertTrue(tv.writes.isEmpty())
        val plan = tv.preview(first)
        assertNotEquals(plan.destination.identity, first.owner.identity)
        val report = tv.restore(plan, setOf(brightness))
        assertEquals(listOf(brightness), tv.writes)
        assertEquals("On", tv.values["audio/tv_speakers"])
        assertEquals(RestoreReport(1, 0, emptyList(), true), report)
        val recovery = archive.all().first()
        assertEquals(CopyKind.BEFORE_RESTORE, recovery.kind)
        assertEquals(plan.destination, recovery.owner)
        assertEquals("18", recovery.settings.single { it.path == brightness }.value)
        tv.restore(tv.preview(recovery))
        assertEquals(18, tv.values[brightness])
        assertTrue(first in archive.all())
    }

    @Test
    fun restoreAllAppliesThePresetFirstThenRechecksLevelsAndUsesDestinationInputMetadata() {
        val original = tv.values.toMap()
        val first = tv.save()
        tv.pair("fixture-b", host = "other")
        tv.values[BACKUP_MODE] = "Standard"
        tv.values["picture/more_picture/color_temperature"] = "Cool"
        tv.values["devices/hdmi1/name_input"] = "Local"
        tv.values["system/power_mode"] = "Eco Mode"
        tv.values["$TV_ADMIN/smart_interactivity"] = "On"
        val report = tv.restore(tv.preview(first))
        assertEquals(BACKUP_MODE, tv.writes.first())
        assertEquals("system/power_mode", tv.writes.last())
        assertEquals(6, report.updated)
        assertEquals(4, report.matched)
        assertEquals(emptyList<SavedSetting>(), report.problems)
        assertEquals(original, tv.values)
    }

    @Test
    fun otherModelsUnknownModelsSoundbarsAndChangedSerialsAreRejected() {
        val original = tv.save()
        tv.pair("fixture-b", "Panel 100 Plus", "other")
        assertNull(observe())
        assertThrows(IllegalArgumentException::class.java) { tv.preview(original) }
        tv.model = ""
        assertThrows(IllegalArgumentException::class.java) { tv.preview(original) }
        tv.model = "TV"
        assertThrows(IllegalArgumentException::class.java) { tv.preview(original) }
        tv.pretendsToBeBar = true
        assertThrows(IllegalArgumentException::class.java) { tv.save() }
        tv.pretendsToBeBar = false
        tv.serial = "replaced"
        assertThrows(IllegalArgumentException::class.java) { tv.save() }
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun swappedTargetEvenOfSameModelCannotReceiveAnEarlierApproval() {
        val copy = tv.save()
        tv.values[brightness] = 20
        val plan = tv.preview(copy)
        tv.pair("fixture-b", host = "elsewhere")
        assertThrows(IllegalArgumentException::class.java) { tv.restore(plan) }
        assertTrue(tv.writes.isEmpty())
        assertEquals(listOf(copy), archive.all())
    }

    @Test
    fun unavailableRangesHiddenOrRemovedSettingsCannotBeSelectedOrForced() {
        val copy = tv.save()
        tv.maxBrightness = 40
        tv.values[brightness] = 30
        tv.readonly = "audio/tv_speakers"
        tv.hidden = "devices/hdmi1/hdmi_color"
        tv.values.remove("timers/auto_power_off_timer")
        val plan = tv.preview(copy)
        for (path in listOf(brightness, tv.readonly, tv.hidden, "timers/auto_power_off_timer", "network/password")) {
            assertFalse(path in plan.selectable)
            assertThrows(IllegalArgumentException::class.java) { tv.restore(plan, setOf(path)) }
        }
        assertThrows(IllegalArgumentException::class.java) { tv.restore(plan, emptySet()) }
        assertEquals(RestoreReport(0, plan.selectable.size, emptyList(), false), tv.restore(plan))
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun unexpectedChangedValueInputOrPairingAfterReviewPreventsWrites() {
        val copy = tv.save()
        val plan = tv.preview(copy)
        tv.values[brightness] = 17
        assertThrows(IllegalArgumentException::class.java) { tv.restore(plan) }
        val fresh = tv.preview(copy)
        tv.input = "hdmi2"
        assertThrows(IllegalArgumentException::class.java) { tv.restore(fresh) }
        tv.input = "hdmi1"
        tv.pair()
        assertThrows(IllegalArgumentException::class.java) { tv.restore(fresh) }
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun staleOrCancelledJobStopsAtTheNextCommand() {
        val copy = tv.save()
        tv.values[brightness] = 11
        tv.values["audio/tv_speakers"] = "On"
        val plan = tv.preview(copy)
        var live = true
        tv.afterWrite = { live = false }
        val result = backups.restore(tv.target, plan, plan.selectable, { live }) { _, _ -> }
        assertEquals(1, tv.writes.size)
        assertTrue(result.problems.size >= 2)
        tv.writes.clear()
        assertThrows(IllegalArgumentException::class.java) { backups.save(tv.target, { false }) }
        tv.store.update { it.put("selected", "all") }
        assertThrows(IllegalArgumentException::class.java) { tv.restore(plan) }
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun aForgottenPairingEndsTheRestoreAndAnyOtherRefusalSkipsOneSetting() {
        val copy = tv.save()
        tv.values[brightness] = 11
        tv.values["audio/tv_speakers"] = "On"
        for ((result, attempts) in listOf(
            "REQUIRES_PAIRING" to 1, "AUTH_TOKEN_INVALID" to 1, "UNAUTHORIZED" to 1, "BLOCKED" to 2,
        )) {
            tv.writesByMode.clear()
            tv.refusal = result
            val report = tv.restore(tv.preview(copy))
            assertEquals(result, attempts, tv.writesByMode.size)
            assertEquals(result, 0, report.updated)
            assertTrue(result, report.problems.map { it.path }.containsAll(listOf(brightness, "audio/tv_speakers")))
        }
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun changingInputsMidScanInvalidatesTheCopyAndStandbyNeverWakesTheTv() {
        val copy = tv.save()
        tv.afterMenu = { if (it == "picture") tv.input = "hdmi2" }
        assertThrows(IllegalArgumentException::class.java) { tv.save() }
        tv.powered = false
        assertThrows(IllegalStateException::class.java) { tv.save() }
        assertEquals(listOf(copy), archive.all())
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun refusesToRestoreWithoutRollbackStorageAndReportsUnconfirmedWrites() {
        val copy = tv.save()
        tv.values[brightness] = 35
        tv.values["timers/auto_power_off_timer"] = "Off"
        val plan = tv.preview(copy)
        tv.file.fail = true
        assertThrows(IllegalStateException::class.java) { tv.restore(plan) }
        assertTrue(tv.writes.isEmpty())
        assertEquals(listOf(copy), archive.all())
        tv.file.fail = false
        tv.ignoreWrite = brightness
        val result = tv.restore(plan)
        assertEquals(1, result.updated)
        assertEquals(brightness, result.problems.single().path)
        assertEquals(35, tv.values[brightness])
    }

    @Test
    fun oneAutomaticCopyPerInputRefreshesAfterEditsAndKeepsManualAndCompleteCopies() {
        val user = tv.save()
        observe()
        val automatic = archive.all().first()
        tv.values[brightness] = 25
        backups.changed(tv.target)
        observe()
        assertFalse(automatic in archive.all())
        val complete = archive.all().first()
        assertEquals("25", complete.settings.single { it.path == brightness }.value)
        tv.missingFolder = "picture/more_picture"
        backups.changed(tv.target)
        observe()
        assertTrue(complete in archive.all())
        assertEquals(1, archive.all().first().missed)
        tv.input = "hdmi2"
        observe()
        assertEquals("hdmi2", archive.all().first().input)
        assertTrue(user in archive.all())
        tv.missingFolder = ""
        val reset = backups.save(tv.target, { true }, reset = true)
        assertEquals(CopyKind.BEFORE_RESET, reset.kind)
        archive.delete(user.id)
        assertFalse(user in SettingsArchive(tv.file).all())
        assertThrows(IllegalArgumentException::class.java) { archive.get(user.id) }
    }

    @Test
    fun disablingAutomaticBackupsPersistsAndTheUserCanStillSaveManually() {
        val key = BackupProfile.savedIdentity(selectedDeviceRecord(tv.store.snapshot(), tv.target))
        backups.setAutomatic(tv.target, false)
        assertFalse(SettingsArchive(tv.file).automatic(key))
        assertNull(observe())
        assertTrue(tv.reads.isEmpty())
        val manual = tv.save()
        tv.pair()
        assertEquals(manual, observe()?.copy)
        archive.delete(manual.id)
        val restored = SettingsArchive(tv.file)
        assertFalse(restored.automatic(key))
        assertTrue(restored.all().isEmpty())
    }

    @Test
    fun automaticChoicesFollowTheSelectedTvAcrossAddressChangesAndRePairing() {
        val first = tv.target
        backups.setAutomatic(first, false)
        val second = tv.pair("fixture-b", host = "second")
        assertNotEquals(first, second)
        assertTrue(backups.automatic(second))
        assertThrows(IllegalArgumentException::class.java) { backups.setAutomatic(first, true) }
        observe()
        val secondCopy = archive.all().single()
        tv.pair("fixture-a", host = "moved")
        assertFalse(backups.automatic(tv.target))
        tv.reads.clear()
        assertNull(observe())
        assertTrue(tv.reads.isEmpty())
        assertEquals(listOf(secondCopy), archive.all())
        assertTrue(backups.sourceAddresses().containsValue("moved"))
        assertNotEquals(secondCopy.owner.identity, tv.save().owner.identity)
    }

    @Test
    fun legacyOptOutRemainsTheDefaultUntilChangedForAnIndividualRemote() {
        val copy = tv.save()
        val old = JSONObject(tv.file.read().decodeToString())
        old.remove("deviceAutomatic")
        old.put("automatic", false)
        tv.file.replace(old.toString().toByteArray())
        val loaded = SettingsArchive(tv.file)
        val original = copy.owner.identity
        val second = "a".repeat(64)
        assertFalse(loaded.automatic(original))
        loaded.setAutomatic(second, true)
        val reloaded = SettingsArchive(tv.file)
        assertTrue(reloaded.automatic(second))
        assertFalse(reloaded.automatic(original))
        assertEquals(copy, reloaded.all().single())
        reloaded.setAutomatic(second, false)
        assertFalse(SettingsArchive(tv.file).automatic(second))
    }

    @Test
    fun incompleteMenuBackupSurvivesButRefusesToProceedToReset() {
        tv.missingFolder = "picture/more_picture"
        assertThrows(IllegalArgumentException::class.java) {
            backups.save(tv.target, { true }, reset = true)
        }
        assertEquals(1, archive.all().single().missed)
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun copyBeforeResetTakesPrecedenceOverAnOlderInputAndLabelsUseOnlyCurrentPairings() {
        val input = tv.save()
        tv.input = "hdmi2"
        val recent = backups.save(tv.target, { true }, reset = true)
        assertEquals("home", backups.sourceAddresses()[input.owner.identity])
        tv.store.update { removeDevice(it, tv.target) }
        assertTrue(backups.sourceAddresses().isEmpty())
        tv.pair(host = "replacement-address")
        tv.input = input.input
        assertEquals("replacement-address", backups.sourceAddresses()[input.owner.identity])
        assertEquals(recent, observe()?.copy)
        assertFalse(tv.file.read().decodeToString().contains("replacement-address"))
    }

    @Test
    fun noSerialCanNeverIdentifyAnotherTvByAddressOrFriendlyName() {
        tv.pair("", "Panel 100", "no-serial")
        val first = tv.save()
        tv.pair("", "Panel 100", "no-serial")
        assertNull(observe())
        assertNotEquals(first.owner.identity, tv.preview(first).destination.identity)
        tv.pair("", "", "no-serial")
        assertThrows(IllegalArgumentException::class.java) { tv.preview(first) }
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun aCorruptOrDangerousArchiveIsNeverOverwrittenOrApplied() {
        tv.save()
        val good = tv.file.read()
        val row = JSONObject(good.decodeToString())
        row.getJSONArray("copies").getJSONObject(0).getJSONArray("settings").getJSONObject(0)
            .put("path", "system/reset_and_admin/factory_reset")
        for (bytes in listOf(row.toString().toByteArray(), byteArrayOf(1), good + byteArrayOf(40))) {
            tv.file.replace(bytes)
            val restored = SettingsArchive(tv.file)
            assertThrows(IllegalStateException::class.java) { restored.all() }
            assertThrows(IllegalStateException::class.java) { restored.setAutomatic("a".repeat(64), false) }
            assertArrayEquals(bytes, tv.file.read())
        }
        assertTrue(tv.writes.isEmpty())
    }
}
