/**
 * Checks that Game Low Latency stays on where a TV model is known to show green bars without it, and stays free
 * everywhere else, also on the same model with Lumo TV. The in-memory TV keeps one value per picture mode
 * and confirms Off, like the firmware. No device or network is contacted.
 */
package app.lumoremote

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class LowLatencyTest {
    private val latency = "$MORE_PICTURE/$LOW_LATENCY"
    private val brightness = "picture/brightness"
    private val tv = TvBackupFixture().apply {
        presets = listOf("Standard", "Computer")
        modes = listOf("Standard", "Computer", "Desk")
        values[BACKUP_MODE] = "Standard"
        values[latency] = "On"
        pair("low-latency", type = "M60-D1", host = "desk")
    }
    private val device = Device(tv, tv.peer)
    private val menus = Menus(device, "tv")
    private val picture = PictureModes(device) { _, _, _ -> {} }

    private fun set(value: String) = menus.change(MORE_PICTURE, LOW_LATENCY, value)

    private fun row() = menus.browse(MORE_PICTURE).single { it.name == LOW_LATENCY }

    /** Turns the setting off in [mode] on HDMI 5, then continues in Standard on [port]. */
    private fun savedOff(mode: String, port: String) {
        tv.input = "hdmi5"
        picture.select(mode)
        set("Off")
        picture.select("Standard")
        tv.values[latency] = "On"
        tv.input = port
        tv.writes.clear()
    }

    private fun draft(vararg changes: Pair<String, String>) =
        PictureDraft("Night", "Standard", picture.current().context, mapOf(*changes))

    @Test
    fun theRuleCoversComputerAndCustomModesOnTheFirstFourPorts() {
        fun needed(port: String?, mode: String, presets: List<String> = listOf("Standard", "Game", "Computer")) =
            needsLowLatency("M60-D1", port, mode, presets)
        for (port in listOf("hdmi1", "hdmi2", "hdmi3", "hdmi4")) {
            for (mode in listOf("Computer", "Computer*", "Desk", "Desk*")) assertTrue("$port $mode", needed(port, mode))
            for (mode in listOf("Standard", "Game*", "")) assertFalse("$port $mode", needed(port, mode))
        }
        for (port in listOf("hdmi5", "hdmi10", "cast", "tuner", null)) {
            for (mode in listOf("Computer", "Desk")) assertFalse("$port $mode", needed(port, mode))
        }
        // Without the TV's preset list, an unknown name could be a factory preset.
        assertTrue(needed("hdmi1", "Computer", emptyList()))
        assertFalse(needed("hdmi1", "Desk", emptyList()))
        fun affected(model: String) = needsLowLatency(model, "hdmi1", "Computer", emptyList())
        for (model in listOf("vizio m60-d1", " M60-D1 ")) assertTrue(model, affected(model))
        for (model in listOf("M65-D0", "M60-D10", "")) assertFalse(model, affected(model))
    }

    @Test
    fun otherModelsKeepFullControlOfTheSetting() {
        tv.model = "M65-D0"
        tv.values[BACKUP_MODE] = "Computer"
        assertTrue(picture.lockLowLatency(row(), null).enabled)
        assertEquals("Off", set("Off"))
        picture.select("Desk")
        assertEquals("Off", tv.values[latency])
        assertEquals(listOf(latency, BACKUP_MODE), tv.writes)
    }

    @Test
    fun lumoTvKeepsFullControlOfTheSettingOnTheSameModel() {
        tv.software = LUMO_TV
        for (port in listOf("hdmi1", "hdmi2", "hdmi3", "hdmi4")) {
            for (mode in listOf("Computer", "Desk")) {
                savedOff(mode, port)
                picture.select(mode)
                assertEquals("$port $mode", "Off", tv.values[latency])
                assertEquals(listOf(BACKUP_MODE), tv.writes)
                assertEquals("On", set("On"))
                assertEquals(row(), picture.lockLowLatency(row(), null))
                assertEquals("Off", set("Off"))
            }
        }
        tv.values[BACKUP_MODE] = "Standard"
        assertTrue(picture.lockLowLatency(row(), "Night").enabled)
        assertEquals("Night", picture.create(draft(latency to "Off")))
        assertEquals("Off", tv.values[latency])
    }

    @Test
    fun aBackupOfLumoTvRestoresOff() {
        tv.software = LUMO_TV
        tv.values[BACKUP_MODE] = "Computer"
        tv.values[latency] = "Off"
        val copy = tv.save()
        picture.select("Standard")
        val report = tv.restore(tv.preview(copy))
        assertEquals(listOf("Computer", "Off"), listOf(tv.values[BACKUP_MODE], tv.values[latency]))
        assertTrue(report.problems.isEmpty())
        assertFalse(report.latencyKept)
    }

    @Test
    fun onlyATvThatNamesLumoTvIsExempt() {
        tv.values[BACKUP_MODE] = "Computer"
        for (name in listOf(null, "", "SmartCast", "lumo tv", "Lumo TV 2")) {
            tv.software = name
            assertThrows("$name", IllegalArgumentException::class.java) { set("Off") }
        }
        tv.software = LUMO_TV
        tv.afterMenu = { if (it == TV_INFORMATION) throw IOException("no answer") }
        assertThrows(IllegalArgumentException::class.java) { set("Off") }
        assertTrue(tv.writes.isEmpty())
    }

    @Test
    fun aTvIsAskedForItsSystemOnlyWhereTheRuleApplies() {
        val asked = "/menu_native/dynamic/tv_settings/$TV_INFORMATION"
        tv.values[BACKUP_MODE] = "Standard"
        picture.lockLowLatency(row(), null)
        tv.input = "hdmi5"
        tv.values[BACKUP_MODE] = "Computer"
        picture.lockLowLatency(row(), null)
        assertFalse(asked in tv.reads)
        tv.input = "hdmi1"
        picture.lockLowLatency(row(), null)
        assertEquals(1, tv.reads.count { it == asked })
    }

    @Test
    fun offIsRefusedWithoutAWriteButOnStaysPossible() {
        for (mode in listOf("Computer", "Desk")) {
            tv.values[BACKUP_MODE] = mode
            val refusal = assertThrows(IllegalArgumentException::class.java) { set("Off") }
            assertEquals(R.string.locked_low_latency, refusal.userMessage().id)
            assertTrue(tv.writes.isEmpty())
        }
        tv.values[latency] = "Off"
        assertEquals("On", set("On"))
        assertEquals(listOf(latency), tv.writes)
    }

    @Test
    fun offStaysAvailableOnOtherInputsAndInOtherPresets() {
        val free = listOf("hdmi5" to "Computer", "hdmi5" to "Desk", "cast" to "Desk", "hdmi1" to "Standard")
        for ((port, mode) in free) {
            tv.input = port
            tv.values[BACKUP_MODE] = mode
            tv.values[latency] = "On"
            assertEquals("Off", set("Off"))
            assertEquals("Off", tv.values[latency])
        }
    }

    @Test
    fun choosingAModeSavedWithOffTurnsTheSettingBackOn() {
        for (mode in listOf("Computer", "Desk")) {
            savedOff(mode, "hdmi2")
            assertEquals(mode, picture.select(mode))
            assertEquals("On", tv.values[latency])
            assertEquals(listOf(BACKUP_MODE, latency), tv.writes)
            tv.values[latency] = "Off"
            picture.select(mode)
            assertEquals("The mode was already active", "On", tv.values[latency])
        }
        savedOff("Desk", "hdmi5")
        picture.select("Desk")
        assertEquals("Off", tv.values[latency])
    }

    @Test
    fun aTvWithoutTheSettingOrWithItLockedIsLeftAlone() {
        savedOff("Desk", "hdmi1")
        tv.readonly = latency
        assertEquals("Desk", picture.select("Desk"))
        assertEquals(listOf(BACKUP_MODE), tv.writes)
        tv.missingFolder = MORE_PICTURE
        assertEquals("Computer", picture.select("Computer"))
        tv.missingFolder = ""
        tv.values.remove(latency)
        assertEquals("Desk", picture.select("Desk"))
    }

    @Test
    fun aSettingThatStaysOffIsReportedAfterTheModeChange() {
        savedOff("Desk", "hdmi1")
        tv.ignoreWrite = latency
        val failure = assertThrows(IllegalStateException::class.java) { picture.select("Desk") }
        assertEquals(R.string.issue_low_latency_off, failure.userMessage().id)
        assertEquals("Desk", tv.values[BACKUP_MODE])
    }

    @Test
    fun aNewModeEndsWithTheSettingOnAndLeavesItsPresetAlone() {
        tv.values[latency] = "Off"
        val refusal = assertThrows(IllegalArgumentException::class.java) { picture.create(draft(latency to "Off")) }
        assertEquals(R.string.locked_low_latency, refusal.userMessage().id)
        assertTrue(tv.writes.isEmpty())
        assertEquals("Night", picture.create(draft(brightness to "27")))
        assertEquals("Night", tv.values[BACKUP_MODE])
        assertEquals("On", tv.values[latency])
        picture.select("Standard")
        assertEquals("Off", tv.values[latency])
    }

    @Test
    fun aNewModeOnHdmi5MayTurnTheSettingOff() {
        tv.input = "hdmi5"
        assertEquals("Night", picture.create(draft(latency to "Off")))
        assertEquals("Off", tv.values[latency])
        picture.select("Standard")
        assertEquals("On", tv.values[latency])
    }

    @Test
    fun aSavedModeIsNotReportedAsFailedWhenOnlyThisSettingStaysOff() {
        tv.values[latency] = "Off"
        tv.ignoreWrite = latency
        val result = assertThrows(ModeSaved::class.java) { picture.create(draft(brightness to "27")) }
        assertEquals(R.string.saved_check_setting, result.reason.id)
        assertEquals("Night", tv.values[BACKUP_MODE])
    }

    @Test
    fun theRowIsLockedWithItsReasonOnlyWhereOffIsRefused() {
        val standard = row()
        assertEquals(standard, picture.lockLowLatency(standard, null))
        tv.values[BACKUP_MODE] = "Computer"
        val locked = picture.lockLowLatency(row(), null)
        assertFalse(locked.enabled)
        assertEquals(R.string.locked_low_latency, locked.availabilityHint())
        tv.values[latency] = "Off"
        assertTrue("On repairs the picture", picture.lockLowLatency(row(), null).enabled)
        tv.values[BACKUP_MODE] = "Standard"
        val drafted = picture.lockLowLatency(row(), "Night")
        assertEquals(listOf(false, "On"), listOf(drafted.enabled, drafted.value))
        tv.input = "hdmi5"
        assertTrue(picture.lockLowLatency(row(), "Night").enabled)
    }

    @Test
    fun aBackupWithOffSwitchesTheModeButReportsTheSetting() {
        tv.input = "hdmi5"
        tv.values[BACKUP_MODE] = "Computer"
        tv.values[latency] = "Off"
        val copy = tv.save()
        tv.input = "hdmi1"
        tv.values[BACKUP_MODE] = "Standard"
        val report = tv.restore(tv.preview(copy))
        assertEquals("Computer", tv.values[BACKUP_MODE])
        assertEquals("On", tv.values[latency])
        assertEquals(listOf(latency), report.problems.map { it.path })
        assertNull(report.modeProblem)
        assertTrue(report.latencyKept)
    }
}
