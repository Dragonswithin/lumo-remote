/**
 * Verifies independent pin layouts and Home choices on identical TVs using in-memory pairing
 * records. Runs on the JVM without device or disk access. Any cross-device mutation fails a test.
 */
package app.lumoremote

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class TvPreferencesTest {
    private val saved = MemoryFile()

    private fun open() = DeviceStore(saved, { "phone" }, { null }, {})

    private val store = open()
    private val first = add("first")
    private val catalog = setOf("33", "44")

    private fun add(number: String): String = store.update {
        remember(
            it, "tv", json(
                "serial" to number, "host" to "home-$number", "pin" to "pin-$number",
                "model" to "Identical TV", "auth" to "paired",
            )
        )
    }

    private fun edit(id: String, shortcut: String, title: String) {
        store.update { state ->
            state.setHomeApp(id, shortcut)
            val pins = if (shortcut.isEmpty()) emptyList() else listOf(PinnedShortcut(shortcut, title))
            saveShortcuts(state, shortcuts(state).copy(pins = pins), catalog)
        }
    }

    @Test
    fun homeAndPinnedAppsAreIndependentAfterReopeningAndChangingAddresses() {
        edit(first, "44", "First")
        val next = add("second")
        assertEquals("", store.snapshot().homeApp())
        assertEquals(2, shortcuts(store.snapshot()).pins.size)
        edit(next, "33", "Second")
        assertThrows(IllegalArgumentException::class.java) { store.update { it.setHomeApp(first, "") } }
        val reopened = open()
        assertEquals("33", reopened.snapshot().homeApp())
        assertEquals(listOf(PinnedShortcut("33", "Second")), shortcuts(reopened.snapshot()).pins)
        reopened.update {
            selectDevice(it, first)
            selectedDeviceRecord(it, first).put("host", "new-address")
        }
        assertEquals("44", reopened.snapshot().homeApp())
        assertEquals(listOf(PinnedShortcut("44", "First")), shortcuts(reopened.snapshot()).pins)
        reopened.saveGroupVisible(true)
        reopened.update { selectDevice(it, "all") }
        assertEquals("", reopened.snapshot().homeApp())
        assertThrows(IllegalArgumentException::class.java) { reopened.update { it.setHomeApp(next, "44") } }
    }

    @Test
    fun oldSharedChoicesRemainUntilEditedAndNewTvsStartWithDefaults() {
        val next = add("second")
        val old = PinnedShortcut("44", "Original")
        store.update {
            it.put("home_app", "44")
            it.put("shortcuts", JSONArray().put(old.toJson()))
        }
        edit(next, "", "")
        assertTrue(shortcuts(store.snapshot()).pins.isEmpty())
        assertEquals("", store.snapshot().homeApp())
        store.update { selectDevice(it, first) }
        assertEquals(listOf(old), shortcuts(store.snapshot()).pins)
        assertEquals("44", store.snapshot().homeApp())
        add("third")
        assertEquals("", store.snapshot().homeApp())
        assertEquals(2, shortcuts(store.snapshot()).pins.size)
        val bar = store.update { remember(it, "soundbar", json("host" to "bar", "pin" to "bar-pin")) }
        assertThrows(IllegalArgumentException::class.java) { store.update { it.setHomeApp(bar, "44") } }
        assertEquals("", store.snapshot().homeApp())
    }

    @Test
    fun forgettingTheLastTvLeavesNoLegacyHomeOrPinDefaultsForItsReplacement() {
        store.update {
            it.put("home_app", "44").put("shortcuts", JSONArray())
            removeDevice(it, first)
        }
        add("replacement")
        assertEquals("", store.snapshot().homeApp())
        assertEquals(2, shortcuts(store.snapshot()).pins.size)
    }

    @Test
    fun removingAPhoneShortcutCleansOnlyItsReferencesOnEachTv() {
        val site = CustomShortcut("movie", "Movies", "https://example.org/play", "tv")
        val pin = PinnedShortcut(site.id, site.name)
        store.update {
            saveShortcuts(it, ShortcutList(listOf(pin), listOf(site)), catalog)
            it.setHomeApp(first, site.id)
        }
        val second = add("second")
        val remaining = PinnedShortcut("33", "Second")
        store.update {
            saveShortcuts(it, ShortcutList(listOf(pin, remaining), listOf(site)), catalog)
            it.setHomeApp(second, "33")
            selectDevice(it, first)
            saveShortcuts(it, ShortcutList(emptyList(), emptyList()), catalog)
        }
        assertEquals("", store.snapshot().homeApp())
        store.update { selectDevice(it, second) }
        assertEquals("33", store.snapshot().homeApp())
        assertEquals(listOf(remaining), shortcuts(store.snapshot()).pins)
    }
}
