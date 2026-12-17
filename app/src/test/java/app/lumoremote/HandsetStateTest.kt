/**
 * Exercises handset state across delayed replies, navigation and failed commands using an
 * in-memory store on the JVM. No device or disk I/O. Stale readings and cross-TV changes fail.
 * HDMI source choices remain usable when the TV changes UHD permissions during a tap.
 */
package app.lumoremote

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class HandsetStateTest {
    private val file = MemoryFile()
    private fun reopen() = DeviceStore(file, { "phone" }, { null }, {})
    private val store = reopen()
    private val screens = ScreenRequests(store)
    private fun add(host: String) =
        store.update {
            remember(it, "tv", json("host" to host, "pin" to "test", "auth" to "example"))
        }
    private val first = add("192.0.2.1")
    private val second = add("192.0.2.2")

    @Test
    fun aPortTapSurvivesARefreshWithoutInventingPermissionToChangeUhd() {
        val picker = HandsetInputs()
        val source = TvInput("hdmi1", "HDMI-1", "", enabled = true, selected = true)
        val scan = checkNotNull(picker.observe(first, listOf(source)))
        val plain = picker.options.single()
        picker.finish(scan, mapOf(source.id to InputColor(true, UhdColor.ON)))
        assertNull(picker.choice("missing", UhdColor.ON))
        assertNull(checkNotNull(picker.choice(plain.id, plain.uhd)).uhd)
        val off = checkNotNull(picker.choice(source.id, UhdColor.OFF))
        assertEquals(UhdColor.OFF, off.uhd)
        picker.confirmed(source.id, InputColor(false, UhdColor.ON))
        val locked = checkNotNull(picker.choice(off.id, off.uhd))
        assertNull(locked.uhd)
        assertEquals(UhdColor.ON, locked.readOnlyUhd)
        picker.confirmed(source.id, null)
        assertEquals(plain, picker.options.single())
    }

    @Test
    fun resumingOnSmartCastDoesNotReusePermissionsFromHdmi() {
        val picker = HandsetInputs()
        val hdmi = TvInput("hdmi1", "HDMI-1", "", enabled = true, selected = true)
        val cast = TvInput("cast", "SmartCast", "", enabled = true, selected = false)
        val scan = checkNotNull(picker.observe(first, listOf(hdmi, cast)))
        picker.finish(scan, mapOf(hdmi.id to InputColor(true, UhdColor.ON)))
        picker.leave()
        val now = listOf(hdmi.copy(selected = false), cast.copy(selected = true))
        val fresh = checkNotNull(picker.observe(first, now))
        assertTrue(fresh.previous.isEmpty())
        picker.confirmed(hdmi.id, InputColor(true, UhdColor.ON))
        picker.finish(fresh, null)
        assertEquals("cast", picker.options.single { it.selected }.id)
        assertNull(picker.options.single { it.id == hdmi.id }.uhd)
    }

    @Test
    fun screenOffSurvivesRestartOnlyOnTheOriginalTvAndInput() {
        val oldPoll = screens.read(first)
        val off = screens.send(first, "hdmi1", wake = false) {
            assertNull(screens.send(first, "hdmi1", wake = false) { error("Duplicate command") })
            true
        }
        assertTrue(checkNotNull(off).off)
        assertTrue(screens.observeInput(first, "hdmi2", oldPoll).off)
        val next = ScreenRequests(reopen())
        assertFalse(next.read(second).off)
        val reading = next.read(first)
        assertTrue(next.observeInput(first, null, reading).off)
        assertTrue(next.observeInput(first, "hdmi1", reading).off)
        assertNull(next.send(first, "hdmi1", wake = false) { error("Stale button") })
        val restored = next.send(first, "hdmi1", wake = true) { true }
        assertFalse(checkNotNull(restored).off)
        assertFalse(ScreenRequests(reopen()).read(first).off)
    }

    @Test
    fun failedCommandsDoNotToggleTheScreenAndAChangedInputClearsIt() {
        assertThrows(IOException::class.java) {
            screens.send(first, "hdmi1", wake = false) { throw IOException() }
        }
        assertFalse(screens.read(first).off)
        screens.send(first, "hdmi1", wake = false) { true }
        assertNull(screens.send(first, "hdmi1", wake = true) { false })
        assertTrue(ScreenRequests(reopen()).read(first).off)
        assertFalse(screens.observeInput(first, "hdmi2", screens.read(first)).off)
        assertFalse(ScreenRequests(reopen()).read(first).off)
    }

    @Test
    fun lostAcknowledgmentOrNewerRestoreDoesNotPersistScreenOff() {
        assertNull(screens.send(first, null, wake = false) { false })
        val result = screens.send(first, null, wake = false) {
            screens.restored(first)
            true
        }
        assertFalse(checkNotNull(result).off)
        assertFalse(ScreenRequests(reopen()).read(first).off)
    }

    @Test
    fun unknownInputKeepsTheToggleUntilAnExplicitRestoreAndRemovalDropsIt() {
        val original = store.revision
        screens.restored(first)
        assertEquals(original, store.revision)
        screens.send(first, null, wake = false) { true }
        val next = ScreenRequests(reopen())
        assertTrue(next.observeInput(first, "hdmi1", next.read(first)).off)
        store.update { removeDevice(it, first) }
        assertFalse(ScreenRequests(reopen()).read(first).off)
    }

    @Test
    fun reopeningKeepsButtonsUsableWhileCheckingForChanges() {
        val option = HandsetOption()
        val timer = MenuEntry("sleep_timer", "Sleep", true, ControlKind.CHOICE, value = "Off")
        option.request(fresh = true)(timer)
        val receive = option.request(fresh = false)
        assertTrue(option.reading)
        assertFalse(option.loading)
        assertSame(timer, option.entry)
        receive(timer.copy())
        assertSame(timer, option.entry)
        assertFalse(option.reading)
        option.request(fresh = false)(timer.copy(value = "30"))
        assertEquals("30", option.entry?.value)
    }

    @Test
    fun pickerRefreshDiscardsLatePollsAndOldInputChoices() {
        val option = HandsetOption()
        val old = MenuEntry("picture_mode", "Mode", true, ControlKind.CHOICE, value = "Standard")
        val current = old.copy(value = "Game")
        option.request(fresh = true)(old)
        val poll = option.request(fresh = false)
        assertEquals(old, option.entry)
        val picker = option.request(fresh = true)
        assertNull(option.entry)
        assertTrue(option.loading)
        picker(current)
        poll(old)
        assertEquals(current, option.entry)
        assertFalse(option.loading)
        val pending = option.request(fresh = true)
        option.clear()
        pending(old)
        assertNull(option.entry)
        assertFalse(option.loading)
        option.request(fresh = true)(null)
        assertFalse(option.loading)
        assertNull(option.entry)
    }
}
