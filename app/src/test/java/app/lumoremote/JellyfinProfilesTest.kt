/**
 * Checks shortcut migration, server isolation, launch matching and TV session selection on the JVM.
 * Tests use in-memory storage and synthetic sessions. No Android device or network is accessed.
 */
package app.lumoremote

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

    private fun DeviceStore.addTv(host: String) = update {
        remember(it, "tv", json("host" to host, "model" to "Example", "auth" to "test", "pin" to "p"))
    }

    private fun activeAddresses(store: DeviceStore): String {
        val match = playbackProfile(store.snapshot(), "") {
            json("NAME_SPACE" to 4, "APP_ID" to "17", "MESSAGE" to player)
        }
        return Jellyfin.settings(checkNotNull(match?.profile)).addresses
    }

    @Test
    fun eachPairedTvKeepsItsOwnAliasesWhenEditingTheSameServer() {
        val store = open()
        val a = store.addTv("192.0.2.1")
        val b = store.addTv("192.0.2.2")
        val prefs = JellyfinPreferences(store)
        val form = JellyfinForm(firstApi, firstKey, "192.0.2.23, 2001:db8::5")
        val id = prefs.save(null, "Library", player, form, false)
        assertEquals(form.addresses, activeAddresses(store))
        assertEquals(b, prefs.settings(id).tvId)
        store.update { selectDevice(it, a) }
        assertEquals("", activeAddresses(store))
        assertEquals("", prefs.settings(id).connection.addresses)
        val reserved = JellyfinAddresses(store.snapshot()).otherAliases(id)
        assertTrue(numericAddress("2001:db8:0::5") in reserved)
        assertTrue(JellyfinAddresses(store.snapshot()).otherAliases("other").isEmpty())
        for (address in listOf("192.0.2.2", "192.0.2.23", "2001:db8:0::5")) {
            assertThrows(IllegalArgumentException::class.java) {
                prefs.save(id, "Library", player, JellyfinForm(firstApi, "", address), false)
            }
        }
        val edited = JellyfinForm(firstApi, "", "192.0.2.24")
        assertThrows(IllegalArgumentException::class.java) {
            prefs.save(id, "Library", player, edited, false, expectedTv = b)
        }
        prefs.save(id, "Library", player, edited, false, expectedTv = a)
        val reopened = open()
        assertEquals(edited.addresses, activeAddresses(reopened))
        reopened.update { selectDevice(it, b) }
        assertEquals(form.addresses, activeAddresses(reopened))
        reopened.update { removeDevice(it, a) }
        assertEquals(form.addresses, activeAddresses(reopened))
        assertFalse(reopened.snapshot().toString().contains(edited.addresses))
    }

    @Test
    fun legacyAliasIsInactiveWithTwoTvsAndCannotTransferWhenOneIsRemoved() {
        val store = open()
        val a = store.addTv("192.0.2.1")
        val old = "192.0.2.3"
        store.update {
            val connection = json("key" to firstKey, "url" to firstApi, "addresses" to JSONArray().put(old))
            val row = CustomShortcut("server", "Library", player, "tv").toJson()
            it.put("custom_apps", JSONArray().put(row.put("jellyfin", connection)))
        }
        assertEquals(old, activeAddresses(store))
        store.addTv("192.0.2.2")
        assertEquals("", activeAddresses(store))
        store.update { removeDevice(it, a) }
        assertEquals("", activeAddresses(store))
    }

    @Test
    fun disconnectRemovesCredentialsAndPinsDespiteUnrelatedDamagedEntries() {
        val store = open()
        store.addTv("192.0.2.1")
        val prefs = JellyfinPreferences(store)
        val id = prefs.save(null, "Library", player, JellyfinForm(firstApi, firstKey, ""), true)
        store.update {
            it.put("home_app", id)
            it.rows("devices").single().put("last_jellyfin", id)
            it.getJSONArray("custom_apps").put(CustomShortcut("old", "Old", "https://", "phone").toJson())
            it.rows("devices").single().getJSONArray("shortcuts").put(PinnedShortcut("old", "").toJson())
        }
        prefs.disconnect(id)
        val state = open().snapshot()
        assertFalse(state.toString().contains(firstKey))
        assertFalse(state.rows("devices").single().has("last_jellyfin"))
        assertEquals("", state.string("home_app"))
        assertEquals("old", customApps(state).single().id)
        assertEquals("old", shortcuts(state).pins.last().app)
        assertTrue(shortcuts(state).pins.none { it.app == id })
    }

    @Test
    fun catalogListsOneJellyfinInStreamingEvenOffline() {
        val duplicate = ListedApp("17", "JELLYFIN", R.string.category_other)
        val other = ListedApp("44", "Another app", R.string.category_streaming_services)
        assertEquals(listOf(jellyfinListing), tvAppDirectory(emptyList()))
        assertEquals(listOf(other, jellyfinListing), tvAppDirectory(listOf(duplicate, other)))
        assertEquals(R.string.category_streaming_services, jellyfinListing.category)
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
        assertNull(playbackProfile(state, second) { error("No TV lookup expected") }?.profile)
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
            playbackProfile(result, "") {
                    json("NAME_SPACE" to 4, "APP_ID" to "17", "MESSAGE" to player)
                }!!.profile!!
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
        assertNull(playbackProfile(store.snapshot(), first) { json("APP_ID" to "1") })
        val nested = "https://screen.example/web/second/index.html"
        val second = prefs.save(null, "Two", nested, JellyfinForm(secondApi, secondKey, ""), false)
        fun active(url: String, last: String = "", app: String = "17") =
            playbackProfile(store.snapshot(), last) {
                    json("NAME_SPACE" to 4, "APP_ID" to app, "MESSAGE" to url)
                }
                ?.profile?.string("id")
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
    fun legacyHttpStaysEditableWithoutTestingOrReusingTheKeyAtAnotherAddress() {
        val store = open()
        val prefs = JellyfinPreferences(store)
        val server = prefs.save(null, "Library", player, JellyfinForm(firstApi, firstKey, ""), true)
        val old = "http://media.local:8096"
        store.update { state ->
            state.rows("custom_apps").single().getJSONObject("jellyfin").put("url", old)
        }
        assertEquals(old, prefs.settings(server).connection.url)
        assertThrows(IllegalArgumentException::class.java) { prefs.test(server, JellyfinForm(old, "", "")) }
        assertThrows(IllegalArgumentException::class.java) {
            prefs.save(server, "Library", player, JellyfinForm(old, firstKey, ""), false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            prefs.save(server, "Library", player, JellyfinForm(firstApi, "", ""), false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            prefs.save(server, "Library", old, JellyfinForm(firstApi, secondKey, ""), false)
        }
        assertEquals(old, prefs.settings(server).connection.url)
        prefs.save(server, "Library", player, JellyfinForm(firstApi, secondKey, ""), false)
        assertEquals(firstApi, prefs.settings(server).connection.url)
        prefs.disconnect(server)
        assertTrue(customApps(store.snapshot()).isEmpty())
    }

    @Test
    fun serverValidationRejectsDuplicateNamesAndKeepsSecretsOutOfMessages() {
        val prefs = JellyfinPreferences(open())
        prefs.save(null, "Living room", player, JellyfinForm(firstApi, firstKey, ""), true)
        assertThrows(IllegalArgumentException::class.java) {
            prefs.save(
                null,
                "  Living  Room ",
                player,
                JellyfinForm(secondApi, secondKey, ""),
                false,
            )
        }
        assertNotNull(jellyfinNameError(" Living room ", listOf("Living room")))
        assertEquals("https://screen.example", playerOrigin(player))
        assertNull(playerOrigin("https://user@screen.example"))
        assertNull(apiAddressError(firstApi))
        for (invalid in
            listOf(
                "a".repeat(510),
                "$firstApi?key=test",
                "$firstApi#fragment",
                "$firstApi?api_key=$firstKey",
            )) {
            val problem = apiAddressError(invalid)
            assertNotNull(problem)
            assertFalse(problem!!.arguments.any { firstKey in it.toString() })
        }
        assertNull(JellyfinForm(firstApi, "", "").errors(firstApi).first)
        assertNotNull(JellyfinForm(firstApi, "", "").errors(secondApi).key)
        assertNull(JellyfinForm(firstApi, firstKey, "192.0.2.1, fd00::1").errors("").first)
        val aliases = (1..17).joinToString { "192.0.2.$it" }
        for (invalid in
            listOf("a".repeat(1025), aliases, "t.v", "192.0.2.256", "abcd::1::4", "1.2.3")) {
            assertNotNull(JellyfinForm(firstApi, firstKey, invalid).errors("").addresses)
        }
        assertEquals(
            listOf("192.0.2.2", "fd00::1"),
            parseTvAddresses("192.0.2.2,fd00::1, 192.0.2.2"),
        )
    }

    @Test
    fun tvAddressTakesPriorityAndAmbiguousPlaybackNeverSelectsAnArbitrarySession() {
        fun session(endpoint: String) =
            json("NowPlayingItem" to json("Name" to "Movie"), "RemoteEndPoint" to endpoint)
        val other = session("192.0.2.1:101")
        val tv = session("[2001:db8::1]:103")
        fun select(rows: List<JSONObject>, host: String): JSONObject? {
            val device = PairedDevice("tv", "tv", "", Endpoint(host, 7345))
            val target = JellyfinTarget(device, listOf(device))
            return target.selectSession(rows) { it == target.host }
        }
        assertSame(tv, select(listOf(other, tv), "2001:db8::1"))
        assertNull(select(listOf(other, tv), "unknown"))
        assertNull(select(listOf(other), "unknown"))
        assertSame(other, select(listOf(other, tv), "192.0.2.1"))
        assertNull(select(listOf(tv, tv.copyJson()), "2001:db8::1"))
    }
}
