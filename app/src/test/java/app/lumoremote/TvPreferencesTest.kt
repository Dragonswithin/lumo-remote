/**
 * Verifies default pins, saved layouts and Home choices on identical TVs using in-memory pairing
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
    private val expectedPins = listOf(
        PinnedShortcut("44", "YouTube"),
        PinnedShortcut("33", "Prime Video"),
        PinnedShortcut("34", "Netflix"),
        PinnedShortcut("90", "Tubi"),
    )
    private val catalog = expectedPins.map { it.app }.toSet()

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
    fun firstTvOffersOnlyCatalogPinsInOrderWhenTvAppsAreAvailable() {
        val buttons = shortcuts(open().snapshot())
        assertEquals(ShortcutList(expectedPins, emptyList()), buttons)
        assertTrue(buttons.remotePins(false).isEmpty())
        assertEquals(expectedPins, buttons.remotePins(true).map { it.value })
        assertTrue(buttons.pins.all { buttons.destination(it.app) == ShortcutDestination.TV })
    }

    @Test
    fun savedTwoButtonAndEmptyLayoutsStayIntactAfterReopening() {
        for (pins in listOf(expectedPins.take(2), emptyList())) {
            store.update { saveShortcuts(it, shortcuts(it).copy(pins = pins), emptySet()) }
            assertEquals(pins, shortcuts(open().snapshot()).pins)
        }
    }

    @Test
    fun changingArtworkOptionsLeavesHomeAndPinsIntact() {
        edit(first, "44", "Favorite")
        for (options in listOf(ArtworkOptions(apps = true, sites = true), ArtworkOptions())) {
            store.saveArtwork(options)
            val restored = open().snapshot()
            assertEquals("44", restored.homeApp())
            assertEquals(listOf(PinnedShortcut("44", "Favorite")), shortcuts(restored).pins)
        }
    }

    @Test
    fun homeAndPinnedAppsAreIndependentAfterReopeningAndChangingAddresses() {
        edit(first, "44", "First")
        val next = add("second")
        assertEquals("", store.snapshot().homeApp())
        assertEquals(expectedPins, shortcuts(store.snapshot()).pins)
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
        assertEquals(expectedPins, shortcuts(store.snapshot()).pins)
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
        assertEquals(expectedPins, shortcuts(store.snapshot()).pins)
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
