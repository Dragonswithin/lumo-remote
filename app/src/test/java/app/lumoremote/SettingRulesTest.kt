/**
 * Tests draft validation, accessible slider values and firmware labels on the JVM. No files or
 * devices are touched. JUnit reports invalid acceptance, stale submissions or a lost draft.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class SettingRulesTest {
    private val range =
        MenuEntry(
            "balance",
            "Balance",
            true,
            ControlKind.RANGE,
            "-5",
            min = -10,
            max = 13,
            step = 5,
        )
    private val reset =
        MenuEntry("reset", "Factory reset", true, ControlKind.ACTION, typed = "RESET")

    @Test
    fun rejectsInvalidValuesWithoutClosingOrCallingTheDevice() {
        val editor = SettingEditor()
        editor.open("audio", range)
        val submitted = mutableListOf<String>()
        assertEquals("-5", editor.input)
        for (value in listOf("", "x", "4.1", "-12", "-4", "12", "14", "101", "9".repeat(2000))) {
            editor.edit(value)
            editor.apply(range) { submitted += it }
            assertTrue(editor.input.length <= 128)
            assertTrue(editor.isOpen("audio", range))
            assertNotNull(editor.error)
        }
        assertTrue(submitted.isEmpty())
        editor.edit("-10")
        editor.apply(range) { submitted += it }
        editor.apply(range) { submitted += it }
        assertEquals(listOf("-10"), submitted)
        assertFalse(editor.isOpen("audio", range))
    }

    @Test
    fun rejectedWritesKeepDraftsAndIgnoreRepeatedSubmission() {
        val editor = SettingEditor()
        val item = LocatedControl("audio", range)
        val error = Guidance(R.string.issue_choice_rejected)
        assertFalse(editor.reject(error))
        editor.open(item.folder, range)
        editor.edit("5")
        editor.apply(range) { editor.beginWrite(item) }
        assertTrue(editor.submitting)
        editor.apply(range) { fail("A pending edit cannot be submitted twice") }
        editor.edit("-5")
        assertTrue(editor.reject(error))
        assertFalse(editor.submitting)
        assertEquals(error, editor.error)
        assertEquals("5", editor.input)
        assertTrue(editor.isOpen(item.folder, range))
        editor.edit("10")
        assertNull(editor.error)
        editor.apply(range) { editor.beginWrite(item) }
        assertFalse(editor.reject(Guidance(R.string.issue_picture_context)))
        assertFalse(editor.isOpen(item.folder, range))
        assertEquals("", editor.input)
        assertFalse(editor.submitting)
    }

    @Test
    fun resetNeedsTheExactPhraseAndCancellationForgetsIt() {
        val editor = SettingEditor()
        editor.open("system", reset)
        editor.edit("reset")
        editor.apply(reset) { fail() }
        assertNotNull(editor.error)
        editor.edit("RESET")
        editor.close()
        editor.apply(reset) { fail() }
        editor.open("system", reset)
        assertEquals("", editor.input)
        editor.edit("RESET")
        editor.apply(reset) { assertEquals("RESET", it) }
        assertFalse(editor.isOpen("system", reset))
        assertNull(editor.error)
        assertEquals("", editor.input)
    }

    @Test
    fun sliderSnapsToValidTicksIncludingNegativeAndUnevenRanges() {
        val spec = range.range()!!
        assertEquals(4L, spec.lastIndex)
        assertEquals(-10, spec.at(-1))
        assertEquals(-5, spec.nearest(-6.5f))
        assertEquals(10, spec.nearest(13f))
        assertEquals(10, spec.at(Long.MAX_VALUE))
        assertNull(spec.error("-5"))
        assertNotNull(SettingRange(1, 5, 0).error("2"))
        val huge = SettingRange(Int.MIN_VALUE, Int.MAX_VALUE, 1)
        assertEquals(Int.MAX_VALUE, huge.at(huge.lastIndex))
        assertTrue(huge.accepts(Int.MAX_VALUE))
        assertFalse(SettingRange(1, 1, 0).accepts(1))
        assertNotNull(range.copy(enabled = false).inputError("0"))
        assertNotNull(range.copy(fixed = true).inputError("0"))
        assertNotNull(range.copy(min = null).inputError("0"))
    }

    @Test
    fun presetErrorsAreDistinctAndFirmwareNamesAreReadable() {
        val errors =
            listOf("", "a".repeat(25), "a\u200bb", "Movie*", " MOVIE ").map {
                pictureNameError(it, listOf("Movie*"))
            }
        assertFalse(null in errors)
        assertEquals(5, errors.distinct().size)
        assertNull(pictureNameError("Cinema 2", listOf("Cinema")))
        assertEquals("System", settingLabel("system", "system"))
        assertEquals(R.string.vizio_tv_remote, range.copy(name = "vizio_tv_remote").titleResource)
        assertEquals(R.string.reset_device, reset.copy(name = "factory_reset").titleResource)
        assertNull(range.titleResource)
        assertEquals("Lip sync", settingLabel("lip_sync", ""))
        assertEquals("HDMI-1", settingLabel("hdmi1", "HDMI-1"))
    }
}
