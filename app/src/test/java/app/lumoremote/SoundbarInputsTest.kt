/**
 * Tests soundbar input names, source commands and name editor rules on the JVM. Uses only
 * in-memory data. Runs synchronously and reports mismatches through JUnit.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class SoundbarInputsTest {
    private val fixture = SoundbarFixture()
    private val soundbar = Soundbar(fixture.device)
    private val menu = Menus(fixture.device, "soundbar")

    @Test
    fun editingAndClearingNamesDoNotChangeTheSource() {
        val line = menu.browse("input").first { it.name == "line" }
        assertEquals(ControlKind.TEXT, line.kind)
        assertTrue(line.allowEmpty)
        assertNull(line.inputError(""))
        assertNotNull(line.inputError("x".repeat(25)))
        assertNotNull(line.inputError("invalid\nname"))
        assertNotNull(line.copy(allowEmpty = false).inputError(""))
        menu.change("input", "line", "  Radio  ")
        assertEquals("Radio", fixture.values["input/line"])
        menu.change("input", "line", "")
        assertEquals("", fixture.values["input/line"])
        assertEquals(listOf("input/line", "input/line"), fixture.writes)
        assertEquals("Digital", fixture.source)
    }

    @Test
    fun duplicateNicknamesKeepTheirPortIdentitiesAndOnlyUseOriginalSourceCommands() {
        menu.change("input", "line", "Console")
        val bar = soundbar.status()
        assertEquals(listOf("Console · Line", "Console · Digital"), bar.inputs.map { it.label })
        assertEquals("Console · Digital", bar.inputLabel)
        assertEquals("digital", bar.selected?.id)
        assertThrows(IllegalStateException::class.java) { soundbar.input("Console") }
        assertTrue(soundbar.input("line"))
        assertEquals("Line", fixture.source)
        assertEquals("Console · Line", soundbar.status().inputLabel)
        assertTrue(soundbar.input("line"))
        assertEquals(listOf("input/line", "input/current_input"), fixture.writes)
        fixture.missing = "input"
        assertThrows(RemoteException::class.java) { soundbar.status() }
    }

    @Test
    fun changingAReadOnlyOrReplacedPortIsBlockedAndReadbackIsRequired() {
        fixture.readonly = "input/line"
        assertFalse(menu.browse("input").any { it.name == "line" })
        assertThrows(IllegalArgumentException::class.java) { menu.change("input", "line", "Radio") }
        fixture.readonly = ""
        fixture.changedLeaf = "input/line"
        assertThrows(IllegalArgumentException::class.java) { menu.change("input", "line", "Radio") }
        assertThrows(IllegalArgumentException::class.java) { menu.change("input", "current_input", "Radio") }
        assertThrows(IllegalArgumentException::class.java) { menu.change("input", "line", "   ") }
        assertTrue(fixture.writes.isEmpty())
        fixture.changedLeaf = ""
        fixture.rejected = "input/line"
        assertThrows(IllegalArgumentException::class.java) { menu.change("input", "line", "Radio") }
        assertEquals("", fixture.values["input/line"])
    }
}
