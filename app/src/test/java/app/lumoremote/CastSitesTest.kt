/**
 * Exercises the suggested Cast sites on the JVM. No files or network. JUnit reports a suggestion
 * that cannot be saved and cast, or a saved shortcut that hides the wrong one.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class CastSitesTest {
    private val empty = ShortcutList(emptyList(), emptyList())
    private val archive = castSites.first { it.name == "Spelunkr" }

    @Test
    fun everySuggestionIsAnEditableHttpsDraftThatCanBePinnedAndCastAfterSaving() {
        assertEquals(castSites, empty.newCastSites())
        assertEquals(castSites.map { it.name }.distinct().size, castSites.size)
        for (site in castSites) {
            val draft = site.draft()
            assertTrue(draft.id.isEmpty())
            assertEquals(draft, draft.editorDraft())
            assertNull(draft.errors().first)
            assertTrue(draft.canCast)
            val state = json()
            saveShortcuts(state, empty.editShortcut(draft, true), emptySet())
            val stored = shortcuts(state)
            val pin = stored.remotePins(true).single().value
            assertEquals(site.name, pin.label)
            assertEquals(site.address, TvPage.from(stored, pin.app).address)
            assertTrue(launchable(emptyMap(), state).isEmpty())
            assertTrue(stored.remotePins(false).isEmpty())
            assertEquals(castSites - site, stored.newCastSites())
        }
    }

    @Test
    fun onlyACastShortcutToTheSamePageHidesItsSuggestion() {
        val saved = archive.draft().copy(id = "saved", name = "Movie room", url = "https://SPELUNKR.tv:443")
        assertEquals(castSites - archive, empty.copy(custom = listOf(saved)).newCastSites())
        for (row in listOf(
            saved.copy(opens = "phone"),
            saved.copy(opens = "tv"),
            saved.copy(url = "http://spelunkr.tv/"),
            saved.copy(url = "https://spelunkr.tv:8443/"),
            saved.copy(url = archive.address + "?show=unlisted"),
            saved.copy(url = archive.address + "#unlisted"),
            saved.copy(url = archive.address + "?token=unlisted"),
            saved.copy(url = "https://bad host"),
        )) {
            assertEquals(row.url, castSites, empty.copy(custom = listOf(row)).newCastSites())
        }
    }
}
