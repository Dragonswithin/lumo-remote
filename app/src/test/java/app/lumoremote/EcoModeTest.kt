/**
 * Checks when a TV power off waits for a warning about Eco Mode, on the JVM with synthetic menu
 * rows. Failures mean that a warning is missed, power off is blocked, or a change is misreported.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class EcoModeTest {
    private val eco = EcoReading(true, "Eco Mode", "Quick Start", true)
    private val quick = eco.copy(on = false)
    private val warning = EcoWarning()
    private var off = 0

    private fun tap() = warning.beforePowerOff { off++ }

    @Test
    fun theTvsOwnMenuNamesBothModes() {
        fun row(value: String, vararg choices: String) =
            listOf(MenuEntry("power_mode", "Power Mode", true, ControlKind.CHOICE, value, choices = choices.toList()))
        assertEquals(eco, row("Eco Mode", "Eco Mode", "Quick Start").ecoReading())
        assertEquals(quick, row("Quick Start", "Eco Mode", "Quick Start").ecoReading())
        val only = checkNotNull(row("ECO MODE", "ECO MODE").ecoReading())
        assertTrue(only.on)
        assertFalse(only.changeable)
        assertNull(emptyList<MenuEntry>().ecoReading())
    }

    @Test
    fun ecoModeAsksFirstAndQuickStartOrAnUnknownModeTurnsOffAtOnce() {
        tap()
        assertEquals(1, off)
        warning.read()(quick)
        tap()
        assertEquals(2, off)
        warning.read()(eco)
        tap()
        assertEquals(2, off)
        assertTrue(warning.shown)
        warning.dismiss()
        assertEquals(2, off)
        tap()
        warning.confirm()
        assertEquals(3, off)
        assertFalse(warning.shown)
    }

    @Test
    fun aTapDuringTheReadingWaitsForItButNeverForever() {
        val receive = warning.read()
        assertTrue(tap())
        assertTrue(warning.waiting)
        assertFalse(tap())
        receive(eco)
        assertEquals(0, off)
        assertTrue(warning.shown)
        warning.clear()
        val late = warning.read()
        assertTrue(tap())
        warning.resume()
        assertEquals(1, off)
        late(eco)
        warning.resume()
        assertEquals(1, off)
        assertFalse(warning.shown)
    }

    @Test
    fun theSwitchShowsWhatTheTvKeptAndIgnoresAnOldTv() {
        warning.read()(eco)
        tap()
        assertEquals("Quick Start", warning.value(false))
        warning.change(false)(null)
        assertTrue(warning.on && warning.failed)
        warning.change(false)(eco)
        assertTrue(warning.on && warning.failed)
        val done = warning.change(false)
        assertTrue(warning.changing)
        done(quick)
        assertFalse(warning.on || warning.failed || warning.changing)
        assertTrue(warning.shown)
        val old = warning.change(true)
        warning.clear()
        old(eco)
        assertFalse(warning.on || warning.shown)
        assertEquals(0, off)
    }
}
