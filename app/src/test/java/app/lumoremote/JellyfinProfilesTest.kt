/**
 * Checks shortcut migration, server isolation, launch matching and TV session selection on the JVM.
 * Tests use in-memory storage and synthetic sessions. No Android device or network is accessed.
 */
package app.lumoremote

import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class JellyfinProfilesTest {
    private val file = MemoryFile()
    private val firstKey = "a".repeat(32)
    private val secondKey = "b".repeat(32)
    private val firstApi = "https://api.example/one"
    private val secondApi = "https://api.example/two"
    private val player = "https://screen.example/web/helper.html"

    private fun open(legacyHome: Boolean = false) =
        DeviceStore(file, { "fixture" }, { null }, {}, { legacyHome })

    @Test
    fun catalogListsOneJellyfinInStreamingEvenOffline() {
        val duplicate = ListedApp("17", "JELLYFIN", "Other")
        val other = ListedApp("44", "Another app", "Streaming services")
        assertEquals(listOf(jellyfinListing), tvAppDirectory(emptyList()))
        assertEquals(listOf(other, jellyfinListing), tvAppDirectory(listOf(duplicate, other)))
        assertEquals("Streaming services", jellyfinListing.category)
    }

    @Test
    fun serverEditsPinsAndRemovalAreIsolatedAndSurviveRestart() {
        val store = open()
        val prefs = JellyfinPreferences(store)
        assertFalse(prefs.settings(null).connection.enabled)
        val first = prefs.save(null, "First", player, JellyfinForm(firstApi, firstKey, ""), true)
        val second =
            prefs.save(null, "Second", player, JellyfinForm(secondApi, secondKey, ""), true)
        assertNotEquals(first, second)
        prefs.save(first, "Renamed", player, JellyfinForm("$firstApi/", "", ""), false)
        assertEquals(
            JellyfinProfile("Renamed", player, JellyfinSettings(firstApi, true, "")),
            prefs.settings(first),
        )
        assertThrows(IllegalArgumentException::class.java) {
            prefs.save(first, "New", player, JellyfinForm(secondApi, "", ""), false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            prefs.save(
                first,
                "New",
                "$player?api_key=$firstKey",
                JellyfinForm(firstApi, "", ""),
                false,
            )
        }
        store.update { state ->
            state.put("home_app", second)
            val shortcuts = shortcuts(state)
            assertTrue(shortcuts.custom.all { it.jellyfin })
            assertEquals("Renamed", shortcuts.pins.single { it.app == first }.label)
            // Editing ordinary pinned buttons keeps private server data outside presentation
            // models.
            saveShortcuts(state, shortcuts.copy(pins = shortcuts.pins.reversed()), emptySet())
            for (row in customApps(state)) assertFalse(row.toJson().has("jellyfin"))
        }
        val reopened = open()
        fun config(id: String) =
            reopened
                .snapshot()
                .rows("custom_apps")
                .first { it.string("id") == id }
                .getJSONObject("jellyfin")
        assertEquals(firstKey, config(first).string("key"))
        val afterRestart = JellyfinPreferences(reopened)
        afterRestart.save(
            first,
            "Renamed",
            player,
            JellyfinForm(secondApi, "c".repeat(32), ""),
            false,
        )
        assertEquals("c".repeat(32), config(first).string("key"))
        afterRestart.disconnect(first)
        assertEquals(secondKey, config(second).string("key"))
        assertEquals(second, reopened.snapshot().string("home_app"))
        afterRestart.disconnect(second)
        val state = reopened.snapshot()
        assertTrue(customApps(state).isEmpty())
        assertTrue(shortcuts(state).pins.none { it.app == first || it.app == second })
        assertEquals("", state.string("home_app"))
        assertNull(playbackProfile(state, second) { error("No TV lookup expected") })
    }

    @Test
    fun migrationKeepsOldPlayerPinAndHomeWithTheOriginalId() {
        val state =
            json(
                "devices" to JSONArray(),
                "custom_apps" to
                    JSONArray().put(CustomShortcut("old", "Jellyfin", player, "tv").toJson()),
                "shortcuts" to JSONArray().put(PinnedShortcut("old", "Watch").toJson()),
            )
        Jellyfin.settingsUpdate(JellyfinForm(firstApi, firstKey, ""))(state)
        file.replace(state.toString().toByteArray())
        val result = open(true).snapshot()
        assertEquals("old", result.string("home_app"))
        assertEquals("old", customApps(result).single().id)
        assertEquals("Watch", shortcuts(result).pins.single().label)
        assertFalse(result.has("jellyfin"))
        assertEquals(
            firstKey,
            playbackProfile(result, "") { error("No lookup expected") }!!
                .getJSONObject("jellyfin")
                .string("key"),
        )
        assertEquals(listOf("old"), customApps(open().snapshot()).map { it.id })
    }

    @Test
    fun upgradeWithoutMatchingShortcutKeepsConnectionUntilUserSuppliesPlayer() {
        val state = json("devices" to JSONArray())
        Jellyfin.settingsUpdate(JellyfinForm(firstApi, firstKey, ""))(state)
        file.replace(state.toString().toByteArray())
        val store = open()
        val prefs = JellyfinPreferences(store)
        assertTrue(prefs.settings(null).connection.enabled)
        val id = prefs.save(null, "Existing server", player, JellyfinForm(firstApi, "", ""), false)
        assertFalse(store.snapshot().has("pending_jellyfin"))
        assertEquals(
            firstKey,
            store.snapshot().rows("custom_apps").single().getJSONObject("jellyfin").string("key"),
        )
        assertEquals(id, customApps(store.snapshot()).single().id)
        assertFalse(prefs.settings(null).connection.enabled)
    }

    @Test
    fun multipleServersMatchTheLaunchedPageOrItsMostSpecificDirectory() {
        val store = open()
        val prefs = JellyfinPreferences(store)
        val first = prefs.save(null, "One", player, JellyfinForm(firstApi, firstKey, ""), false)
        val nested = "https://screen.example/web/second/index.html"
        val second = prefs.save(null, "Two", nested, JellyfinForm(secondApi, secondKey, ""), false)
        fun active(url: String, last: String = "", app: String = "17") =
            playbackProfile(store.snapshot(), last) {
                    json("NAME_SPACE" to 4, "APP_ID" to app, "MESSAGE" to url)
                }
                ?.string("id")
        assertEquals(first, active(player, second))
        assertEquals(second, active("https://screen.example/web/second/#/details", first))
        assertNull(active("https://screen.example.other/web/second/index.html", second))
        assertNull(active(player, first, "1"))
        prefs.save(second, "Two", player, JellyfinForm(secondApi, "", ""), false)
        assertNull(active(player))
        assertEquals(second, active(player, second))
        assertNull(active("https://different.example/", second))
    }

    @Test
    fun tvAddressTakesPriorityAndAmbiguousPlaybackNeverSelectsAnArbitrarySession() {
        val agent = "SmartCast"
        fun session(endpoint: String, client: String = agent) =
            json(
                "NowPlayingItem" to json("Name" to "Movie"),
                "RemoteEndPoint" to endpoint,
                "DeviceId" to Base64.getEncoder().encodeToString("$client|id".toByteArray()),
            )
        val other = session("192.0.2.1:101")
        val tv = session("[2001:db8::1]:103")
        fun select(rows: List<JSONObject>, host: String) =
            Jellyfin.selectSession(rows, agent) { it == host }
        assertSame(tv, select(listOf(other, tv), "2001:db8::1"))
        assertNull(select(listOf(other, tv), "unknown"))
        assertSame(other, select(listOf(other, session("proxy", "desktop")), "unknown"))
        assertNull(select(listOf(tv, tv.copyJson()), "2001:db8::1"))
    }
}
