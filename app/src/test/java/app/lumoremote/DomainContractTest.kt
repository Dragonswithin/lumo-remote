/**
 * Checks menu, volume, shortcut, catalog and Jellyfin contracts synchronously on the JVM. In-memory
 * requests and state isolate test failures from physical devices and saved data.
 */
package app.lumoremote

import java.io.ByteArrayInputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DomainContractTest {
    @Test
    fun catalogPayloadRetainsAnExplicitNullMessageAcrossCacheWrites() {
        val raw = json("NAME_SPACE" to 2, "APP_ID" to "sample")
        assertNull(AppPayload.fromCatalog(raw))
        assertNull(AppPayload.fromCatalog(raw.put("MESSAGE", 9)))
        val payload = requireNotNull(AppPayload.fromCatalog(raw.put("MESSAGE", JSONObject.NULL)))
        val entry = CatalogApp("Example app", payload)
        val cached = entry.toCache()
        assertTrue(cached.getJSONObject("payload").has("MESSAGE"))
        assertEquals(entry, CatalogApp.fromCache(JSONObject(cached.toString())))
    }

    @Test
    fun advertisedRangesRequireBoundsAndStepAlignment() {
        val leaf = json("MINIMUM" to -10, "MAXIMUM" to 10, "INCREMENT" to 2)
        assertEquals(-10, settingValue("-10", leaf))
        assertEquals(10, settingValue("10", leaf))
        for (bad in listOf("-12", "12", "1")) {
            assertThrows(IllegalArgumentException::class.java) { settingValue(bad, leaf) }
        }
        assertThrows(IllegalStateException::class.java) { settingValue("2.5", leaf) }
        assertThrows(IllegalArgumentException::class.java) {
            settingValue("0", leaf.put("INCREMENT", 0))
        }
    }

    @Test
    fun choicesReturnTheSpellingTheFirmwareAdvertised() {
        val leaf = json("ELEMENTS" to JSONArray(listOf("Off", "Game")))
        assertEquals("Game", settingValue("game", leaf))
        assertThrows(IllegalStateException::class.java) { settingValue("Movie", leaf) }
        assertTrue(writable(json("ENABLED" to true)))
        assertFalse(writable(json("ENABLED" to "FALSE")))
        assertFalse(writable(json("READONLY" to "true")))
    }

    @Test
    fun linkedVolumeUsesClampedBarScaleAndSavedShare() {
        assertEquals(0, volumeTarget(-4, 100))
        assertEquals(0, volumeTarget(35, 0))
        assertEquals(50, volumeTarget(35, 50))
        assertEquals(100, volumeTarget(400, 100))
        assertEquals(14, volumeTarget(10, 50))
    }

    @Test
    fun shortcutsRejectUnknownIdsAndMalformedEditsAtomically() {
        val original = json("shortcuts" to JSONArray(), "custom_apps" to JSONArray())
        val good =
            json(
                "id" to "local",
                "name" to "Example",
                "url" to "https://example.org/",
                "opens" to "tv",
            )
        val pinned = json("type" to "app", "app" to "local", "label" to "Example")
        fun save(shortcut: JSONObject, pin: JSONObject) =
            saveShortcuts(
                original,
                ShortcutList(
                    listOf(PinnedShortcut(pin.string("app"), pin.string("label"))),
                    listOf(
                        CustomShortcut(
                            shortcut.string("id"),
                            shortcut.string("name"),
                            shortcut.string("url"),
                            shortcut.string("opens"),
                        )
                    ),
                ),
                emptySet(),
            )
        for (bad in
            listOf(
                good.copyJson().put("opens", "desktop"),
                good.copyJson().put("url", "file:///test"),
                good.copyJson().put("name", "x".repeat(31)),
            )) {
            assertThrows(IllegalArgumentException::class.java) { save(bad, pinned) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            save(good, pinned.copyJson().put("app", "missing"))
        }
        assertEquals(0, original.getJSONArray("custom_apps").length())
        assertEquals(0, original.getJSONArray("shortcuts").length())
        assertEquals("local", save(good, pinned).pins.single().app)
    }

    @Test
    fun boundedDownloadsAcceptExactLimitAndRejectOneExtraByte() {
        val bytes = ByteArray(16_385) { (it % 251).toByte() }
        assertArrayEquals(bytes, ByteArrayInputStream(bytes).limited(bytes.size))
        assertThrows(IllegalArgumentException::class.java) {
            ByteArrayInputStream(bytes).limited(bytes.size - 1)
        }
        assertEquals(0, ByteArrayInputStream(byteArrayOf()).limited(0).size)
    }

    @Test
    fun migrationRecognizesAnUnambiguousLegacyJellyfinShortcut() {
        fun shortcut(id: String, name: String = "Jellyfin", opens: String = "tv") =
            CustomShortcut(id, name, "", opens)
        assertNull(legacyJellyfinShortcut(emptyList()))
        assertNull(legacyJellyfinShortcut(listOf(shortcut("browser", opens = "phone"))))
        assertEquals("player", legacyJellyfinShortcut(listOf(shortcut("player", "jellyfin"))))
        assertNull(legacyJellyfinShortcut(listOf(shortcut("player"), shortcut("second-player"))))
        assertEquals(
            "jellyfin",
            legacyJellyfinShortcut(listOf(shortcut("jellyfin", "Custom name"), shortcut("player"))),
        )
    }

    @Test
    fun onlySavedPhoneShortcutsCanOpenInTheBrowser() {
        val url = "https://site.example/path"
        val state =
            json(
                "custom_apps" to
                    JSONArray()
                        .put(json("id" to "web", "url" to url, "opens" to "phone"))
                        .put(
                            json(
                                "id" to "player",
                                "url" to "https://player.example",
                                "opens" to "tv",
                            )
                        )
            )
        val saved = shortcuts(state)
        assertEquals(url, saved.phoneUrl("web"))
        assertNull(saved.phoneUrl("player"))
        assertNull(saved.phoneUrl(url))
        assertEquals(
            guidance(R.string.launch_on_phone, "Requests"),
            saved.openLabel("web", "Requests"),
        )
        assertEquals(guidance(R.string.launch_on_tv, "Player"), saved.openLabel("player", "Player"))
        assertEquals(guidance(R.string.launch_on_tv, "Catalog"), saved.openLabel("44", "Catalog"))
    }

    @Test
    fun changingAnExistingTvPinToPhonePreservesItsLabelAndAddress() {
        val site =
            CustomShortcut("requests", "Requests", "https://requests.example/watchlist", "tv")
        val pin = PinnedShortcut(site.id, "Watch later")
        val state = json()
        saveShortcuts(state, ShortcutList(listOf(pin), listOf(site)), emptySet())
        assertTrue(site.id in launchable(emptyMap(), state))

        saveShortcuts(
            state,
            ShortcutList(listOf(pin), listOf(site.copy(opens = "phone"))),
            emptySet(),
        )
        val saved = shortcuts(state.copyJson())
        assertEquals(pin, saved.pins.single())
        assertEquals(site.url, saved.phoneUrl(pin.app))
        assertEquals(
            guidance(R.string.launch_on_phone, "Watch later"),
            saved.openLabel(pin.app, pin.label),
        )
        assertFalse(site.id in launchable(emptyMap(), state))
    }

    @Test
    fun testingJellyfinNeverSavesDraftCredentials() {
        val state = json()
        val url = "https://server.example"
        Jellyfin.settingsUpdate(JellyfinForm(url, "a".repeat(32), ""))(state)
        val saved = state.toString()
        Jellyfin.test(state, JellyfinForm(url, "", "")) {
            assertEquals("a".repeat(32), it.key)
            "[]"
        }
        assertThrows(IllegalStateException::class.java) {
            Jellyfin.test(state, JellyfinForm("https://other.example", "b".repeat(32), "")) {
                assertEquals("b".repeat(32), it.key)
                error("Unavailable")
            }
        }
        assertEquals(saved, state.toString())
    }
}
