/**
 * Checks that shortcuts, per-TV pins and Jellyfin addresses survive a reinstall through the settings
 * file, that API keys never enter it, and that loading only adds to what the phone already has. Pure JVM
 * checks on synthetic devices with in-memory storage. No network or Android storage is used.
 */
package app.lumoremote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ShortcutBackupTest {
    private val key = "a".repeat(32)
    private val api = "https://api.example/one"
    private val player = "https://screen.example/web/helper.html"
    private val site = CustomShortcut("custom-site", "Movies", "https://movies.example/list", "phone")

    private class Phone {
        val file = MemoryFile()
        val store = DeviceStore(file, { "fixture" }, { null }, {})
        val backup = ShortcutBackup(store)
        val servers = JellyfinPreferences(store)
        val library = BackupLibrary(MemoryFile(), MemoryFile(), MemoryFile(), backup)
        val state get() = store.snapshot()

        fun pair(host: String, serial: String) = store.update {
            val details = json("host" to host, "model" to "Example", "auth" to "secret-token", "pin" to "p")
            remember(it, "tv", details.put("serial", serial).put(BACKUP_PAIR, uid()))
        }

        fun edit(change: (ShortcutList) -> ShortcutList) =
            store.update { saveShortcuts(it, change(shortcuts(it)), emptySet()) }

        fun pinsOn(tv: String): List<PinnedShortcut> {
            store.update { selectDevice(it, tv) }
            return shortcuts(state).pins
        }

        fun export() = library.inventory().encode()
    }

    private fun rejected(bytes: ByteArray) {
        val failure = assertThrows(IllegalStateException::class.java) { decodeBackupFile(bytes) }
        assertEquals(Guidance(R.string.backup_file_invalid), (failure as GuidedFailure).reason)
    }

    @Test
    fun aReinstallRestoresShortcutsPinOrderAndServerAddressesOnEachTv() {
        val old = Phone()
        val a = old.pair("192.0.2.1", "SERIAL-A")
        old.edit { it.editShortcut(site, pin = true) }
        val server = old.servers.save(null, "Library", player, JellyfinForm(api, key, "192.0.2.23"), true)
        old.edit { it.reordered(listOf(it.pins.lastIndex) + (0 until it.pins.lastIndex)) }
        val pinsA = old.pinsOn(a)
        assertEquals(server, pinsA.first().app)
        val b = old.pair("192.0.2.2", "SERIAL-B")
        old.edit { it.copy(pins = listOf(PinnedShortcut(site.id, "Tonight"))) }

        val fresh = Phone()
        val newB = fresh.pair("192.0.2.12", "SERIAL-B")
        val newA = fresh.pair("192.0.2.11", "SERIAL-A")
        assertNotEquals(b, newB)
        val result = fresh.library.merge(old.export())
        assertEquals(ShortcutImport(2, true, listOf("Library")), result.shortcuts)
        assertEquals(pinsA, fresh.pinsOn(newA))
        val restored = JellyfinSettings(api, true, "192.0.2.23", needsKey = true)
        assertEquals(restored, fresh.servers.settings(server).connection)
        assertEquals(listOf(PinnedShortcut(site.id, "Tonight")), fresh.pinsOn(newB))
        assertEquals("", fresh.servers.settings(server).connection.addresses)
        assertEquals(customApps(old.state), customApps(fresh.state))
    }

    @Test
    fun keysTokensAndAddressesWithCredentialsNeverReachTheFile() {
        val phone = Phone()
        phone.pair("192.0.2.1", "SERIAL-A")
        phone.servers.save(null, "Library", player, JellyfinForm(api, key, ""), true)
        phone.store.update {
            // Records from older versions can predate today's address checks.
            val rows = it.getJSONArray("custom_apps")
            rows.put(CustomShortcut("custom-key", "Key", "https://site.example/?k=" + "b".repeat(32), "tv").toJson())
            rows.put(CustomShortcut("custom-user", "User", "https://me:hunter2@site.example/", "phone").toJson())
            rows.put(CustomShortcut("custom-http", "Plain", "http://site.example/", "phone").toJson())
            it.rows("devices").single().getJSONArray("shortcuts").put(PinnedShortcut("custom-key", "Key").toJson())
        }
        val text = phone.export().decodeToString()
        for (secret in listOf(key, "b".repeat(32), "hunter2", "secret-token", "SERIAL-A", "192.0.2.1"))
            assertFalse(secret, text.contains(secret))
        val inventory = phone.library.inventory()
        assertEquals(3, inventory.shortcuts.skipped)
        assertEquals(listOf("Library"), inventory.shortcuts.links.map { it.shortcut.name })
        assertTrue(decodeBackupFile(text.toByteArray()).shortcuts.pins.values.single().none { it.app == "custom-key" })
    }

    @Test
    fun loadingAddsMissingItemsAndKeepsThePhonesOwnEdits() {
        val old = Phone()
        old.pair("192.0.2.1", "SERIAL-A")
        old.edit { it.editShortcut(site, pin = true) }
        old.servers.save(null, "Library", player, JellyfinForm(api, key, ""), true)
        val bytes = old.export()

        val phone = Phone()
        val tv = phone.pair("192.0.2.1", "SERIAL-A")
        // The server was set up by hand before the file was found, under another name and local ID.
        val mine = phone.servers.save(null, "My server", player, JellyfinForm(api, key, ""), true)
        val before = phone.pinsOn(tv)
        val result = phone.library.merge(bytes)
        assertEquals(ShortcutImport(1, true, emptyList()), result.shortcuts)
        assertEquals(before + PinnedShortcut(site.id, site.name), phone.pinsOn(tv))
        assertEquals("My server", phone.servers.settings(mine).name)
        assertEquals(key, phone.state.rows("custom_apps").first().getJSONObject("jellyfin").string("key"))

        phone.edit { it.editShortcut(site.copy(name = "Renamed"), pin = false) }
        val saved = phone.state.toString()
        val revision = phone.store.revision
        assertEquals(ShortcutImport(), phone.library.merge(bytes).shortcuts)
        assertEquals(saved, phone.state.toString())
        assertEquals(revision, phone.store.revision)
    }

    @Test
    fun aScreenOpenedBeforeTheFileLoadedCannotEraseWhatItRestored() {
        val old = Phone()
        old.pair("192.0.2.1", "SERIAL-A")
        old.edit { it.editShortcut(site, pin = true) }
        val phone = Phone()
        phone.pair("192.0.2.1", "SERIAL-A")
        val shown = shortcuts(phone.state)
        requireCurrentShortcuts(phone.state, shown)
        phone.library.merge(old.export())
        val stale = assertThrows(IllegalArgumentException::class.java) {
            phone.store.update { requireCurrentShortcuts(it, shown) }
        }
        assertEquals(Guidance(R.string.issue_shortcuts_changed), (stale as GuidedFailure).reason)
        // The list a save returns is the one the next save is checked against.
        val saved = phone.edit { it.toggled(CAST_APP_ID, "Cast") }
        requireCurrentShortcuts(phone.state, saved)
        assertEquals(listOf(site.id), shortcuts(phone.state).custom.map { it.id })
    }

    @Test
    fun aTvThatIsNotPairedKeepsItsPinsInTheFileOnly() {
        val old = Phone()
        old.pair("192.0.2.1", "SERIAL-A")
        old.edit { it.editShortcut(site, pin = true) }
        val phone = Phone()
        val other = phone.pair("192.0.2.1", "SERIAL-C")
        assertEquals(ShortcutImport(added = 1), phone.library.merge(old.export()).shortcuts)
        assertEquals(defaultPins, phone.pinsOn(other))
        val a = phone.pair("192.0.2.5", "SERIAL-A")
        assertEquals(ShortcutImport(pinned = true), phone.library.merge(old.export()).shortcuts)
        assertTrue(phone.pinsOn(a).any { it.app == site.id })
        assertEquals(defaultPins, phone.pinsOn(other))
    }

    @Test
    fun aServerWithoutItsKeyActsAsAWebPageUntilTheKeyIsEntered() {
        val old = Phone()
        old.pair("192.0.2.1", "SERIAL-A")
        val id = old.servers.save(null, "Library", player, JellyfinForm(api, key, ""), true)
        val phone = Phone()
        phone.pair("192.0.2.1", "SERIAL-A")
        phone.library.merge(old.export())
        val page = { json("NAME_SPACE" to 4, "APP_ID" to "17", "MESSAGE" to player) }
        assertNull(playbackProfile(phone.state, id, page)?.profile)
        val blank = JellyfinForm(api, "", "")
        assertThrows(IllegalArgumentException::class.java) { phone.servers.save(id, "Library", player, blank, false) }
        assertEquals(Guidance(R.string.issue_api_key), blank.errors(phone.servers.settings(id).connection.keyedUrl).key)
        phone.servers.save(id, "Library", player, JellyfinForm(api, key, ""), false)
        assertEquals(JellyfinSettings(api, true, ""), phone.servers.settings(id).connection)
        assertEquals(id, playbackProfile(phone.state, id, page)?.profile?.string("id"))
        assertEquals(api, phone.servers.settings(id).connection.keyedUrl)
    }

    @Test
    fun limitsAndFailedWritesLeaveSavedRemotesUnchanged() {
        val old = Phone()
        old.pair("192.0.2.1", "SERIAL-A")
        old.edit { it.editShortcut(site, pin = true) }
        val phone = Phone()
        phone.pair("192.0.2.1", "SERIAL-A")
        val before = phone.file.read()
        phone.file.fail = true
        val failure = assertThrows(IllegalStateException::class.java) { phone.library.merge(old.export()) }
        assertEquals(Guidance(R.string.backup_save_failed), (failure as GuidedFailure).reason)
        phone.file.fail = false
        assertArrayEquals(before, phone.file.read())
        phone.edit { list ->
            (1..50).fold(list) { rows, n ->
                val link = CustomShortcut("custom-$n", "Site $n", "https://site$n.example/", "phone")
                rows.editShortcut(link, pin = false)
            }
        }
        val full = phone.file.read()
        val limit = assertThrows(IllegalArgumentException::class.java) { phone.library.merge(old.export()) }
        assertEquals(Guidance(R.string.issue_shortcut_limit), (limit as GuidedFailure).reason)
        assertArrayEquals(full, phone.file.read())
    }

    @Test
    fun olderFilesLoadAndUnsafeShortcutSectionsAreRejectedWhole() {
        val owner = BackupProfile(WifiDevice.TV, "a".repeat(64), "Model-1", "b".repeat(64))
        val level = SavedSetting(WifiDevice.TV, "picture/backlight", "Backlight", ControlKind.RANGE, "50")
        val copy = SettingsCopy("1".repeat(32), owner, 1000, CopyKind.SAVED, "hdmi1", listOf(level), 0)
        val older = encodeBackupFile(mapOf(WifiDevice.TV to listOf(copy)))
        assertFalse(JSONObject(older.decodeToString()).has("shortcuts"))
        assertEquals(ShortcutCopy(), decodeBackupFile(older).shortcuts)

        val phone = Phone()
        phone.pair("192.0.2.1", "SERIAL-A")
        phone.edit { it.editShortcut(site, pin = true) }
        phone.servers.save(null, "Library", player, JellyfinForm(api, key, "192.0.2.23"), true)
        val good = phone.export().decodeToString()
        assertEquals(phone.library.inventory().shortcuts, decodeBackupFile(good.toByteArray()).shortcuts)
        fun damaged(change: (JSONObject) -> Unit) =
            rejected(JSONObject(good).also { change(it.getJSONObject("shortcuts")) }.toString().toByteArray())
        damaged { it.getJSONArray("custom").getJSONObject(0).put("url", "http://site.example/") }
        damaged { it.getJSONArray("custom").getJSONObject(0).put("url", "javascript:alert(1)") }
        damaged { it.getJSONArray("custom").getJSONObject(0).put("opens", "elsewhere") }
        damaged { it.getJSONArray("custom").getJSONObject(0).put("id", "44") }
        damaged { it.getJSONArray("custom").put(it.getJSONArray("custom").getJSONObject(0)) }
        damaged { it.getJSONArray("custom").getJSONObject(1).getJSONObject("server").put("url", "http://api.example") }
        damaged { row ->
            val server = row.getJSONArray("custom").getJSONObject(1).getJSONObject("server")
            server.put("addresses", json("a".repeat(64) to JSONArray(listOf("tv.example"))))
        }
        damaged { it.put("pins", json("not-a-device" to JSONArray())) }
        val gone = JSONArray(listOf(PinnedShortcut("custom-gone", "Gone").toJson()))
        damaged { it.put("pins", json("a".repeat(64) to gone)) }
        damaged { it.remove("pins") }
    }
}
