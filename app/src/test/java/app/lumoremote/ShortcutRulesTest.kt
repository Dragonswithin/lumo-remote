/**
 * Checks web-address safety, shortcut validation, collection limits and visible and saved pin order
 * on the JVM. No requests or files are used. JUnit reports invalid edits or credential exposure.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class ShortcutRulesTest {
    private val site =
        CustomShortcut("", " Example   shortcut ", "https://example.org/player", "phone")
    private val blank = ShortcutList(emptyList(), emptyList())

    @Test
    fun unavailableTvHidesCatalogAndTvLinksWithoutChangingSavedPins() {
        val phone = site.copy(id = "phone")
        val tv = site.copy(id = "page", opens = "tv")
        val server = tv.copy(id = "server", jellyfin = true)
        val pins =
            listOf(
                PinnedShortcut("1", "Catalog"),
                PinnedShortcut(phone.id, "Phone"),
                PinnedShortcut(server.id, "Jellyfin"),
                PinnedShortcut(phone.id, "Second copy"),
                PinnedShortcut(tv.id, "TV page"),
            )
        val saved = ShortcutList(pins, listOf(phone, tv, server))
        assertEquals(listOf(pins[1], pins[3]), saved.remotePins(false))
        assertEquals(pins, saved.pins)
        assertEquals(pins, saved.remotePins(true))
        assertTrue(saved.copy(pins = pins.take(1)).remotePins(false).isEmpty())
        assertTrue(blank.remotePins(true).isEmpty())
    }

    @Test
    fun invalidSavedLinksStayInAppsForRepair() {
        val bad = site.copy(id = "invalid", url = "https://")
        val unknown = site.copy(id = "unknown", opens = "other")
        val rows = listOf(bad, bad.copy(id = "tv", opens = "tv"), unknown)
        val saved = ShortcutList(rows.map { PinnedShortcut(it.id, it.name) }, rows)
        assertTrue(saved.remotePins(true).isEmpty())
        assertTrue(saved.remotePins(false).isEmpty())
        assertEquals(3, saved.pins.size)
    }

    @Test
    fun damagedLinksCanBeRepairedOneAtATimeWithoutAcceptingNewInvalidEdits() {
        val links = listOf(site.copy(id = "one", url = "https://"), site.copy(id = "two", url = "bad"))
        val state = json("custom_apps" to org.json.JSONArray(links.map { it.toJson() }))
        val first = links.first().copy(url = site.url)
        val partlyFixed = saveShortcuts(state, shortcuts(state).editShortcut(first, false), emptySet())
        assertEquals(site.url, partlyFixed.phoneUrl("one"))
        assertNull(partlyFixed.phoneUrl("two"))
        assertEquals("bad", partlyFixed.custom.last().url)
        assertThrows(IllegalArgumentException::class.java) {
            val modified = partlyFixed.custom.last().copy(url = "still broken")
            saveShortcuts(state, partlyFixed.copy(custom = listOf(first, modified)), emptySet())
        }
        val second = links.last().copy(url = "https://example.org/second")
        val fixed = saveShortcuts(state, partlyFixed.editShortcut(second, false), emptySet())
        assertEquals(second.url, fixed.phoneUrl("two"))
    }

    @Test
    fun checksAuthorityAndCredentialsWithoutEchoingPrivateText() {
        for (value in
            listOf(
                "https://private:pass@example.org/",
                "https://@example.org/path",
                "https://example.org:0",
                "https://example.org:65536",
                "https://example.org:",
                "https://example.org:-1",
                "https://example.org:abc",
                "javascript:alert(1)",
                "https://example.org?API_KEY=private",
                "https://example.org?a=b&%74oken=private",
                "https://example.org#access_token=private",
                "https://example.org/?a=" + "a".repeat(32),
                "https://example.org/a b",
                "https://example.org/" + "a".repeat(490),
            )) {
            val error = webAddressError(value)
            assertNotNull(error)
            assertFalse(error!!.arguments.any { "private" in it.toString() })
            assertEquals("", safeWebsite(value))
            assertNull(shortcutIconPage(value))
            val invalid = site.copy(url = value, id = "existing")
            assertThrows(IllegalArgumentException::class.java) {
                saveShortcuts(json(), ShortcutList(emptyList(), listOf(invalid)), emptySet())
            }
            assertNull(ShortcutList(emptyList(), listOf(invalid)).phoneUrl(invalid.id))
        }
        val address = "https://example.org:8443/a?q=example#section"
        assertEquals("example.org:8443", safeWebsite(address))
        assertEquals("https://example.org:8443/a", shortcutIconPage(address))
        assertNull(webAddressError("http://example.org/"))
        assertNull(shortcutIconPage("http://example.org/"))
        assertNull(webAddressError("https://[fd00::1]:443/path"))
    }

    @Test
    fun namesAndDestinationsHaveLocalErrors() {
        val invalid = site.copy(name = "", url = "", opens = "").errors()
        assertNotNull(invalid.name)
        assertNotNull(invalid.address)
        assertNotNull(invalid.destination)
        assertNotNull(shortcutNameError("x".repeat(31)))
        assertNotNull(shortcutNameError("a\u0000"))
        assertNull(shortcutNameError("x".repeat(30)))
        assertNull(site.errors().first)
        assertEquals("Example shortcut", shortcutName(site.name))
    }

    @Test
    fun editingUpdatesOnlyDefaultLabelsAndKeepsTheSameDevice() {
        val saved = blank.editShortcut(site, true)
        val row = saved.custom.single()
        assertTrue(row.id.startsWith("custom-"))
        assertEquals(row.id, saved.pins.single().app)
        val renamed = saved.editShortcut(row.copy(name = "Updated"), false)
        assertEquals("Updated", renamed.pins.single().label)
        val named = saved.copy(pins = listOf(PinnedShortcut(row.id, "My pin")))
        assertEquals(named.pins, named.editShortcut(row.copy(name = "Other"), true).pins)
        assertEquals(blank, saved.withoutShortcut(row.id))
        val unpinned = saved.toggled(row.id, row.name)
        assertTrue(unpinned.pins.isEmpty())
        assertEquals(saved, unpinned.toggled(row.id, row.name))
    }

    @Test
    fun supportsFullListsAndMoveBoundariesWithoutLosingOrder() {
        val slots = (1..100).map { PinnedShortcut(it.toString(), "Item $it") }
        val full = ShortcutList(slots, (1..50).map { site.copy(id = "entry-$it") })
        assertNull(full.limitError())
        assertNotNull(full.copy(pins = slots + slots.first()).limitError())
        assertNotNull(full.copy(custom = full.custom + site).limitError())
        val changed = full.moved(0, 99)
        assertEquals(slots.first(), changed.pins.last())
        assertEquals(full, changed.moved(99, 0))
        assertEquals(full, full.moved(-1, 2))
        assertEquals(full, full.moved(1, 100))
        assertEquals(2, pinKeys(listOf(slots.first(), slots.first())).distinct().size)
        val saved = json()
        saveShortcuts(saved, changed, slots.map { it.app }.toSet())
        assertEquals(changed.pins, shortcuts(saved).pins)
        assertEquals(50, shortcuts(saved).custom.size)
    }
}
