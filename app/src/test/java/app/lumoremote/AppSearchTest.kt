/**
 * Exercises offline app search, Cast suggestions and pin labels on the JVM. No files or network.
 * JUnit reports a missing result, unsafe match or suggestion that cannot be saved and cast.
 */
package app.lumoremote

import org.junit.Assert.*
import org.junit.Test

class AppSearchTest {
    private val empty = ShortcutList(emptyList(), emptyList())
    private val plex = ListedApp("100", "Plex", R.string.category_free_movies_and_tv)
    private val archive = castSites.first { it.name == "Spelunkr" }

    @Test
    fun everySuggestionIsAnEditableHttpsDraftThatCanBePinnedAndCastAfterSaving() {
        assertEquals(castSites, AppSearch(emptyList(), empty).results("").suggestions)
        assertEquals(castSites.map { it.name }.distinct().size, castSites.size)
        for (site in castSites) {
            val draft = site.draft()
            assertTrue(draft.id.isEmpty())
            assertEquals(draft, draft.editorDraft())
            assertNull(draft.errors().first)
            assertTrue(draft.canCast)
            val edited = empty.editShortcut(draft, true)
            val state = json()
            saveShortcuts(state, edited, emptySet())
            val stored = shortcuts(state)
            val pin = stored.remotePins(true).single()
            assertEquals(site.name, pin.label)
            assertEquals(site.address, TvPage.from(stored, pin.app).address)
            assertTrue(launchable(emptyMap(), state).isEmpty())
            assertTrue(stored.remotePins(false).isEmpty())
            assertFalse(site in AppSearch(emptyList(), stored).results(site.name).suggestions)
        }
        assertTrue(empty.custom.isEmpty())
        assertTrue(empty.pins.isEmpty())
    }

    @Test
    fun queryMatchesCatalogAndCastOptionsWithOrWithoutADownload() {
        val index = AppSearch(listOf(plex), empty)
        assertEquals(listOf(jellyfinListing, plex), index.results(" ").tv)
        val found = index.results("PLEx")
        assertEquals(listOf(plex), found.tv)
        assertEquals("Plex Live TV", found.suggestions.single().name)
        assertEquals(castSites, index.results("chromecast").suggestions)
        assertEquals("WebGL Aquarium", index.results(" FISH  \tcast ").suggestions.single().name)
        assertEquals(archive, index.results("archive spelunkr.tv").suggestions.single())
        val offline = AppSearch(emptyList(), empty)
        assertEquals(listOf(jellyfinListing), offline.results("jellyfin").tv)
        assertEquals(castSites, offline.results("cast").suggestions)
        assertEquals(AppMatches(emptyList(), emptyList(), emptyList(), false), index.results("absent"))
    }

    @Test
    fun singleJellyfinServerAppearsOnlyOnceWithoutHidingSetupOrTheMultiServerChooser() {
        val row = CustomShortcut("one", "Jellyfin", "https://media.example/", "tv", jellyfin = true)
        val single = AppSearch(emptyList(), empty.copy(custom = listOf(row)))
        assertEquals(listOf(row), single.results("jellyfin").saved)
        assertTrue(single.results("jellyfin").tv.isEmpty())
        assertEquals(listOf(jellyfinListing), single.results("").tv)
        val two = AppSearch(emptyList(), empty.copy(custom = listOf(row, row.copy(id = "two", name = "Films"))))
        assertEquals(listOf(jellyfinListing), two.results("jellyfin").tv)
        assertEquals(listOf(row), two.results("jellyfin").saved)
        assertEquals(listOf(jellyfinListing), AppSearch(emptyList(), empty).results("jellyfin").tv)
    }

    @Test
    fun renamedCastShortcutReplacesOnlyItsMatchingSuggestionAndKeepsItsSearchTerms() {
        val cast = archive.draft().copy(id = "saved", name = "Movie room", url = "https://SPELUNKR.tv:443")
        val phone = cast.copy(id = "mobile", opens = "phone")
        val tv = cast.copy(id = "direct", opens = "tv")
        val pins = listOf(PinnedShortcut("saved", "My pin"), PinnedShortcut(plex.id, "Cinema"))
        val index = AppSearch(listOf(plex), ShortcutList(pins, listOf(phone, tv, cast)))
        assertEquals(listOf(cast), index.results("").saved)
        assertEquals(castSites - archive, index.results("").suggestions)
        for (query in listOf("chromecast archive", "Spelunkr", "Movie room my pin")) {
            val found = index.results(query)
            assertTrue(cast in found.saved)
            assertFalse(archive in found.suggestions)
        }
        assertEquals(listOf(phone), index.results("browser movie").saved)
        assertEquals(listOf(plex), index.results("cinema").tv)
        assertEquals(listOf(phone, tv, cast), index.results("movie room").saved)
    }

    @Test
    fun differentDestinationsAndBrokenLinksCannotHideASiteOrExposePrivateQueryTerms() {
        val draft = archive.draft().copy(id = "one", name = "Saved")
        for (row in listOf(
            draft.copy(opens = "phone"),
            draft.copy(opens = "tv"),
            draft.copy(url = "http://spelunkr.tv/"),
            draft.copy(url = "https://spelunkr.tv:8443/"),
            draft.copy(url = archive.address + "?show=unlisted"),
            draft.copy(url = archive.address + "#unlisted"),
            draft.copy(url = archive.address + "unlisted"),
            draft.copy(url = archive.address + "?token=unlisted"),
            draft.copy(url = "https://bad host"),
        )) {
            val index = AppSearch(emptyList(), empty.copy(custom = listOf(row)))
            assertTrue(archive in index.results("").suggestions)
            assertTrue(index.results("unlisted").saved.isEmpty())
        }
    }
}
