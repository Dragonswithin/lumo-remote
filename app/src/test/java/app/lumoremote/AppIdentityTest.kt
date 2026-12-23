/**
 * Checks native and browser app recognition against a synchronous simulated TV on the JVM.
 * Only synthetic pages and in-memory launch hints are used. An extra poll or wrong identity fails.
 */
package app.lumoremote

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class AppIdentityTest {
    private val peer = Endpoint("screen", 7345, "fixture")
    private val first = "https://media.example/player"
    private val regular = "https://media.example/info"

    private fun site(id: String, url: String) = CustomShortcut(id, id, url, "tv").toJson()
    private fun server(id: String, url: String) =
        site(id, url).put("jellyfin", json("url" to "https://api.example/$id", "key" to "private"))

    private fun page(url: String) = AppPayload(4, "17", url).toWire()

    @Test
    fun exactOrdinaryPageWinsOverServerAndUnknownRootPagesNeverImplyPlayback() {
        val state = json("custom_apps" to JSONArray(listOf(server("movies", first), site("info", regular))))
        val apps = launchable(emptyMap(), state)
        assertEquals("info", identifyApp(page(regular), apps))
        for (other in listOf(regular, "$regular#about", "https://media.example/today")) {
            assertNull(playbackProfile(state, "movies") { page(other) }?.profile)
        }
        assertEquals("movies", playbackProfile(state, "") { page("$first#play") }?.profile?.string("id"))
    }

    @Test
    fun anInferredSiblingNeedsAConfirmedLaunchAndAnOrdinaryShortcutAlwaysWins() {
        val helper = "https://media.example/web/player.html"
        val sibling = "https://media.example/web/details.html"
        val ordinary = "https://MEDIA.example:443/web/ordinary.html"
        val state = json("custom_apps" to JSONArray(listOf(server("movies", helper), site("site", ordinary))))
        fun profile(pageUrl: String, hint: String) =
            playbackProfile(state, hint) { page(pageUrl) }?.profile?.string("id")
        assertNull(profile(sibling, ""))
        assertEquals("movies", profile(sibling, "movies"))
        assertNull(profile("https://media.example/web/ordinary.html#news", "movies"))
        assertNull(profile("https://media.example/web/../elsewhere.html", "movies"))
        assertNull(profile("https://media.example:8443/web/player.html", "movies"))
        assertEquals("movies", profile("https://MEDIA.example:443/web/player.html#playing", ""))
    }

    @Test
    fun hintsExpireAfterLeavingThePageOrChangingTheServer() {
        val rows = listOf(server("one", first), server("two", first), site("info", regular))
        val state = json("custom_apps" to JSONArray(rows))
        val hints = PlayerHints()
        fun current(url: String) = hints.resolve(peer, state) { page(url) }?.profile?.string("id")
        assertNull(current(first))
        hints.launched(peer, state, "one", first)
        assertEquals("one", current(first))
        assertNull(current(regular))
        assertNull(current(first))
        hints.launched(peer, state, "two", first)
        assertEquals("two", current(first))
        rows[1].getJSONObject("jellyfin").put("url", "https://another.example")
        assertNull(current(first))
        hints.launched(peer, state, "two", first)
        assertNull(hints.resolve(peer.copy(pin = "changed"), state) { page(first) }?.profile)
    }

    @Test
    fun incompleteRepliesPreserveTheChosenServerButAnUnconfirmedSharedPageIsAmbiguous() {
        val state = json("custom_apps" to JSONArray(listOf(server("one", first), server("two", first))))
        val hints = PlayerHints()
        fun current() = checkNotNull(hints.resolve(peer, state) { page(first) })
        assertTrue(current().ambiguous)
        hints.launched(peer, state, "two", first)
        for (incomplete in listOf(json(), json("APP_ID" to "17"), page(""))) {
            assertNull(hints.resolve(peer, state) { incomplete })
            assertEquals("two", current().profile?.string("id"))
        }
        val other = hints.resolve(peer, state) { AppPayload(2, "other", null).toWire() }
        assertFalse(checkNotNull(other).ambiguous)
        assertNull(other.profile)
        assertTrue(current().ambiguous)
        assertNull(current().profile)
    }

    @Test
    fun bothNativeNamespaceVariantsConfirmInOnePoll() {
        for ((sent, seen) in listOf(2 to 4, 4 to 2)) {
            val payload = AppPayload(sent, "sample", null)
            val apps = mapOf("123" to CatalogApp("Sample", payload))
            val actual = payload.toWire().put("NAME_SPACE", seen)
            var polls = 0
            val device = Device({ _, _, path, _ ->
                val data = when (path) {
                    "/app/current" -> {
                        polls++
                        json("ITEM" to json("VALUE" to actual))
                    }
                    INPUT + "s" -> {
                        val input = json("CNAME" to "cast", "NAME" to "SmartCast", "SELECTED" to true)
                        json("ITEMS" to JSONArray().put(json("VALUE" to JSONArray().put(input))))
                    }
                    "/app/launch" -> json()
                    else -> error("Unexpected request")
                }
                DeviceReply(data, "fixture")
            }, peer)
            assertTrue(device.launch("123", apps))
            assertEquals(1, polls)
            assertEquals("123", identifyApp(actual, apps))
            assertFalse(payload.matches(actual.put("APP_ID", "different")))
        }
    }

    @Test
    fun browserIsNeverEquivalentToNativeAndOnlyConfirmsAnExactPage() {
        val browser = AppPayload(4, "17", first)
        val native = AppPayload(2, "17", first)
        assertFalse(native.matches(page(first)))
        assertFalse(browser.matches(native.toWire()))
        assertFalse(browser.matches(page(regular)))
        assertTrue(browser.matches(page(first)))
    }
}
