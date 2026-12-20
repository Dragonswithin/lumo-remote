/**
 * Exercises backup isolation, matching, reset recovery and selective soundbar restore on the JVM.
 * Uses synchronous simulated devices and in-memory files only. JUnit reports any unintended access.
 */
package app.lumoremote

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SoundbarBackupsTest {
    private val bar = SoundbarFixture()
    private val store = DeviceStore(MemoryFile(), { "handset" }, { null }, {})
    private val file = MemoryFile()
    private val type = WifiDevice.SOUNDBAR
    private val archive = SettingsArchive(file, type)
    private var advertised = ""
    private var searches = 0
    private val backups = SettingsBackups(store, bar, archive, Any()) { host ->
        assertEquals(bar.peer.host, host)
        searches++
        advertised
    }
    private var target = pair()

    private fun pair(number: String = bar.number, host: String = bar.peer.host): String {
        bar.number = number
        bar.peer = Endpoint(host, 9000, "pin-$number")
        return store.update {
            remember(
                it, type.kind, json(
                    "host" to host, "pin" to bar.peer.pin, "model" to "Friendly name",
                    "serial" to number, BACKUP_PAIR to uid(),
                )
            )
        }
    }

    private fun save() = backups.save(target, { true })
    private fun observe() = backups.observe(target, "") { true }

    private fun openLinkedTv() = store.update {
        val id = remember(it, "tv", json("host" to "display", "pin" to "display-pin", "auth" to "test"))
        saveVolumeRoute(it, id, VolumeRoute(VolumeOutput.SOUNDBAR, target))
        id
    }
    private fun preview(copy: SettingsCopy) = backups.preview(target, copy.id) { true }
    private fun restore(plan: RestorePlan, paths: Set<String> = plan.selectable) =
        backups.restore(target, plan, paths, { true }) { _, _ -> }

    @Test
    fun aLinkedRemoteCanKeepItsVolumeBarBackedUpButCannotUseItAsARestoreDestination() {
        val manual = save()
        bar.values["audio/bass"] = 0
        val plan = preview(manual)
        val tv = openLinkedTv()
        assertNull(backups.observe(target, "", tv) { true })
        assertEquals(CopyKind.AUTOMATIC, archive.all().first().kind)
        assertEquals(tv, store.snapshot().string("selected"))
        assertThrows(IllegalArgumentException::class.java) { save() }
        assertThrows(IllegalArgumentException::class.java) { preview(manual) }
        assertThrows(IllegalArgumentException::class.java) { restore(plan) }
        assertThrows(IllegalArgumentException::class.java) { backups.observe(target, "", "other") { true } }
        assertThrows(IllegalArgumentException::class.java) {
            selectedDeviceRecord(store.snapshot(), tv, WifiDevice.TV, tv)
        }
        assertTrue(bar.writes.isEmpty())
    }

    @Test
    fun linkedReadsStopOnRouteChangesAndRespectTheSoundbarSwitch() {
        save()
        val key = BackupProfile.savedIdentity(selectedDeviceRecord(store.snapshot(), target, type))
        backups.setAutomatic(target, false)
        val tv = openLinkedTv()
        bar.reads.clear()
        assertNull(backups.observe(target, "", tv) { true })
        assertTrue(bar.reads.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { backups.setAutomatic(target, true) }
        archive.setAutomatic(key, true)
        bar.afterRead = { folder ->
            if (folder == "audio") store.update { saveVolumeRoute(it, tv, VolumeRoute()) }
        }
        assertThrows(IllegalArgumentException::class.java) { backups.observe(target, "", tv) { true } }
        assertEquals(CopyKind.SAVED, archive.all().single().kind)
        assertThrows(IllegalArgumentException::class.java) { backups.observe(target, "", tv) { true } }
        assertTrue(bar.writes.isEmpty())
    }

    @Test
    fun theLinkedTvCannotConsumeAResetOfferOrOverwriteTheReturningSoundbar() {
        val before = backups.save(target, { true }, reset = true)
        target = pair()
        val tv = openLinkedTv()
        assertEquals(before, backups.observe(target, "", tv) { true }?.copy)
        assertEquals(listOf(before), archive.all())
        store.update { selectDevice(it, target) }
        assertEquals(before, observe()?.copy)
        assertTrue(bar.writes.isEmpty())
    }

    @Test
    fun automaticCopiesIncludeGlobalSettingsAndNamesButNoPrivateOrTransientData() {
        assertNull(observe())
        val copy = archive.all().single()
        assertEquals(CopyKind.AUTOMATIC, copy.kind)
        assertEquals(type, copy.owner.type)
        assertEquals(bar.model, copy.owner.model)
        assertEquals("", copy.input)
        assertEquals(bar.values.mapValues { it.value.toString() }, copy.settings.associate { it.path to it.value })
        assertEquals(listOf(copy), SettingsArchive(file, type).all())
        assertEquals("home", backups.sourceAddresses()[copy.owner.identity])
        assertTrue(bar.writes.isEmpty())
        assertFalse(BAR_INPUT in bar.reads)
        val raw = file.read().decodeToString()
        for (text in listOf("private-", bar.number, "pin-", "Friendly name", "current_input", "METADATA", "HASHVAL")) {
            assertFalse(raw.contains(text))
        }
        bar.source = "Line"
        val reads = bar.reads.size
        assertNull(observe())
        assertEquals(reads, bar.reads.size)
        bar.values["audio/bass"] = 4
        backups.changed(target)
        assertNull(observe())
        assertEquals("4", archive.all().first().settings.single { it.path == "audio/bass" }.value)
        assertEquals(copy, archive.all().last())
        assertEquals(0, searches)
    }

    @Test
    fun repeatedReadsOfFactoryDefaultsCannotDisplaceTheLastDistinctCompleteSoundbarCopy() {
        observe()
        val before = archive.all().single()
        bar.values["audio/bass"] = 0
        bar.values["input/digital"] = ""
        repeat(3) {
            backups.changed(target)
            observe()
            assertEquals(2, archive.all().size)
            assertEquals(before, archive.all().last())
        }
        bar.missing = "system/local_time_settings"
        backups.changed(target)
        observe()
        assertTrue(before in archive.all())
        bar.missing = ""
        backups.changed(target)
        observe()
        assertEquals(listOf(0, 0), archive.all().map { it.missed })
        assertEquals(2, restore(preview(before)).updated)
    }

    @Test
    fun reAddingOffersOnePreResetCopyAndMovingAddressesDoesNotPrompt() {
        observe()
        val moved = "other-address"
        store.update { moveDeviceAddress(it, selectedDeviceRecord(it, target, type), moved, bar.number) }
        bar.peer = bar.peer.copy(host = moved)
        backups.changed(target)
        assertNull(observe())
        val before = backups.save(target, { true }, reset = true)
        assertEquals(moved, backups.sourceAddresses()[before.owner.identity])
        target = pair()
        val offer = checkNotNull(observe())
        assertEquals(before, offer.copy)
        assertEquals(CopyKind.BEFORE_RESET, offer.copy.kind)
        assertNotEquals(before.owner.pairing, offer.owner.pairing)
        assertFalse(archive.all().any { it.owner == offer.owner })
        archive.acknowledge(offer.owner)
        assertNull(observe())
        assertEquals(offer.owner, archive.all().first().owner)
        assertTrue(before in archive.all())
        assertTrue(bar.writes.isEmpty())
    }

    @Test
    fun selectiveRestoreAndUndoKeepUncheckedValuesAndUseTheDestinationPortMetadata() {
        val copy = save()
        target = pair("other-unit", "other-place")
        assertNull(observe())
        bar.values["audio/treble"] = 2
        bar.values["audio/bass"] = 4
        bar.values["input/line"] = "Turntable"
        bar.values["input/digital"] = "Desktop"
        val plan = preview(copy)
        assertEquals(copy.settings.size, plan.selectable.size)
        assertTrue(bar.writes.isEmpty())
        val paths = setOf("input/line", "input/digital", "audio/bass")
        assertEquals(RestoreReport(3, 0, emptyList(), true), restore(plan, paths))
        assertEquals(paths, bar.writes.toSet())
        assertEquals(2, bar.values["audio/treble"])
        assertEquals("", bar.values["input/line"])
        assertEquals("Console", bar.values["input/digital"])
        assertEquals("Digital", bar.source)
        val undo = archive.all().first()
        assertEquals(CopyKind.BEFORE_RESTORE, undo.kind)
        assertEquals(3, restore(preview(undo)).updated)
        assertEquals("Turntable", bar.values["input/line"])
        assertEquals("Desktop", bar.values["input/digital"])
        assertEquals(4, bar.values["audio/bass"])
        assertEquals("Digital", bar.source)
    }

    @Test
    fun restoreAllAccountsForPresetSideEffectsAndVerifiesTheResult() {
        val copy = save()
        val original = bar.values.toMap()
        bar.values["audio/eq"] = "Music"
        bar.values["audio/trusurround"] = "Off"
        bar.values["system/country"] = "Mexico"
        bar.values["system/eco_power"] = "Off"
        val result = restore(preview(copy))
        assertEquals(5, result.updated)
        assertTrue(result.problems.isEmpty())
        assertTrue(bar.writes.indexOf("audio/eq") < bar.writes.indexOf("audio/bass"))
        assertEquals("system/eco_power", bar.writes.last())
        assertEquals(original, bar.values)
        assertFalse(restore(preview(copy)).recoverySaved)
    }

    @Test
    fun onlyMatchingModelsCanCrossUnitsAndGenericNamesNeverQualify() {
        bar.model = ""
        val unknown = save()
        assertEquals("", unknown.owner.model)
        assertEquals(unknown.owner, preview(unknown).destination)
        advertised = "Soundbar Series 8"
        val named = save()
        assertEquals(advertised, named.owner.model)
        val count = searches
        advertised = ""
        assertEquals(named.owner, backups.profile(target) { true })
        assertEquals(count, searches)
        target = pair("another", "other")
        advertised = "SmartCast Sound Bar"
        assertThrows(IllegalArgumentException::class.java) { preview(unknown) }
        assertThrows(IllegalArgumentException::class.java) { preview(named) }
        advertised = "Soundbar Series 9"
        assertThrows(IllegalArgumentException::class.java) { preview(named) }
        advertised = "SOUNDBAR SERIES 8"
        assertEquals(named.settings.size, preview(named).selectable.size)
        assertThrows(IllegalArgumentException::class.java) { preview(unknown) }
        assertTrue(bar.writes.isEmpty())
    }

    @Test
    fun specificModelFromThePinnedDeviceDoesNotRequireADiscoveryHint() {
        bar.model = "Test Soundbar"
        val copy = save()
        assertEquals(bar.model, copy.owner.model)
        target = pair("another-unit", "other-place")
        assertEquals(copy.settings.size, preview(copy).selectable.size)
        assertEquals(0, searches)
        assertTrue(bar.writes.isEmpty())
    }

    @Test
    fun discoveryNeverTreatsAServiceNameAsAProductModel() {
        val txt = mapOf("name" to "Room 8", "md" to "Soundbar Series 9", "mdl" to "Studio 12")
        assertEquals("Soundbar Series 9", RemoteService.CAST_AUDIO.advertisedModel(txt))
        assertEquals("Studio 12", RemoteService.SOUNDBAR.advertisedModel(txt))
        assertEquals("", RemoteService.SOUNDBAR.advertisedModel(txt - "mdl"))
        assertEquals("", RemoteService.CAST_AUDIO.advertisedModel(mapOf("md" to "Sound Bar")))
        bar.model = "Soundbar"
        advertised = "Soundbar 200"
        target = pair("", "unknown")
        val copy = save()
        assertEquals("", copy.owner.model)
        assertEquals(0, searches)
        target = pair()
        assertNull(observe())
        assertThrows(IllegalArgumentException::class.java) { preview(copy) }
    }

    @Test
    fun tvAndBarArchivesAndPairingIdsAreDisjointAndLegacyTvCopiesStillLoad() {
        val copy = save()
        val row = selectedDeviceRecord(store.snapshot(), target, type)
        val tvRow = row.copyJson().put("kind", "tv")
        val tvOwner = BackupProfile.verified(
            tvRow, json("SETTINGS_ROOT" to "tv_settings", "SERIAL_NUMBER" to bar.number, "MODEL_NAME" to bar.model),
        )
        assertNotEquals(copy.owner.identity, tvOwner.identity)
        assertNotEquals(copy.owner.pairing, tvOwner.pairing)
        assertFalse(tvOwner.accepts(copy.owner))
        assertFalse(copy.owner.accepts(tvOwner))
        assertThrows(IllegalArgumentException::class.java) { copy.copy(owner = tvOwner) }
        assertThrows(IllegalStateException::class.java) { SettingsArchive(file).all() }
        val tv = TvBackupFixture()
        val tvCopy = tv.save()
        val legacy = JSONObject(tv.file.read().decodeToString())
        legacy.remove("deviceType")
        tv.file.replace(legacy.toString().toByteArray())
        assertEquals(tvCopy, SettingsArchive(tv.file).all().single())
        assertThrows(IllegalStateException::class.java) { SettingsArchive(tv.file, type).all() }
        assertThrows(IllegalArgumentException::class.java) { archive.save(tvCopy) }
        assertThrows(IllegalArgumentException::class.java) { archive.acknowledge(tvOwner) }
        backups.setAutomatic(target, false)
        assertFalse(SettingsArchive(file, type).automatic(copy.owner.identity))
        assertTrue(SettingsArchive(tv.file).automatic(tvCopy.owner.identity))
    }

    @Test
    fun identicalSoundbarsKeepIndependentBackupSwitches() {
        val first = target
        val serial = bar.number
        backups.setAutomatic(first, false)
        target = pair("another-bar", "second")
        assertTrue(backups.automatic(target))
        assertThrows(IllegalArgumentException::class.java) { backups.setAutomatic(first, true) }
        observe()
        val secondCopy = archive.all().single()
        target = pair(serial, "moved")
        assertFalse(backups.automatic(target))
        observe()
        assertEquals(listOf(secondCopy), archive.all())
        assertNotEquals(save().owner.identity, secondCopy.owner.identity)
    }

    @Test
    fun aFailedScanOrRecoveryWritePreventsCommandsAndProtectsPreviousCopies() {
        val copy = save()
        bar.values["audio/bass"] = 4
        val plan = preview(copy)
        bar.missing = "system/local_time_settings"
        assertThrows(IllegalArgumentException::class.java) { backups.save(target, { true }, reset = true) }
        assertEquals(1, archive.all().first().missed)
        assertThrows(IllegalArgumentException::class.java) { restore(plan, setOf("audio/bass")) }
        bar.missing = ""
        file.fail = true
        assertThrows(IllegalStateException::class.java) { restore(plan) }
        assertTrue(bar.writes.isEmpty())
        assertTrue(copy in archive.all())
    }

    @Test
    fun staleReviewsWrongDeviceAndChangesDuringARestoreStopWrites() {
        val copy = save()
        bar.values["audio/bass"] = 0
        bar.values["audio/treble"] = 0
        val plan = preview(copy)
        bar.values["audio/bass"] = 1
        assertThrows(IllegalArgumentException::class.java) { restore(plan) }
        bar.values["audio/bass"] = 0
        bar.powered = false
        assertThrows(IllegalStateException::class.java) { restore(plan) }
        bar.powered = true
        bar.root = "tv_settings"
        assertThrows(IllegalArgumentException::class.java) { restore(plan) }
        bar.root = type.root
        val number = bar.number
        bar.number = "swapped"
        assertThrows(IllegalArgumentException::class.java) { restore(plan) }
        bar.number = number
        assertTrue(bar.writes.isEmpty())
        bar.afterWrite = { store.update { selectedDeviceRecord(it, target, type).put(BACKUP_PAIR, uid()) } }
        val result = restore(plan)
        assertEquals(1, bar.writes.size)
        assertTrue(result.problems.isNotEmpty())
        assertThrows(IllegalArgumentException::class.java) { restore(plan) }
    }

    @Test
    fun invalidPathsAndUnsupportedValuesAreNotRestorableEvenFromDamagedArchives() {
        val copy = save()
        for (path in listOf("audio/volume", "input/current_input", "cast/soft_ap_status", "system/reset_defaults",
            "system/sleep_timer", "network/password", "audio/eq", "input/../port", "picture/brightness")) {
            val json = JSONObject(file.read().decodeToString())
            val item = json.getJSONArray("copies").getJSONObject(0).getJSONArray("settings").getJSONObject(0)
            item.put("path", path).put("kind", "TEXT").put("value", "unsafe")
            val damaged = MemoryFile()
            damaged.replace(json.toString().toByteArray())
            assertThrows(IllegalStateException::class.java) { SettingsArchive(damaged, type).all() }
        }
        bar.readonly = "audio/bass"
        val plan = preview(copy)
        assertFalse("audio/bass" in plan.selectable)
        assertThrows(IllegalArgumentException::class.java) { restore(plan, setOf("audio/bass")) }
        assertTrue(bar.writes.isEmpty())
    }
}
