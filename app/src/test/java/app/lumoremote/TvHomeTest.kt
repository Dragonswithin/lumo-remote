/**
 * Checks per-TV Home choices on restricted and allowed TVs, stale requests, power and review pauses
 * on the JVM. The fake device and settings file use memory only. Unexpected commands and invalid
 * writes fail the test.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class TvHomeTest {
    private val file = MemoryFile()

    private fun open() = DeviceStore(file, { "fixture" }, { null }, {})

    private val store = open()
    private var selected = "hdmi1"
    private var power = 1
    private var accepted = false
    private var missing = ""
    private var hidden = ""
    private val writes = mutableListOf<String>()
    private var beforeHash: () -> Unit = {}
    private val stockHome = "http://127.0.0.1:12345/scfs/sctv/main.html#/home"
    private var page = stockHome
    private var foreground = "1"
    private val ports =
        mapOf(
            "hdmi1" to "HDMI-1",
            "hdmi2" to "HDMI-2",
            "cast" to "SmartCast",
            "tuner" to "Antenna",
            "airplay" to "AirPlay",
            "watchfree" to "WatchFree",
        )

    private val transport = DeviceTransport { _, method, path, body ->
        if (path == "/app/current") {
            assertEquals("GET", method)
            val app = json("NAME_SPACE" to 4, "APP_ID" to foreground, "MESSAGE" to page)
            return@DeviceTransport DeviceReply(json("ITEM" to json("VALUE" to app)), "fixture")
        }
        val entry =
            when (path) {
                "/menu_native/dynamic/tv_settings/$TV_TERMS_PATH" -> json("VALUE" to accepted)
                "/state/device/power_mode" -> json("CNAME" to "power_mode", "VALUE" to power)
                INPUT + "s" ->
                    json(
                        "VALUE" to
                            JSONArray(
                                ports.map { (id, name) ->
                                    json(
                                        "CNAME" to id,
                                        "NAME" to name,
                                        "ENABLED" to (id != missing),
                                        "VISIBLE" to (id != hidden),
                                        "CUSTOM_NAME" to
                                            if (id.startsWith("hdmi")) "Console" else "",
                                        "SELECTED" to (id == selected),
                                    )
                                }
                            )
                    )
                INPUT -> {
                    if (method == "PUT") {
                        val edit = checkNotNull(body)
                        assertEquals(51, edit.getInt("HASHVAL"))
                        assertEquals("MODIFY", edit.string("REQUEST"))
                        val source = ports.entries.single { it.value == edit.string("VALUE") }
                        selected = source.key
                        writes.add(selected)
                    } else beforeHash()
                    json("HASHVAL" to 51, "VALUE" to ports[selected])
                }
                else -> error("Unexpected request")
            }
        if (path != INPUT) assertEquals("GET", method)
        DeviceReply(json("ITEMS" to JSONArray().put(entry)), "fixture")
    }
    private val home = TvHome(store, TvAppAccess(store, transport))

    private fun add(host: String, pending: Boolean = true) =
        store.update {
            remember(
                it,
                "tv",
                json("host" to host, "pin" to "p", "auth" to "test", TV_TERMS_PENDING to pending),
            )
        }

    private fun active() = checkNotNull(publicDevices(store.snapshot()).activeTv)

    @After
    fun clearPauses() {
        HomePause.review = null
        HomePause.casting = null
        HomePause.appCast = null
    }

    @Test
    fun castingPausesHomeForTheSameTvThroughTheLastWriteCheck() {
        val id = add("first")
        home.choose(id, "hdmi2")
        val tv = active()
        selected = "cast"
        HomePause.review = "another"
        HomePause.appCast = id
        assertFalse(home.go(tv, automatic = true) { true })
        HomePause.appCast = null
        HomePause.casting = id
        assertFalse(home.go(tv, automatic = true) { true })
        HomePause.casting = null
        beforeHash = { HomePause.casting = id }
        assertFalse(home.go(tv, automatic = true) { true })
        assertTrue(writes.isEmpty())
        HomePause.casting = "another"
        beforeHash = {}
        assertTrue(home.go(tv, automatic = true) { true })
        assertEquals(listOf("hdmi2"), writes)
    }

    @Test
    fun defaultsToTheCurrentInputOnceAndNeverToSmartCastOrHiddenInputs() {
        val first = add("first")
        val options = home.inputs(first)
        assertEquals(listOf("hdmi1", "hdmi2", "tuner"), options.map { it.id })
        assertEquals(
            listOf("Console (hdmi1)", "Console (hdmi2)", "Antenna"),
            options.map { it.label },
        )
        assertEquals("hdmi1", active().homeInput)
        selected = "hdmi2"
        home.inputs(first)
        assertEquals("hdmi1", active().homeInput)
        val next = add("next")
        selected = "cast"
        home.inputs(next)
        assertNull(active().homeInput)
        selected = "hdmi2"
        missing = selected
        home.inputs(next)
        assertNull(active().homeInput)
        missing = ""
        home.inputs(next)
        assertEquals("hdmi2", active().homeInput)
        home.choose(next, "tuner")
        assertEquals("tuner", publicDevices(open().snapshot()).activeTv!!.returnInput)
        store.update { selectDevice(it, first) }
        assertEquals("hdmi1", active().returnInput)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun hiddenPortsStayOutOfHomeChoicesAndAStoredChoiceReturnsWhenVisible() {
        val id = add("first")
        hidden = selected
        assertEquals(listOf("hdmi2", "tuner"), home.inputs(id).map { it.id })
        assertNull(active().homeInput)
        assertThrows(IllegalArgumentException::class.java) { home.choose(id, hidden) }
        home.choose(id, "hdmi2")
        selected = "cast"
        hidden = "hdmi2"
        assertThrows(IllegalStateException::class.java) { home.go(active(), true) { true } }
        assertEquals("hdmi2", active().homeInput)
        hidden = ""
        beforeHash = { hidden = "hdmi2" }
        assertFalse(home.go(active(), true) { true })
        assertTrue(writes.isEmpty())
        hidden = ""
        beforeHash = {}
        assertTrue(home.go(active(), true) { true })
        assertEquals(listOf("hdmi2"), writes)
    }

    @Test
    fun invalidDisabledStaleOrAmbiguousChoicesNeverReplaceASavedChoice() {
        val first = add("first")
        home.choose(first, "tuner")
        missing = "hdmi2"
        for (choice in listOf("hdmi2", "cast", "watchfree", "airplay", "unknown", "Console")) {
            assertThrows(IllegalArgumentException::class.java) { home.choose(first, choice) }
        }
        file.fail = true
        assertThrows(IOException::class.java) { home.choose(first, "hdmi1") }
        file.fail = false
        assertEquals("tuner", active().homeInput)
        val other = add("second")
        assertThrows(IllegalArgumentException::class.java) { home.choose(first, "") }
        store.saveGroupVisible(true)
        store.update { selectDevice(it, "all") }
        assertThrows(IllegalArgumentException::class.java) { home.choose(other, "hdmi1") }
        assertTrue(writes.isEmpty())
    }

    @Test
    fun onlySmartCastTriggersAutomaticReturnButHomeKeyGoesDirectly() {
        val id = add("first")
        home.choose(id, "hdmi2")
        val tv = active()
        assertFalse(home.go(tv, automatic = true) { true })
        assertTrue(home.go(tv, automatic = false) { true })
        assertTrue(home.go(tv, automatic = false) { true })
        assertEquals(listOf("hdmi2"), writes)
        selected = "cast"
        assertTrue(home.go(tv, automatic = true) { true })
        assertEquals(listOf("hdmi2", "hdmi2"), writes)
        assertFalse(home.go(tv, automatic = true) { true })
        selected = "cast"
        missing = "hdmi2"
        assertThrows(IllegalStateException::class.java) { home.go(tv, true) { true } }
        assertEquals(2, writes.size)
    }

    @Test
    fun switchCanEnableInputReturnWithoutPendingTermsAndCanBeUndone() {
        val id = add("first", false)
        val apps = TvAppAccess(store, transport)
        apps.setEnabled(id, false)
        home.choose(id, "hdmi2")
        val off = active()
        selected = "cast"
        assertTrue(home.go(off, true) { true })
        apps.setEnabled(id, true)
        assertNull(active().returnInput)
        assertFalse(home.go(active(), false) { true })
        assertThrows(IllegalArgumentException::class.java) { home.go(off, true) { true } }
        apps.setEnabled(id, false)
        assertEquals("hdmi2", active().returnInput)
        home.choose(id, "")
        home.inputs(id)
        assertEquals("", active().homeInput)
        assertNull(active().returnInput)
        assertTrue(active().homeInput == publicDevices(open().snapshot()).activeTv?.homeInput)
        assertEquals(listOf("hdmi2"), writes)
    }

    @Test
    fun powerPauseAndLateInputChangesPreventUnwantedWrites() {
        val id = add("first")
        home.choose(id, "hdmi1")
        val row = active()
        selected = "cast"
        for (state in listOf(0, 2)) {
            power = state
            assertThrows(IllegalStateException::class.java) { home.go(row, true) { true } }
        }
        power = 1
        HomePause.review = id
        assertFalse(home.go(row, true) { true })
        HomePause.review = null
        assertFalse(home.go(row, true) { false })
        beforeHash = { HomePause.review = id }
        assertFalse(home.go(row, true) { true })
        HomePause.review = "different"
        beforeHash = { selected = "hdmi2" }
        assertFalse(home.go(row, true) { true })
        selected = "cast"
        beforeHash = { home.choose(id, "tuner") }
        assertFalse(home.go(row, true) { true })
        beforeHash = { add("replacement") }
        assertThrows(IllegalArgumentException::class.java) { home.go(active(), true) { true } }
        assertTrue(writes.isEmpty())
    }

    @Test
    fun acceptanceOnTheTvStopsTheReturnUnlessLumosOwnSwitchIsOff() {
        val id = add("first")
        home.choose(id, "hdmi1")
        selected = "cast"
        accepted = true
        assertFalse(home.go(active(), true) { true })
        assertTrue(active().appsAllowed)
        assertTrue(writes.isEmpty())
        TvAppAccess(store, transport).setEnabled(id, false)
        assertTrue(home.go(active(), true) { true })
        assertEquals(listOf("hdmi1"), writes)
    }

    @Test
    fun pickerAcceptsOnlyTheActiveKindOfHomeDestination() {
        val id = add("first")
        val options = home.inputs(id)
        val data =
            HomeChoices(
                "app",
                listOf(HomeApp("app", "Example")),
                publicDevices(store.snapshot()),
                options,
            )
        fun input(id: String) = HomeTarget(id, input = true)
        assertTrue(data.useInput)
        assertTrue(data.canChoose(input("")))
        assertTrue(data.canChoose(input("tuner")))
        assertFalse(data.canChoose(input("cast")))
        assertFalse(data.canChoose(HomeTarget("app")))
        assertFalse(data.canChoose(HomeTarget("")))
        assertEquals(input("hdmi1"), data.choice)
        val ready =
            data.copy(
                roster = data.roster.copy(devices = listOf(active().copy(termsPending = false)))
            )
        assertFalse(ready.useInput)
        assertTrue(ready.canChoose(HomeTarget("app")))
        assertTrue(ready.canChoose(HomeTarget("")))
        assertTrue(ready.canChoose(input("hdmi1")))
        assertFalse(ready.canChoose(input("cast")))
        assertFalse(ready.canChoose(input("")))
        assertFalse(ready.canChoose(HomeTarget("hdmi1")))
        assertEquals(HomeTarget("app"), ready.choice)
        val chosen = active().copy(termsPending = false, homePrefersInput = true)
        assertEquals(
            input("hdmi1"),
            ready.copy(roster = ready.roster.copy(devices = listOf(chosen))).choice,
        )
        val none = ready.copy(roster = ready.roster.copy(selected = null))
        assertFalse(none.canChoose(HomeTarget("app")))
        assertTrue(none.canChoose(HomeTarget("")))
    }

    @Test
    fun allowedTvKeepsAChosenInputAsHomeUntilAnAppOrSmartCastHomeReplacesIt() {
        val id = add("first", false)
        assertEquals(listOf("hdmi1", "hdmi2", "tuner"), home.inputs(id).map { it.id })
        assertNull(active().homeInput)
        assertThrows(IllegalArgumentException::class.java) { home.choose(id, "") }
        assertThrows(IllegalArgumentException::class.java) { home.choose(id, "cast") }
        home.choose(id, "hdmi2")
        val saved = publicDevices(open().snapshot()).activeTv!!
        assertTrue(saved.appsAllowed)
        assertEquals("hdmi2", saved.returnInput)
        assertTrue(home.go(active(), automatic = false) { true })
        assertEquals(listOf("hdmi2"), writes)
        val apps = TvAppAccess(store, transport)
        apps.setEnabled(id, false)
        assertEquals("hdmi2", active().returnInput)
        home.choose(id, "tuner")
        assertEquals("tuner", active().returnInput)
        apps.setEnabled(id, true)
        assertEquals("hdmi2", active().returnInput)
        store.update { it.releaseHomeInput(id) }
        assertNull(active().returnInput)
        assertEquals("hdmi2", active().homeInput)
        home.choose(id, "hdmi1")
        apps.setEnabled(id, false)
        home.choose(id, "")
        apps.setEnabled(id, true)
        home.choose(id, "hdmi1")
        assertEquals("hdmi1", active().returnInput)
        apps.setEnabled(id, false)
        home.choose(id, "")
        apps.setEnabled(id, true)
        assertEquals("hdmi1", active().returnInput)
        assertTrue(active().homePrefersInput)
    }

    @Test
    fun allowedTvReturnsOnlyFromSmartCastHomeSoItsAppsStayOpen() {
        val id = add("first", false)
        home.choose(id, "hdmi2")
        val tv = active()
        assertFalse(home.go(tv, automatic = true) { true })
        selected = "cast"
        foreground = "3"
        assertFalse(home.go(tv, automatic = true) { true })
        foreground = "1"
        page = "http://127.0.0.1:12345/scfs/sctv/main.html#/settings"
        assertFalse(home.go(tv, automatic = true) { true })
        assertTrue(writes.isEmpty())
        page = stockHome
        accepted = true
        assertTrue(home.go(tv, automatic = true) { true })
        assertEquals(listOf("hdmi2"), writes)
        selected = "cast"
        HomePause.casting = id
        assertFalse(home.go(tv, automatic = true) { true })
        assertTrue(home.go(tv, automatic = false) { true })
        assertEquals(listOf("hdmi2", "hdmi2"), writes)
        selected = "cast"
        HomePause.casting = null
        beforeHash = { store.update { it.releaseHomeInput(id) } }
        assertFalse(home.go(tv, automatic = true) { true })
        assertThrows(IllegalArgumentException::class.java) { home.go(tv, true) { true } }
        assertEquals(listOf("hdmi2", "hdmi2"), writes)
    }

    @Test
    fun openingAnAppWhileAutomaticHomeReadsTheInputHashWins() {
        val id = add("first", false)
        home.choose(id, "hdmi2")
        selected = "cast"
        accepted = true
        beforeHash = { foreground = "3" }
        assertFalse(home.go(active(), automatic = true) { true })
        assertEquals("3", foreground)
        assertTrue(writes.isEmpty())
        assertTrue(home.go(active(), automatic = false) { true })
        assertEquals(listOf("hdmi2"), writes)
    }

    @Test
    fun onlySmartCastsOwnHomeScreenCountsAsStockHome() {
        fun app(space: Int, id: String, message: String) =
            json("NAME_SPACE" to space, "APP_ID" to id, "MESSAGE" to message)
        val main = "http://127.0.0.1:12345/scfs/sctv/main.html"
        for (message in listOf(main, "$main#", "$main#/", "$main#/home", "$main?lang=en#/home")) {
            assertTrue(message, app(4, "1", message).isStockHome())
        }
        for (message in
            listOf("", "$main#/settings", "http://127.0.0.1:12345/other.html", "https://x/$main")) {
            assertFalse(message, app(4, "1", message).isStockHome())
        }
        assertFalse(app(4, "17", main).isStockHome())
        assertFalse(app(2, "1", main).isStockHome())
        assertFalse(json().isStockHome())
    }
}
