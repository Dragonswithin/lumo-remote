/**
 * Exercises input switches, source-specific UHD permissions and app detection against in-memory firmware. JVM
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
    private var lockedOnCast = emptySet<String>()
    private var hiddenAfterSelection = emptySet<String>()
    private var switchOnColorLeaf: String? = null
    private var hiddenColorLeaf = false
    private var rejectColorWrite = false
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
                        input == "hdmi5" -> throw RemoteException("No port menu.", "URI_NOT_FOUND")
                        input == failingPort -> throw RemoteException("Menu unavailable.")
                        input == "hdmi2" -> listing()
                        input in colors -> {
                            if (key == "hdmi_color" && method == "GET") switchOnColorLeaf?.let { selected = it }
                            val item = json("CNAME" to "hdmi_color")
                            val disabled = input in locked || selected == "cast" && input in lockedOnCast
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
                                    if (rejectColorWrite) throw RemoteException("Write rejected.", "BLOCKED")
                                    if (acceptColor) colors[input] = value
                                }
                                item
                                    .put("VALUE", colors[input])
                                    .put("HASHVAL", 37)
                                    .put("READONLY", input in readOnly)
                                    .put("ENABLED", if (disabled) "FALSE" else "TRUE")
                                    .put(
                                        "HIDDEN",
                                        disabled || key == "hdmi_color" && hiddenColorLeaf ||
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
    fun steadyStatusSuppliesCachedButtonsAndOpeningThePickerChecksPortsAgain() {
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
        menu.finish(check, tv.inputColors(check.sources, check.previous))
        assertEquals(2, menu.options.count { it.id == "hdmi1" })
        selected = "hdmi3"
        val renamed = tv.inputs().map { if (it.id == selected) it.copy(customName = "Office") else it }
        val changed = checkNotNull(menu.observe("one", renamed))
        assertTrue(changed.previous.isEmpty())
        assertTrue(menu.options.all { it.uhd == null })
        menu.finish(changed, tv.inputColors(changed.sources, changed.previous))
        assertNull(menu.options.single { it.id == "hdmi1" }.uhd)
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
        menu.confirmed("hdmi1", InputColor(true, UhdColor.OFF))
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
    fun cachedUhdOnReturnsDirectlyFromSmartCastWithoutChangingColor() {
        val shown = tv.inputOptions().single { it.selected }
        assertEquals(UhdColor.ON, shown.uhd)
        selected = "cast"
        lockedOnCast = setOf("hdmi1")
        assertEquals(UhdColor.ON, tv.inputOptions().single { it.id == shown.id }.readOnlyUhd)
        val result = tv.selectInput(shown.id, shown.uhd)
        assertEquals(InputSelection(true, InputColor(true, UhdColor.ON)), result)
        assertEquals(R.string.input_applied, result.colorNotice(shown.label, UhdColor.ON).id)
        assertEquals("hdmi1", selected)
        assertEquals(listOf("current_input" to "HDMI1"), writes)
        assertEquals("On", colors["hdmi1"])
    }

    @Test
    fun destinationPermissionsApplyOnlyAfterTheRequestedHdmiPortIsActive() {
        selected = "cast"
        lockedOnCast = setOf("hdmi3")
        assertEquals(UhdColor.OFF, tv.inputOptions().single { it.id == "hdmi3" }.readOnlyUhd)
        val result = tv.selectInput("hdmi3", UhdColor.ON)
        assertEquals(InputSelection(true, InputColor(true, UhdColor.ON), colorChanged = true), result)
        assertEquals(listOf("current_input" to "HDMI3", "hdmi3" to "On"), writes)
    }

    @Test
    fun staleActionsStillSelectEnabledHdmiPortsWithoutWritingLockedOrMissingColor() {
        selected = "cast"
        readOnly += "hdmi3"
        val locked = tv.selectInput("hdmi3", UhdColor.ON)
        assertEquals(InputSelection(true, InputColor(false, UhdColor.OFF)), locked)
        assertEquals("Off", colors["hdmi3"])
        val missing = tv.selectInput("hdmi2", UhdColor.ON)
        assertEquals(InputSelection(true), missing)
        assertEquals(R.string.input_uhd_unavailable, missing.colorNotice("HDMI2", UhdColor.ON).id)
        assertEquals(InputSelection(true), tv.selectInput("hdmi5", UhdColor.ON))
        assertEquals(listOf("HDMI3", "HDMI2", "HDMI5").map { "current_input" to it }, writes)
    }

    @Test
    fun lateRepliesFromAnotherSourceCannotPutTheOldUhdChoicesBack() {
        val menu = HandsetInputs()
        val first = checkNotNull(menu.observe("one", tv.inputs()))
        val hdmi = tv.inputColors(first.sources)
        menu.finish(first, hdmi)
        val late = checkNotNull(menu.request())
        selected = "cast"
        lockedOnCast = setOf("hdmi1")
        val cast = checkNotNull(menu.observe("one", tv.inputs()))
        assertTrue(cast.previous.isEmpty())
        assertTrue(menu.options.all { it.uhd == null })
        val onCast = tv.inputColors(cast.sources)
        menu.finish(cast, onCast)
        menu.finish(late, hdmi)
        val single = menu.options.single { it.id == "hdmi1" }
        assertEquals(UhdColor.ON, single.readOnlyUhd)
        val reads = portReads
        assertTrue(tv.selectInput(single.id, single.uhd).selected)
        assertEquals(reads, portReads)
        assertEquals(listOf("current_input" to "HDMI1"), writes)
        val back = checkNotNull(menu.observe("one", tv.inputs()))
        assertTrue(back.previous.isEmpty())
        menu.finish(back, tv.inputColors(back.sources))
        assertEquals(UhdColor.ON, menu.options.single { it.selected }.uhd)
        assertNull(menu.observe("one", tv.inputs()))
    }

    @Test
    fun hiddenLeafAfterAnEditableMenuSkipsColorButARejectedWriteStillFails() {
        selected = "cast"
        hiddenColorLeaf = true
        assertEquals(InputSelection(true), tv.selectInput("hdmi3", UhdColor.ON))
        assertEquals(listOf("current_input" to "HDMI3"), writes)
        hiddenColorLeaf = false
        rejectColorWrite = true
        val failure = assertThrows(RemoteException::class.java) { tv.selectInput("hdmi3", UhdColor.ON) }
        assertEquals("BLOCKED", failure.result)
        assertEquals("Off", colors["hdmi3"])
        assertEquals(listOf("current_input" to "HDMI3", "hdmi3" to "On"), writes)
    }

    @Test
    fun sourceChangingDuringTheLastColorReadCancelsTheWrite() {
        switchOnColorLeaf = "cast"
        val error = assertThrows(IllegalStateException::class.java) { tv.selectInput("hdmi3", UhdColor.ON) }
        assertEquals(R.string.input_unconfirmed, error.userMessage().id)
        assertEquals("cast", selected)
        assertEquals(listOf("current_input" to "HDMI3"), writes)
        assertEquals("Off", colors["hdmi3"])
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
        val stale = tv.selectInput("hdmi1", UhdColor.OFF)
        assertEquals(InputSelection(true, InputColor(false, UhdColor.ON)), stale)
        val notice = stale.colorNotice(status.label, UhdColor.OFF)
        assertEquals(R.string.input_uhd_unchanged, notice.id)
        assertEquals(listOf(status.label, Guidance(R.string.device_power_on)), notice.arguments)
        assertTrue(writes.isEmpty())
        assertTrue(tv.selectInput("hdmi4").selected)
        assertEquals(listOf("current_input" to "HDMI4"), writes)
    }

    @Test
    fun selectsThenAppliesOnTheChosenPortAndSkipsRedundantWrites() {
        assertTrue(tv.selectInput("hdmi3", UhdColor.ON).colorChanged)
        assertEquals(listOf("current_input" to "HDMI3", "hdmi3" to "On"), writes)
        assertEquals(InputSelection(true, InputColor(true, UhdColor.ON)), tv.selectInput("hdmi3", UhdColor.ON))
        assertEquals(2, writes.size)
        assertTrue(tv.selectInput("hdmi3", UhdColor.OFF).colorChanged)
        assertEquals("hdmi3" to "Off", writes.last())
        assertEquals(UhdColor.OFF, tv.inputOptions().single { it.selected && it.id == "hdmi3" }.uhd)
        assertEquals("On", colors["hdmi1"])
    }

    @Test
    fun staleOptionsAndRejectedSwitchesCannotChangeAnotherPort() {
        tv.inputOptions()
        for (id in listOf("cast", "hdmi6", "../hdmi3", "hdmi8")) {
            assertThrows(IllegalStateException::class.java) { tv.selectInput(id, UhdColor.ON) }
        }
        assertTrue(writes.isEmpty())
        val before = portReads
        acceptInput = false
        assertFalse(tv.selectInput("hdmi3", UhdColor.ON).selected)
        assertEquals(before, portReads)
        assertEquals(listOf("current_input" to "HDMI3"), writes)
        assertEquals("Off", colors["hdmi3"])
    }

    @Test
    fun aPortCanHideColorWhenItBecomesActive() {
        hiddenAfterSelection = setOf("hdmi3")
        val offered = tv.inputOptions().filter { it.id == "hdmi3" }
        assertEquals(listOf(UhdColor.ON, UhdColor.OFF), offered.map { it.uhd })
        val result = tv.selectInput("hdmi3", UhdColor.ON)
        assertEquals(InputSelection(true, InputColor(false, UhdColor.OFF)), result)
        assertEquals("hdmi3", selected)
        assertEquals(listOf("current_input" to "HDMI3"), writes)
        val active = tv.inputOptions().single { it.selected }
        assertEquals(UhdColor.OFF, active.readOnlyUhd)
        assertNull(active.uhd)
        hiddenAfterSelection = emptySet()
        assertTrue(tv.selectInput("hdmi3", UhdColor.ON).colorChanged)
        assertEquals("hdmi3" to "On", writes.last())
    }

    @Test
    fun failedColorReadbackIsReportedAndRetryOnTheNowSelectedInputIsSafe() {
        acceptColor = false
        assertThrows(IllegalArgumentException::class.java) { tv.selectInput("hdmi3", UhdColor.ON) }
        assertEquals("hdmi3", selected)
        assertEquals("Off", colors["hdmi3"])
        acceptColor = true
        assertTrue(tv.selectInput("hdmi3", UhdColor.ON).colorChanged)
        assertEquals(1, writes.count { it.first == "current_input" })
    }
}
