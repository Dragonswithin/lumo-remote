/**
 * Exercises input changes, visible app detection and Full UHD Color against in-memory firmware. JVM
 * assertions check replies synchronously without disk, network or persistent state.
 */
package app.lumoremote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TvInputsTest {
    private val colors = mutableMapOf("hdmi1" to "On", "hdmi3" to "Off", "hdmi4" to "Off")
    private val writes = mutableListOf<Pair<String, String>>()
    private var selected = "hdmi1"
    private var locked = emptySet<String>()
    private var hiddenAfterSelection = emptySet<String>()
    private var readOnly = setOf("hdmi4")
    private var acceptInput = true
    private var acceptColor = true
    private var appReads = 0
    private var inputReads = 0
    private var currentReads = 0
    private var currentName: String? = null
    private var portReads = 0
    private var failingPort = ""

    private fun Device.inputOptions() = inputs().let { it.inputOptions(inputColors(it)) }

    @Test
    fun wallpaperIsAdjacentToSmartCastAndOnlyBackdropSelectsIt() {
        val cast = TvInput("cast", "SmartCast", "", true, true)
        val physical = listOf(cast, TvInput("hdmi2", "HDMI-2", "", true, false))
        val plain = physical.inputOptions(emptyMap())
        val home = TvState(physical, null, "SmartCast", null, null)
        assertEquals(plain, home.handsetOptions(plain, false))
        val buttons = home.handsetOptions(plain, true)
        assertEquals("SmartCast", buttons.single { it.selected }.label)
        assertEquals(listOf("SmartCast", "Chromecast"), inputRows(buttons) { it.id }.first().map { it.label })
        val caps = listOf(cast.copy(name = "SMARTCAST"))
        val pair = home.copy(inputs = caps).handsetOptions(caps.inputOptions(emptyMap()), true)
        assertEquals(listOf("SMARTCAST", "CHROMECAST"), pair.map { it.label })
        val idle = home.copy(foregroundApp = "0/$CAST_BACKDROP")
        val chosen = idle.handsetOptions(plain, true).single { it.selected }
        assertTrue(chosen.wallpaper)
        assertEquals("Chromecast", chosen.label)
        assertEquals(plain, idle.copy(inputs = listOf(cast.copy(enabled = false))).handsetOptions(plain, true))
        val native = physical + cast.copy(id = "chromecast", name = "Chromecast", selected = false)
        val options = native.inputOptions(emptyMap())
        assertEquals(options, home.copy(inputs = native).handsetOptions(options, true))
    }

    @Test
    fun wallpaperConfirmationRequiresCastAndTheActualBackdropApp() {
        assertTrue(json("NAME_SPACE" to 0, "APP_ID" to CAST_BACKDROP).isBackdrop())
        assertFalse(json("NAME_SPACE" to 4, "APP_ID" to CAST_BACKDROP).isBackdrop())
        assertFalse(json("NAME_SPACE" to 0, "APP_ID" to "CC1AD845").isBackdrop())
        assertFalse(tv.awaitApp(0) { it.isBackdrop() })
        assertEquals(0, appReads)
    }

    private fun listing(vararg items: JSONObject) = json("ITEMS" to JSONArray(items.toList()))

    private val tv =
        Device(
            { _, method, path, body ->
                val key = path.substringAfterLast('/')
                val input = path.substringAfter("/devices/").substringBefore('/')
                if (input.startsWith("hdmi") && method == "GET") portReads++
                val response =
                    when {
                        path == "/app/current" -> {
                            appReads++
                            json("ITEM" to json("VALUE" to json("APP_ID" to "44")))
                        }
                        path == INPUT + "s" -> {
                            inputReads++
                            val rows =
                                listOf(
                                        "hdmi1",
                                        "hdmi2",
                                        "hdmi3",
                                        "hdmi4",
                                        "hdmi5",
                                        "hdmi6",
                                        "cast",
                                        "airplay",
                                    )
                                    .map {
                                        json(
                                            "CNAME" to it,
                                            "NAME" to it.uppercase(),
                                            "SELECTED" to (it == selected),
                                            "ENABLED" to (it != "hdmi6"),
                                            "CUSTOM_NAME" to
                                                if (it == "hdmi1" || it == "hdmi3") "Console"
                                                else "",
                                        )
                                    }
                            listing(json("VALUE" to JSONArray(rows)))
                        }
                        path == INPUT -> {
                            if (method == "GET") currentReads++
                            if (method == "PUT") {
                                assertEquals(59, body!!.getInt("HASHVAL"))
                                val name = body.getString("VALUE")
                                writes += key to name
                                if (acceptInput) selected = name.lowercase()
                            }
                            listing(json("VALUE" to (currentName ?: selected.uppercase()), "HASHVAL" to 59))
                        }
                        input == "hdmi5" || input == failingPort -> throw RemoteException("Menu unavailable.")
                        input == "hdmi2" -> listing()
                        input in colors -> {
                            val item = json("CNAME" to "hdmi_color")
                            if (path.startsWith("/menu_native/static/")) {
                                // The static default differs from the live value on the initially
                                // selected input.
                                item
                                    .put("TYPE", "T_LIST_V1")
                                    .put("ELEMENTS", JSONArray(listOf("Off", "On")))
                                    .put("VALUE", "Off")
                            } else {
                                if (method == "PUT") {
                                    assertEquals("hdmi_color", key)
                                    assertEquals(input, selected)
                                    assertEquals(37, body!!.getInt("HASHVAL"))
                                    val value = body.getString("VALUE")
                                    writes += input to value
                                    if (acceptColor) colors[input] = value
                                }
                                item
                                    .put("VALUE", colors[input])
                                    .put("HASHVAL", 37)
                                    .put("READONLY", input in readOnly)
                                    .put("ENABLED", if (input in locked) "FALSE" else "TRUE")
                                    .put(
                                        "HIDDEN",
                                        input in locked ||
                                            (selected == input && input in hiddenAfterSelection),
                                    )
                            }
                            listing(item, json("CNAME" to "picture_size", "TYPE" to "T_MENU_V1"))
                        }
                        else -> error("Unexpected fixture path $path")
                    }
                DeviceReply(response, "fixture")
            },
            Endpoint("192.0.2.12", 7345, "fixture", "fixture-token"),
        )

    @Test
    fun normalStatusReadsOnlyTheCurrentNameAndKeepsTheSameListUntilSelectionChanges() {
        val first = tv.currentInputs(null)
        assertEquals(1, inputReads)
        assertEquals(0, currentReads)
        repeat(6) { assertSame(first, tv.currentInputs(first)) }
        selected = "hdmi2"
        val next = tv.currentInputs(first)
        assertEquals("hdmi2", next.single { it.selected }.id)
        assertEquals("hdmi1", first.single { it.selected }.id)
        assertEquals(7, currentReads)
        assertEquals(1, inputReads)
        assertEquals(0, portReads)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun renamedAmbiguousAndHiddenSourcesFallBackToTheTvSelection() {
        val first = tv.inputs()
        selected = "hdmi3"
        for (name in listOf("Console", "Renamed", "", "HDMI6")) {
            currentName = name
            assertEquals("hdmi3", tv.currentInputs(first).single { it.selected }.id)
        }
        assertEquals(5, inputReads)
        val renamed = first.map { if (it.id == "hdmi2") it.copy(customName = "DVD") else it }
        currentName = "DVD"
        assertEquals("hdmi2", tv.currentInputs(renamed).single { it.selected }.id)
        assertEquals(5, inputReads)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun firstStatusSuppliesButtonsAndOnlyOpeningThePickerChecksPortsAgain() {
        val menu = HandsetInputs()
        val sources = tv.inputs()
        val first = checkNotNull(menu.observe("one", sources))
        assertEquals(6, menu.options.size)
        assertTrue(menu.options.all { it.uhd == null })
        assertNull(menu.request())
        menu.finish(first, tv.inputColors(first.sources, first.previous))
        assertEquals(1, inputReads)
        val reads = portReads
        assertTrue(reads > 0)
        val cached = menu.options
        assertEquals(UhdColor.ON, cached.single { it.selected }.uhd)
        repeat(10) { assertNull(menu.observe("one", sources.toList())) }
        menu.leave()
        assertNull(menu.observe("one", sources))
        assertEquals(cached, menu.options)
        assertEquals(reads, portReads)

        val shown = menu.options
        val check = checkNotNull(menu.request())
        assertSame(shown, menu.options)
        assertNull(menu.request())
        menu.finish(check, tv.inputColors(check.sources, check.previous))
        assertSame(shown, menu.options)
        assertEquals(reads * 2, portReads)
        assertEquals(1, inputReads)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun failedRefreshKeepsChoicesAndNewNamesAndSelectionsUseTheLatestStatus() {
        val menu = HandsetInputs()
        val first = checkNotNull(menu.observe("one", tv.inputs()))
        menu.finish(first, tv.inputColors(first.sources))
        val shown = menu.options
        menu.finish(checkNotNull(menu.request()), null)
        assertSame(shown, menu.options)
        failingPort = "hdmi1"
        locked = setOf("hdmi3")
        val check = checkNotNull(menu.request())
        selected = "hdmi3"
        val renamed = tv.inputs().map { if (it.id == selected) it.copy(customName = "Office") else it }
        assertNull(menu.observe("one", renamed))
        menu.finish(check, tv.inputColors(check.sources, check.previous))
        assertEquals(2, menu.options.count { it.id == "hdmi1" })
        val active = menu.options.single { it.selected }
        assertEquals("Office", active.label)
        assertEquals(UhdColor.OFF, active.readOnlyUhd)
        assertNull(active.uhd)
        assertNull(menu.observe("one", renamed.filterNot { it.id == "hdmi1" }))
        assertFalse(menu.options.any { it.id == "hdmi1" })
    }

    @Test
    fun lateRepliesCannotUndoConfirmedChangesOrLeakBetweenTvs() {
        val menu = HandsetInputs()
        val sources = tv.inputs()
        val first = checkNotNull(menu.observe("one", sources))
        val original = tv.inputColors(sources)
        menu.finish(first, original)
        val late = checkNotNull(menu.request())
        menu.changing()
        menu.confirmed("hdmi1", UhdColor.OFF)
        menu.finish(late, original)
        assertEquals(UhdColor.OFF, menu.options.single { it.selected }.uhd)
        val leaving = checkNotNull(menu.request())
        val second = checkNotNull(menu.observe("two", sources))
        menu.finish(leaving, original)
        assertNull(menu.options.single { it.selected }.uhd)
        menu.finish(second, emptyMap())
        assertNull(menu.observe("two", sources))
        assertNull(menu.observe("one", sources))
        assertEquals(UhdColor.OFF, menu.options.single { it.selected }.uhd)
    }

    @Test
    fun lastAppDisappearsAsSoonAsTheTvLeavesSmartCast() {
        selected = "cast"
        assertEquals("44", tv.visibleApp().string("APP_ID"))
        val conflicting = tv.inputs().map { if (it.id == "hdmi1") it.copy(selected = true) else it }
        assertEquals(0, tv.visibleApp(conflicting).length())
        for (id in listOf("hdmi1", "airplay", "unknown")) {
            selected = id
            assertEquals(0, tv.visibleApp(tv.inputs()).length())
            assertEquals(0, tv.visibleApp().length())
        }
        assertEquals(1, appReads)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun settingsKeepPictureSizeWhileOnlyTheInputPickerOffersUhd() {
        val menu = Menus(tv, "tv")
        assertEquals(listOf("picture_size"), menu.browse("devices/hdmi1").map { it.name })
        assertEquals(listOf("picture_size"), menu.browse("devices/hdmi4").map { it.name })
        assertEquals(
            listOf(UhdColor.ON, UhdColor.OFF),
            tv.inputOptions().filter { it.id == "hdmi1" }.map { it.uhd },
        )
        assertTrue(writes.isEmpty())
    }

    @Test
    fun offersBothChoicesForEachWritablePortAndHighlightsOnlyTheActiveCombination() {
        val options = tv.inputOptions()
        assertEquals(
            listOf(
                "Console (hdmi1) · UHD On",
                "Console (hdmi1) · UHD Off",
                "HDMI2",
                "Console (hdmi3) · UHD On",
                "Console (hdmi3) · UHD Off",
                "HDMI4",
                "HDMI5",
                "CAST",
            ),
            options.map { it.label + (it.uhd?.let { mode -> " · UHD ${mode.value}" } ?: "") },
        )
        assertEquals(UhdColor.ON, options.single { it.selected }.uhd)
        assertEquals("Console (hdmi1)", options.single { it.selected }.label)
        selected = "hdmi2"
        assertEquals("HDMI2", tv.inputOptions().single { it.selected }.label)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun disabledPortShowsOnlyLiveStatusAndRefusesEvenAStaleUhdRequest() {
        val offered = tv.inputOptions().single { it.selected }
        assertEquals(UhdColor.ON, offered.uhd)
        locked = setOf("hdmi1")
        val options = tv.inputOptions()
        val status = options.single { it.id == "hdmi1" }
        assertTrue(status.selected)
        assertNull(status.uhd)
        assertEquals(UhdColor.ON, status.readOnlyUhd)
        assertEquals(UhdColor.OFF, options.single { it.id == "hdmi4" }.readOnlyUhd)
        assertNull(options.single { it.id == "hdmi2" }.readOnlyUhd)
        assertNull(options.single { it.id == "hdmi5" }.readOnlyUhd)
        assertThrows(IllegalStateException::class.java) { tv.selectInput("hdmi1", UhdColor.OFF) }
        assertTrue(writes.isEmpty())
        assertTrue(tv.selectInput("hdmi4"))
        assertEquals(listOf("current_input" to "HDMI4"), writes)
    }

    @Test
    fun selectsThenAppliesOnTheChosenPortAndSkipsRedundantWrites() {
        assertTrue(tv.selectInput("hdmi3", UhdColor.ON))
        assertEquals(listOf("current_input" to "HDMI3", "hdmi3" to "On"), writes)
        assertTrue(tv.selectInput("hdmi3", UhdColor.ON))
        assertEquals(2, writes.size)
        assertTrue(tv.selectInput("hdmi3", UhdColor.OFF))
        assertEquals("hdmi3" to "Off", writes.last())
        assertEquals(UhdColor.OFF, tv.inputOptions().single { it.selected && it.id == "hdmi3" }.uhd)
        assertEquals("On", colors["hdmi1"])
    }

    @Test
    fun staleOptionsAndRejectedSwitchesCannotChangeAnotherPort() {
        tv.inputOptions()
        readOnly = readOnly + "hdmi3"
        for (id in listOf("hdmi2", "hdmi3", "cast", "hdmi6", "../hdmi3")) {
            assertThrows(IllegalStateException::class.java) { tv.selectInput(id, UhdColor.ON) }
        }
        assertTrue(writes.isEmpty())
        readOnly = emptySet()
        acceptInput = false
        assertFalse(tv.selectInput("hdmi3", UhdColor.ON))
        assertEquals(listOf("current_input" to "HDMI3"), writes)
        assertEquals("Off", colors["hdmi3"])
    }

    @Test
    fun aPortCanHideColorWhenItBecomesActive() {
        hiddenAfterSelection = setOf("hdmi3")
        val offered = tv.inputOptions().filter { it.id == "hdmi3" }
        assertEquals(listOf(UhdColor.ON, UhdColor.OFF), offered.map { it.uhd })
        assertThrows(IllegalStateException::class.java) { tv.selectInput("hdmi3", UhdColor.ON) }
        assertEquals("hdmi3", selected)
        assertEquals(listOf("current_input" to "HDMI3"), writes)
        val active = tv.inputOptions().single { it.selected }
        assertEquals(UhdColor.OFF, active.readOnlyUhd)
        assertNull(active.uhd)
        hiddenAfterSelection = emptySet()
        assertTrue(tv.selectInput("hdmi3", UhdColor.ON))
        assertEquals("hdmi3" to "On", writes.last())
    }

    @Test
    fun failedColorReadbackIsReportedAndRetryOnTheNowSelectedInputIsSafe() {
        acceptColor = false
        assertThrows(IllegalArgumentException::class.java) { tv.selectInput("hdmi3", UhdColor.ON) }
        assertEquals("hdmi3", selected)
        assertEquals("Off", colors["hdmi3"])
        acceptColor = true
        assertTrue(tv.selectInput("hdmi3", UhdColor.ON))
        assertEquals(1, writes.count { it.first == "current_input" })
    }
}
