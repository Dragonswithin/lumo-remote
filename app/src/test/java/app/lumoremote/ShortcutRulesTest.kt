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
    fun badgesAndSpokenActionsUseTheSavedDestinationEvenForIdenticalLinks() {
        val tv = site.copy(id = "tv", opens = "tv")
        val server = tv.copy(id = "server", jellyfin = true)
        val cast = site.copy(id = "cast", opens = "cast")
        val phone = site.copy(id = "phone")
        val saved = blank.copy(custom = listOf(tv, server, cast, phone))
        for (id in listOf("catalog", tv.id, server.id)) {
            assertEquals(ShortcutDestination.TV, saved.custom.find { it.id == id }.destination)
            assertEquals(guidance(R.string.launch_on_tv, "Library"), saved.openLabel(id, "Library"))
        }
        assertEquals(ShortcutDestination.CAST, cast.destination)
        assertEquals(guidance(R.string.cast_name, "Library"), saved.openLabel(cast.id, "Library"))
        assertEquals(ShortcutDestination.PHONE, phone.destination)
        assertEquals(guidance(R.string.launch_on_phone, "Library"), saved.openLabel(phone.id, "Library"))
    }

    @Test
    fun newShortcutsStartWithHttpsAndTheAddressIsRequired() {
        val draft = site.copy(url = "").editorDraft()
        assertEquals("https://", draft.url)
        assertEquals(R.string.issue_address_required, draft.errors().address?.id)
        assertEquals(R.string.issue_address_required, site.copy(url = "http://").editorDraft().errors().address?.id)
        val typed = draft.copy(url = draft.url + "example.org:8443/player").editorDraft()
        assertEquals("https://example.org:8443/player", typed.url)
        assertNull(typed.errors().first)
    }

    @Test
    fun aTypedSchemeReplacesTheOneInFrontOfTheFieldAndIsSavedOnce() {
        for (typed in listOf("https://", "https://example.org/a", " HTTPS://example.org/a", "http://example.org"))
            assertTrue(typed, bringsWebScheme(typed))
        for (typed in listOf("", "https:/", "example.org?next=https://example.com", "ftp://example.org"))
            assertFalse(typed, bringsWebScheme(typed))
        // The form always sends the field's text behind its own prefix.
        for (typed in listOf("example.org/a", "https://example.org/a", " HTTPS://example.org/a "))
            assertEquals("https://example.org/a", site.copy(url = "https://$typed").editorDraft().url)
    }

    @Test
    fun legacyOrPastedHttpRequiresAnExplicitEditForEveryDestination() {
        val body = "example.org/p/https://cdn.example.org?a=http://other.example.org#https://end"
        for (mode in listOf("tv", "phone", "cast")) {
            val first = site.copy(opens = mode, url = "https://  HtTp://http://$body ").editorDraft()
            assertEquals("http://$body", first.url)
            assertEquals(first, first.editorDraft())
            assertNotNull(first.errors().address)
            assertThrows(IllegalArgumentException::class.java) { blank.editShortcut(first, true) }
            val pasted = first.copy(url = "http://https://HTTPS://$body").editorDraft()
            assertEquals("https://$body", pasted.url)
            assertEquals(pasted.url, blank.editShortcut(pasted, false).custom.single().url)
        }
    }

    @Test
    fun legacyHomeRemainsEditableButCannotLaunchAsTvPhoneOrCast() {
        for (mode in listOf("tv", "phone", "cast")) {
            val old = site.copy(id = "old", url = "http://example.org/", opens = mode)
            val state = json("custom_apps" to org.json.JSONArray().put(old.toJson()), "home_app" to old.id)
            val draft = shortcuts(state).copy(pins = listOf(PinnedShortcut(old.id, "Old")))
            assertEquals(old, saveShortcuts(state, draft, emptySet()).custom.single())
            assertFalse(old.canCast)
            assertNull(draft.phoneUrl(old.id))
            assertTrue(draft.remotePins(true).isEmpty())
            assertFalse(old.id in launchable(emptyMap(), state))
            assertNotNull(old.editorDraft().errors().address)
        }
    }

    @Test
    fun pastedProtocolsCannotBypassAddressValidationOrShortenAnOversizedPasteIntoAValidUrl() {
        for (link in listOf("ftp://example.org", "javascript:alert(1)", "http://example.org:99999",
                "https://user:pass@example.org", "https://example.org/a b", "https://example.org?token=test")) {
            assertNotNull(site.copy(url = "https://$link").editorDraft().errors().address)
        }
        val valid = site.url.padEnd(SHORTCUT_URL_LIMIT, 'a')
        assertNull(site.copy(url = "https://$valid").editorDraft().errors().address)
        val long = site.copy(url = valid + "suffix").editorDraft()
        assertEquals(R.string.issue_url_length, long.errors().address?.id)
        val shorter = long.copy(url = long.url.replaceFirst("https://", "http://")).editorDraft()
        assertEquals(R.string.issue_url_length, shorter.errors().address?.id)
    }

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
        assertEquals(listOf(pins[1], pins[3]), saved.remotePins(false).map { it.value })
        assertEquals(pins, saved.pins)
        assertEquals(pins, saved.remotePins(true).map { it.value })
        assertTrue(saved.copy(pins = pins.take(1)).remotePins(false).isEmpty())
        assertTrue(blank.remotePins(true).isEmpty())
    }

    @Test
    fun reorderingVisiblePinsLeavesHiddenOnesInPlace() {
        val phone = listOf("one", "two", "three").map { site.copy(id = it) }
        val pins = listOf("44", "one", "34", "two", "three").map { PinnedShortcut(it, it) }
        val saved = ShortcutList(pins, phone)
        val visible = saved.remotePins(false).map { it.index }
        assertEquals(listOf(1, 3, 4), visible)
        val moved = saved.reordered(listOf(4, 1, 3))
        assertEquals(listOf("44", "three", "34", "one", "two"), moved.pins.map { it.app })
        assertEquals(phone, moved.custom)
        assertEquals(saved, saved.reordered(visible))
    }

    @Test
    fun shortcutsPageListsEveryPinThenUnpinnedCustomShortcuts() {
        val custom =
            listOf(site.copy(id = "loose", name = "Loose"), site.copy(id = "page", name = "Page", opens = "tv"))
        val pins =
            listOf(
                PinnedShortcut("44", "YouTube"),
                PinnedShortcut("page", "Label on remote"),
                PinnedShortcut("34", "Netflix"),
                PinnedShortcut("44", "Second copy"),
            )
        val saved = ShortcutList(pins, custom)
        fun names(tvReady: Boolean) = saved.listed(saved.remotePins(tvReady).map { it.index }.toSet()).map { it.label }
        assertEquals(listOf("YouTube", "Page", "Netflix", "Loose"), names(true))
        // Without TV apps, the hidden section lists the app pins. Custom shortcuts always stay.
        assertEquals(listOf("Page", "Loose"), names(false))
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
        assertNotNull(webAddressError("http://example.org/"))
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
    fun supportsFullListsAndNewOrdersWithoutLosingPins() {
        val slots = (1..100).map { PinnedShortcut(it.toString(), "Item $it") }
        val full = ShortcutList(slots, (1..50).map { site.copy(id = "entry-$it") })
        assertNull(full.limitError())
        assertNotNull(full.copy(pins = slots + slots.first()).limitError())
        assertNotNull(full.copy(custom = full.custom + site).limitError())
        val changed = full.reordered((1..99) + 0)
        assertEquals(slots.first(), changed.pins.last())
        assertEquals(full, changed.reordered(listOf(99) + (0..98)))
        assertEquals(full, full.reordered(listOf(1, 100)))
        assertEquals(full, full.reordered(listOf(1, 1)))
        assertEquals(2, pinKeys(listOf(slots.first(), slots.first())).distinct().size)
        val saved = json()
        saveShortcuts(saved, changed, slots.map { it.app }.toSet())
        assertEquals(changed.pins, shortcuts(saved).pins)
        assertEquals(50, shortcuts(saved).custom.size)
    }
}
