/**
 * Checks user choices, setup recovery and automatic copy retention with in-memory fixtures.
 * Calls the real domain code on a JVM worker. No Android calls, files or network. Errors propagate.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class BackupRefreshTest {
    private val tv = TvBackupFixture()
    private val brightness = "picture/brightness"

    @Test
    fun learningASerialShouldPreserveTheOptOutForThatPairing() {
        tv.store.update { selectedDeviceRecord(it, tv.target).remove("serial") }
        tv.backups.setAutomatic(tv.target, false)
        assertFalse(tv.backups.automatic(tv.target))
        val network = object : SetupNetwork, DeviceTransport by tv {
            override fun deviceName() = "Test"
            override fun setupHotspot(): SetupHotspot = error("Unexpected request")
            override fun discover(
                type: WifiDevice,
                budget: DiscoveryBudget,
                heard: (List<DiscoveredDevice>) -> Unit,
            ) = emptyList<DiscoveredDevice>()
            override fun lanAddress(input: String) = input
        }
        network.identify(tv.store, tv.target)
        assertEquals(tv.serial, selectedDeviceRecord(tv.store.snapshot(), tv.target).string("serial"))
        tv.backups.observe(tv.target, tv.input) { true }
        val enabled = tv.backups.automatic(tv.target)
        assertTrue("Enabled = $enabled, copies = " + tv.archive.all().size, !enabled && tv.archive.all().isEmpty())
    }

    @Test
    fun temporarilyLockedFieldsShouldNotEraseTheLastAvailableAutomaticValue() {
        val level = "picture/brightness"
        tv.backups.observe(tv.target, tv.input) { true }
        val original = tv.archive.all().single()
        assertTrue(original.settings.any { it.path == level })
        tv.readonly = level
        tv.backups.changed(tv.target)
        tv.backups.observe(tv.target, tv.input) { true }
        val saved = tv.archive.all()
        assertTrue("Copies = " + saved.size + ", missed = " + saved.first().missed,
            saved.any { copy -> copy.settings.any { it.path == level } })
    }

    @Test
    fun aFreshCopyForASecondTvShouldNotConsumeTheFirstTvsEdit() {
        fun observe() = tv.backups.observe(tv.target, tv.input) { true }
        val first = tv.target
        val originalPeer = tv.peer
        val originalSerial = tv.serial
        observe()
        val owner = tv.archive.all().single().owner
        val second = tv.pair(number = "fixture-b", host = "elsewhere")
        val secondPeer = tv.peer
        val secondSerial = tv.serial
        observe()
        fun select(id: String, peer: Endpoint, serial: String) {
            tv.store.update { selectDevice(it, id) }
            tv.target = id
            tv.peer = peer
            tv.serial = serial
        }
        select(first, originalPeer, originalSerial)
        tv.values[brightness] = 28
        tv.backups.changed(tv.target)
        select(second, secondPeer, secondSerial)
        tv.values[brightness] = 61
        observe()
        select(first, originalPeer, originalSerial)
        tv.values[brightness] = 28
        observe()
        val latest = tv.archive.all().first { it.owner == owner }
        assertEquals("Brightness backed up on TV A", "28", latest.settings.single { it.path == brightness }.value)
    }

    @Test
    fun editsAcrossPortsRemainDirtyUntilTheRightCopySucceeds() {
        fun observe() = tv.backups.observe(tv.target, tv.input) { true }
        observe()
        tv.input = "hdmi2"
        observe()
        tv.input = "hdmi1"
        tv.values[brightness] = 42
        tv.backups.changed(tv.target)
        tv.input = "hdmi2"
        tv.values[brightness] = 56
        observe()
        tv.input = "hdmi1"
        tv.values[brightness] = 42
        tv.file.fail = true
        assertThrows(IllegalStateException::class.java) { observe() }
        tv.file.fail = false
        observe()
        val rows = tv.archive.all().associate { it.input to it.settings.single { s -> s.path == brightness }.value }
        assertEquals(mapOf("hdmi1" to "42", "hdmi2" to "56"), rows)
    }

    @Test
    fun repeatedSignalLocksStayBoundedAndNeverMakeTheLockedValueWritable() {
        fun refresh() {
            tv.backups.changed(tv.target)
            tv.backups.observe(tv.target, tv.input) { true }
        }
        refresh()
        val complete = tv.archive.all().single()
        tv.readonly = brightness
        repeat(5) { refresh() }
        assertTrue(complete in tv.archive.all())
        assertEquals(2, tv.archive.all().size)
        assertFalse(brightness in tv.preview(complete).selectable)
        tv.readonly = ""
        tv.values.remove(brightness)
        refresh()
        assertTrue(complete in tv.archive.all())
        tv.values[brightness] = 11
        refresh()
        assertEquals("11", tv.archive.all().single().settings.first { it.path == brightness }.value)
    }

    @Test
    fun optOutFollowsAnEnrichedSoundbarAfterRestartAndCanBeChanged() {
        val bar = SoundbarFixture()
        val type = WifiDevice.SOUNDBAR
        val id = tv.store.update {
            remember(it, "soundbar", json("host" to bar.peer.host, "pin" to bar.peer.pin))
        }
        fun open() = SettingsBackups(tv.store, bar, SettingsArchive(tv.file, type), Any())
        open().setAutomatic(id, false)
        tv.store.update { selectedDeviceRecord(it, id, type).put("serial", bar.number) }
        open().observe(id, "") { true }
        assertFalse(open().automatic(id))
        assertTrue(open().archive.all().isEmpty())
        open().save(id, { true })
        assertEquals(CopyKind.SAVED, open().archive.all().single().kind)
        open().setAutomatic(id, true)
        assertTrue(open().automatic(id))
    }
}
