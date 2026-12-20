/**
 * Checks the pure parts of returning a TV to its last input: which shown input is worth saving,
 * which saved input a TV is sent back to, and the per-TV opt-in that forgets the input when turned
 * off. State is in memory; there is no device, scheduler or disk access.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class LastInputTest {
    private fun input(id: String, selected: Boolean = false, visible: Boolean = true, enabled: Boolean = true) =
        TvInput(id, id.uppercase(), "", enabled, selected, visible)

    @Test
    fun onlyASelectablePortIsRemembered() {
        assertEquals("hdmi5", rememberedInput(input("hdmi5", selected = true)))
        assertEquals("cast", rememberedInput(input("cast", selected = true)))
        assertNull(rememberedInput(null))
        assertNull(rememberedInput(input("hdmi2", selected = true, visible = false)))
        assertNull(rememberedInput(input("airplay", selected = true)))
    }

    @Test
    fun returnsOnlyToTheSavedPortAndNeverSubstitutesAnother() {
        val started = listOf(input("hdmi1", selected = true), input("hdmi5"), input("cast"))
        assertEquals("hdmi5", returnTarget(started, "hdmi5")?.id)
        assertEquals("cast", returnTarget(started, "cast")?.id)
        assertNull(returnTarget(started, "hdmi1"))
        assertNull(returnTarget(started, null))
        assertNull(returnTarget(started, "hdmi3"))
        assertNull(returnTarget(started.map { if (it.id == "hdmi5") it.copy(visible = false) else it }, "hdmi5"))
        assertNull(returnTarget(started.map { if (it.id == "hdmi5") it.copy(enabled = false) else it }, "hdmi5"))
    }

    @Test
    fun theOptInBelongsToTheSelectedTvAndForgetsTheInputWhenOff() {
        val saved = DeviceStore(MemoryFile(), { "fixture" }, { null }, {})
        fun add(kind: String, host: String) =
            saved.update {
                remember(it, kind, json("host" to host, "pin" to host, "auth" to "token", "model" to "Display"))
            }
        val tv = add("tv", "one")
        assertFalse(publicDevices(saved.snapshot()).current!!.returnLastInput)
        saved.update { returnToLastInput(it, tv, true) }
        saved.saveLastInput(tv, "hdmi5")
        assertTrue(publicDevices(saved.snapshot()).current!!.returnLastInput)
        assertEquals("hdmi5", saved.lastInput(tv))
        val bar = add("soundbar", "bar")
        assertThrows(IllegalArgumentException::class.java) { saved.update { returnToLastInput(it, bar, true) } }
        saved.update {
            selectDevice(it, tv)
            returnToLastInput(it, tv, false)
        }
        assertFalse(publicDevices(saved.snapshot()).current!!.returnLastInput)
        assertNull(saved.lastInput(tv))
    }
}
