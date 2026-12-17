/**
 * Exercises input visibility, switching, per-port UHD edits and app detection against in-memory
 * firmware. JVM assertions check replies synchronously without disk, network or persistent state.
 */
package app.lumoremote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TvInputsTest {
    private val colors = mutableMapOf("hdmi1" to "On", "hdmi3" to "Off", "hdmi4" to "Off")
    private val visibility = mutableMapOf<String, Any>()
    private val writes = mutableListOf<Pair<String, String>>()
    private var selected = "hdmi1"
    private var locked = emptySet<String>()
    private var lockedOnCast = emptySet<String>()
    private var hiddenAfterSelection = emptySet<String>()
    private var hiddenColorLeaf = false
    private var rejectColorWrite = false
    private val readOnly = setOf("hdmi4")
    private var acceptInput = true
    private var acceptColor = true
    private var appReads = 0
    private var inputReads = 0
    private var currentReads = 0
    private var currentName: String? = null
    private var portReads = 0

    private fun options(inputs: List<TvInput> = tv.inputs()) =
        TvState(inputs, null, "", null, null).handsetOptions(appsAvailable = false)

    @Test
    fun wallpaperIsAdjacentToSmartCastAndOnlyBackdropSelectsIt() {
        val cast = TvInput("cast", "SmartCast", "", true, true)
        val physical = listOf(cast, TvInput("hdmi2", "HDMI-2", "", true, false))
        val home = TvState(physical, null, "SmartCast", null, null)
        assertEquals(listOf("SmartCast", "HDMI-2"), home.handsetOptions(false).map { it.label })
        val buttons = home.handsetOptions(true)
        assertEquals("SmartCast", buttons.single { it.selected }.label)
        assertEquals(listOf("SmartCast", "Chromecast"), inputRows(buttons) { it.id }.first().map { it.label })
        val caps = listOf(cast.copy(name = "SMARTCAST"))
        val pair = home.copy(inputs = caps).handsetOptions(true)
        assertEquals(listOf("SMARTCAST", "CHROMECAST"), pair.map { it.label })
        val idle = home.copy(foregroundApp = "0/$CAST_BACKDROP")
        val chosen = idle.handsetOptions(true).single { it.selected }
        assertTrue(chosen.wallpaper)
        assertEquals("Chromecast", chosen.label)
        assertTrue(idle.copy(inputs = listOf(cast.copy(enabled = false))).handsetOptions(true).isEmpty())
        val native = physical + cast.copy(id = "chromecast", name = "Chromecast", selected = false)
        assertEquals(options(native), home.copy(inputs = native).handsetOptions(true))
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
                                        ).put("VISIBLE", visibility[it])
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
                        input == "hdmi2" -> listing()
                        input in colors -> {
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
    fun refreshingThePickerHidesEnabledPortsAndRestoresThemWithoutReadingPortMenus() {
        val original = options()
        visibility["hdmi1"] = true
        visibility["hdmi2"] = false
        visibility["hdmi3"] = "FALSE"
        visibility["hdmi4"] = JSONObject.NULL
        visibility["hdmi6"] = true
        val refreshed = tv.currentInputs(null)
        assertEquals(listOf("Console", "HDMI4", "HDMI5", "CAST"), options(refreshed).map { it.label })
        assertEquals("hdmi1", options(refreshed).single { it.selected }.id)
        assertEquals(2, inputReads)
        visibility["hdmi2"] = true
        visibility["hdmi3"] = "TRUE"
        assertEquals(original, options(tv.currentInputs(null)))
        assertEquals(0, portReads)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun hiddenActiveInputKeepsItsLabelSignalAndAccessToSettingsButHasNoButton() {
        visibility["hdmi1"] = false
        val input = tv.inputs().single { it.selected }
        val state = TvState(listOf(input), null, "", null, null)
        assertTrue(state.hasInputs)
        assertEquals("Console", state.selected?.label)
        assertNotNull(HandsetSignal { 0L }.observe(state.selected))
        assertTrue(state.handsetOptions(true).isEmpty())
        selected = "cast"
        visibility["cast"] = false
        val cast = state.copy(inputs = tv.inputs(), foregroundApp = "0/$CAST_BACKDROP")
        assertTrue(cast.smartCast)
        assertFalse(cast.handsetOptions(true).any { it.id == "cast" || it.wallpaper })
    }

    @Test
    fun staleButtonCannotSwitchToAnInputHiddenSinceThePickerOpened() {
        val button = options().single { it.id == "hdmi2" }
        visibility[button.id] = false
        assertThrows(IllegalStateException::class.java) { tv.selectInput(button.id) }
        assertEquals(0, currentReads)
        assertTrue(writes.isEmpty())
    }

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
    fun eachPortHasOnePlainButtonRegardlessOfUhdSupportOrPermissions() {
        val before = options()
        assertEquals(
            listOf("Console (hdmi1)", "HDMI2", "Console (hdmi3)", "HDMI4", "HDMI5", "CAST"),
            before.map { it.label },
        )
        assertEquals("hdmi1", before.single { it.selected }.id)
        locked = colors.keys
        assertEquals(before, options())
        colors["hdmi1"] = "Off"
        assertEquals(before, options())
        assertEquals(0, portReads)
        assertTrue(writes.isEmpty())
    }

    @Test
    fun duplicateIdsDoNotDuplicateButtonsAndFreshNamesFollowTheSource() {
        val first = tv.inputs()
        assertEquals(options(first), options(first + first.single { it.id == "hdmi3" }))
        selected = "hdmi3"
        val renamed = tv.inputs().map { if (it.id == selected) it.copy(customName = "Office") else it }
        assertEquals("Office", options(renamed).single { it.selected }.label)
        assertFalse(options(renamed.filterNot { it.id == "hdmi1" }).any { it.id == "hdmi1" })
        assertEquals(0, portReads)
    }

    @Test
    fun smartCastReturnsToHdmiDirectlyWithoutReadingOrWritingAnyColorMenu() {
        selected = "cast"
        lockedOnCast = setOf("hdmi1")
        hiddenAfterSelection = setOf("hdmi1")
        val button = options().single { it.id == "hdmi1" }
        assertTrue(tv.selectInput(button.id))
        assertEquals(button.id, selected)
        assertEquals(button.id, options().single { it.selected }.id)
        assertEquals(listOf("current_input" to "HDMI1"), writes)
        assertEquals("On", colors["hdmi1"])
        assertEquals(0, portReads)
    }

    @Test
    fun everySourceSelectionLeavesAllPortSettingsAlone() {
        val original = colors.toMap()
        for (button in options()) {
            assertTrue(tv.selectInput(button.id))
            assertEquals(button.id, selected)
            assertEquals(original, colors)
        }
        assertEquals(0, portReads)
        assertEquals(6, writes.size)
        assertTrue(writes.all { it.first == "current_input" })
    }

    @Test
    fun rejectsInvalidDisabledOrUnconfirmedInputsWithoutRetriesOrColorCommands() {
        for (id in listOf("", "airplay", "hdmi6", "../hdmi3", "hdmi8", "Console")) {
            assertThrows(IllegalStateException::class.java) { tv.selectInput(id) }
        }
        assertTrue(writes.isEmpty())
        acceptInput = false
        assertFalse(tv.selectInput("hdmi3"))
        assertEquals(listOf("current_input" to "HDMI3"), writes)
        assertEquals(0, portReads)
    }

    @Test
    fun manualUhdIsInThePortMenuAndUsesOnlyTheLiveValue() {
        val menus = Menus(tv, "tv")
        fun port(id: String) = menuEntries(WifiDevice.TV, "tv-menu/devices/$id", "devices/$id") { menus.browse(it) }
        val color = port("hdmi1").single()
        assertEquals("devices/hdmi1", color.folder)
        assertEquals("hdmi_color", color.entry.name)
        assertEquals(listOf("Off", "On"), color.entry.choices)
        assertEquals("On", color.entry.value)
        assertTrue(color.entry.enabled)
        assertEquals(R.string.help_hdmi_color, settingHelp("tv", color.folder, color.entry.name))
        assertTrue(port("hdmi2").isEmpty())
        val static = json("TYPE" to "T_LIST_V1", "ELEMENTS" to JSONArray(listOf("Off", "On")), "VALUE" to "Off")
        val missing = AdvertisedSetting(static, json("CNAME" to "hdmi_color", "HASHVAL" to 1))
        assertNull(menus.describe(color.folder, color.entry.name, missing))
        assertTrue(writes.isEmpty())
    }

    @Test
    fun onlyTheExplicitPortSettingCanEditUhdAndItNeverSwitchesSources() {
        val menus = Menus(tv, "tv")
        val active = selected
        repeat(2) { assertEquals("On", menus.change("devices/hdmi3", "hdmi_color", "On")) }
        assertEquals(listOf("hdmi3" to "On"), writes)
        assertEquals(active, selected)
        assertEquals("On", colors["hdmi1"])
        assertEquals("On", colors["hdmi3"])
        assertThrows(IllegalStateException::class.java) { menus.change("devices/hdmi3", "hdmi_color", "Auto") }
        assertEquals(1, writes.size)
    }

    @Test
    fun manualControlHonorsDisabledReadOnlyAndHiddenPorts() {
        val menus = Menus(tv, "tv")
        locked = setOf("hdmi1")
        hiddenAfterSelection = setOf("hdmi3")
        selected = "hdmi3"
        for (id in listOf("hdmi1", "hdmi3", "hdmi4")) {
            val field = menus.browse("devices/$id").single { it.name == "hdmi_color" }
            assertFalse(field.enabled)
            assertEquals(colors[id], field.value)
            assertThrows(IllegalArgumentException::class.java) { menus.change("devices/$id", "hdmi_color", "On") }
        }
        assertTrue(writes.isEmpty())
    }

    @Test
    fun individualSettingCanBecomeLockedAfterOpeningPortSettings() {
        val menus = Menus(tv, "tv")
        val folder = "devices/hdmi3"
        val offered = menus.items(folder).getValue("hdmi_color")
        hiddenColorLeaf = true
        assertThrows(IllegalArgumentException::class.java) { menus.change(folder, "hdmi_color", "On", offered) }
        assertTrue(writes.isEmpty())
        assertEquals("Off", colors["hdmi3"])
    }

    @Test
    fun rejectedOrUnconfirmedManualChangesDoNotSwitchOrRetry() {
        val menus = Menus(tv, "tv")
        rejectColorWrite = true
        assertThrows(RemoteException::class.java) { menus.change("devices/hdmi3", "hdmi_color", "On") }
        rejectColorWrite = false
        acceptColor = false
        val failure = assertThrows(IllegalArgumentException::class.java) {
            menus.change("devices/hdmi3", "hdmi_color", "On")
        }
        assertEquals(R.string.issue_readback_failed, failure.userMessage().id)
        assertEquals(listOf("hdmi3" to "On", "hdmi3" to "On"), writes)
        assertEquals("Off", colors["hdmi3"])
        assertEquals("hdmi1", selected)
    }
}
