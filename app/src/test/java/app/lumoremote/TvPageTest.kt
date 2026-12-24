/**
 * Exercises TV-page routing, website boundaries, saved shortcuts and remote key mapping on the JVM.
 * Tests use only in-memory records and no network. JUnit reports an unsafe or misrouted selection.
 */
package app.lumoremote

import android.view.KeyEvent
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class TvPageTest {
    private val link = CustomShortcut("examples", "Library", "https://media.example/web/", "cast")
    private val pin = PinnedShortcut(link.id, "My library")

    private fun list(vararg sites: CustomShortcut) = ShortcutList(listOf(pin), sites.toList())

    @Test
    fun castPinsRoundTripWithoutBecomingSmartCastOrPhoneBrowserLaunches() {
        val state =
            json(
                "home_app" to link.id,
                "custom_apps" to JSONArray().put(link.copy(opens = "tv").toJson()),
            )
        val edited = list(link)
        assertNull(link.errors().first)
        saveShortcuts(state, edited, emptySet())
        val stored = shortcuts(state.copyJson())
        assertEquals(edited, stored)
        assertEquals("", state.string("home_app"))
        assertTrue(launchable(emptyMap(), state).isEmpty())
        assertNull(stored.phoneUrl(link.id))
        assertTrue(stored.remotePins(false).isEmpty())
        assertEquals(listOf(pin), stored.remotePins(true).map { it.value })
        assertEquals(guidance(R.string.cast_name, pin.label), stored.openLabel(pin.app, pin.label))
        assertEquals(link.url, TvPage.from(stored, link.id).address)
    }

    @Test
    fun jellyfinOpensDirectlyOnTheTvAndKeepsItsPinAndHomeChoice() {
        val site = link.copy(opens = "tv")
        val row =
            site.toJson().put("jellyfin", json("url" to "https://api.example", "key" to "private"))
        val state =
            json(
                "home_app" to site.id,
                "custom_apps" to JSONArray().put(row),
                "shortcuts" to JSONArray().put(pin.toJson()),
            )
        val before = state.toString()
        val saved = shortcuts(state)
        assertTrue(saved.custom.single().jellyfin)
        assertFalse(saved.custom.single().canCast)
        assertThrows(IllegalArgumentException::class.java) { TvPage.from(saved, site.id) }
        assertEquals(listOf(pin), saved.remotePins(true).map { it.value })
        assertEquals(guidance(R.string.launch_on_tv, pin.label), saved.openLabel(pin.app, pin.label))
        assertEquals(site.url, launchable(emptyMap(), state)[site.id]?.payload?.message)
        assertEquals(before, state.toString())
    }

    @Test
    fun changingACastShortcutBackToATvPageRejectsOldCastRequests() {
        val saved = list(link)
        assertEquals("media.example", TvPage.from(saved, link.id).site)
        val edited = saved.editShortcut(link.copy(opens = "tv"), false)
        assertFalse(edited.custom.single().canCast)
        assertThrows(IllegalArgumentException::class.java) { TvPage.from(edited, link.id) }
        assertEquals(listOf(pin), edited.remotePins(true).map { it.value })
        assertEquals(guidance(R.string.launch_on_tv, pin.label), edited.openLabel(pin.app, pin.label))
        val state = json()
        saveShortcuts(state, edited, emptySet())
        assertEquals(link.url, launchable(emptyMap(), state)[link.id]?.payload?.message)
    }

    @Test
    fun pageNeedsAnExplicitUnambiguousEligibleShortcut() {
        for (site in
            listOf(
                link.copy(url = "http://media.example/"),
                link.copy(url = "https://example.org/?token=value"),
                link.copy(url = "https://private@media.example"),
                link.copy(url = "intent://app"),
                link.copy(url = "https://bad host"),
                link.copy(url = ""),
            )) {
            assertNotNull(site.errors().address)
            assertFalse(site.canCast)
            assertTrue(list(site).remotePins(true).isEmpty())
            assertThrows(IllegalArgumentException::class.java) { TvPage.from(list(site), site.id) }
            assertThrows(IllegalArgumentException::class.java) {
                saveShortcuts(json(), list(site), emptySet())
            }
        }
        for (sites in
            listOf(
                list(),
                list(link, link),
                list(link.copy(opens = "phone")),
                list(link.copy(opens = "other")),
            )) {
            assertThrows(IllegalArgumentException::class.java) { TvPage.from(sites, link.id) }
        }
        assertThrows(IllegalArgumentException::class.java) { TvPage.from(list(link), link.url) }
        assertNotNull(link.copy(opens = "tv", url = "http://example.org").errors().address)
    }

    @Test
    fun explicitDefaultPortIsTheSamePlayerOriginButOtherPortsAndHostsAreNot() {
        fun origin(url: String) = TvPage.from(list(link.copy(url = url)), link.id).webOrigin
        val ordinary = origin("https://spelunkr.tv/")
        assertEquals(ordinary, origin("https://SPELUNKR.tv:443/player"))
        assertNotEquals(ordinary, origin("https://spelunkr.tv:8443/"))
        assertNotEquals(ordinary, origin("https://other.spelunkr.tv/"))
    }

    @Test
    fun documentNavigationStaysOnTheSavedSecureOrigin() {
        val page = TvPage.from(list(link), link.id)
        assertEquals("https://media.example", page.webOrigin)
        for (url in
            listOf(
                link.url,
                "https://MEDIA.example:443/watch?q=a%20b#item",
                "https://media.example/#/login",
            )) assertTrue(url, page.allowsNavigation(url))
        for (url in
            listOf(
                "http://media.example/",
                "https://media.example:80/",
                "https://media.example:/",
                "https://media.example:8443/",
                "https://media.example.other.example/",
                "https://other.example@media.example/",
                "https://media.example@other.example/",
                "https://media.example\\@other.example",
                "//media.example/",
                "https://",
                "about:blank",
                "data:text/html,example",
                "file:///private/file",
                "javascript:alert(1)",
                "content://media.example",
            )) assertFalse(url, page.allowsNavigation(url))
        val local = TvPage.from(list(link.copy(url = "https://[fd00::1]:8443/")), link.id)
        assertEquals("https://[fd00::1]:8443", local.webOrigin)
        assertTrue(local.allowsNavigation("https://[fd00::1]:8443/view"))
        assertFalse(local.allowsNavigation("https://[fd00::1]/view"))
        val port = TvPage.from(list(link.copy(url = "https://MEDIA.example:444/a?b=c#part")), link.id)
        assertEquals("https://media.example:444", port.webOrigin)
        assertTrue(port.allowsNavigation(port.webOrigin))
        assertFalse(port.allowsNavigation(page.webOrigin))
    }

    @Test
    fun localActionsDispatchOnceAndNeverSendTheWebsiteToACatalogApp() {
        val browser = mutableListOf<String>()
        val cast = mutableListOf<String>()
        val actions = WebsiteActions({ browser.add(it) }, { cast.add(it) })
        assertTrue(actions.open(list(link), link.id))
        assertFalse(actions.open(list(link), "catalog"))
        assertTrue(actions.open(list(link.copy(url = "http://media.example")), link.id))
        assertFalse(actions.open(list(link.copy(opens = "tv")), link.id))
        assertTrue(actions.open(list(link.copy(opens = "phone")), link.id))
        assertTrue(actions.open(list(link.copy(opens = "phone", url = "file:///private")), link.id))
        assertEquals(listOf(link.url), browser)
        assertEquals(listOf(link.id), cast)
    }

    @Test
    fun navigationKeysUseBrowserCodesAndVolumeStaysOnTheRemote() {
        assertEquals(KeyEvent.KEYCODE_DPAD_UP, tvPageKey("up"))
        assertEquals(KeyEvent.KEYCODE_DPAD_LEFT, tvPageKey("left"))
        assertEquals(KeyEvent.KEYCODE_DPAD_RIGHT, tvPageKey("right"))
        assertEquals(KeyEvent.KEYCODE_DPAD_DOWN, tvPageKey("down"))
        assertEquals(KeyEvent.KEYCODE_ENTER, tvPageKey("ok"))
        assertEquals(KeyEvent.KEYCODE_TAB, tvPageKey("tab"))
        assertEquals(KeyEvent.KEYCODE_TAB, tvPageKey("shift-tab"))
        assertEquals(KeyEvent.KEYCODE_ESCAPE, tvPageKey("back"))
        for (other in listOf("volume-up", "mute", "power-off", "home", "unknown")) assertNull(
            tvPageKey(other)
        )
    }
}
