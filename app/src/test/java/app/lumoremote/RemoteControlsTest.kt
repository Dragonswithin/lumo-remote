/**
 * Tests device contracts with in-memory firmware replies on the JVM. No files or network are used.
 * JUnit reports assertion failures.
 */
package app.lumoremote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RemoteControlsTest {
    private val peer = Endpoint("192.0.2.24", 7345, "pinned", "token")

    private fun mock(handler: (String, String, JSONObject?) -> JSONObject) =
        Device(
            DeviceTransport { endpoint, method, path, body ->
                assertEquals(peer, endpoint)
                DeviceReply(handler(method, path, body), "pinned")
            },
            peer,
        )

    private fun listing(vararg items: JSONObject) = json("ITEMS" to JSONArray(items.toList()))

    @Test
    fun liveDisabledColorSpaceKeepsChoicesButNeverWritesUntilBothResponsesAllowEditing() {
        val path = "picture/more_picture"
        val name = "color_space"
        var listDisabled = true
        var leafDisabled = true
        var color = "Auto"
        var writes = 0
        val menu =
            Menus(
                mock { method, url, body ->
                    val item = json("CNAME" to name, "TYPE" to "T_LIST_V1")
                    val leaf = url.endsWith("/$name")
                    if (method == "PUT") {
                        assertFalse(listDisabled || leafDisabled)
                        assertTrue(leaf)
                        color = body!!.getString("VALUE")
                        writes++
                    }
                    if (url.startsWith("/menu_native/static/"))
                        item.put("ELEMENTS", JSONArray(listOf("Auto", "YCbCr", "RGB")))
                    else {
                        item.put("VALUE", color).put("HASHVAL", 14)
                        if (if (leaf) leafDisabled else listDisabled) item.put("ENABLED", "FALSE")
                    }
                    listing(item)
                },
                "tv",
            )
        val control = menu.browse(path).single()
        assertEquals("Auto", control.value)
        assertEquals(listOf("Auto", "YCbCr", "RGB"), control.choices)
        assertFalse(control.enabled)
        assertNotNull(control.inputError("RGB"))
        assertThrows(IllegalArgumentException::class.java) { menu.change(path, name, "RGB") }
        listDisabled = false
        assertTrue(menu.browse(path).single().enabled)
        assertThrows(IllegalArgumentException::class.java) { menu.change(path, name, "RGB") }
        assertEquals(0, writes)
        leafDisabled = false
        assertEquals("RGB", menu.change(path, name, "RGB"))
        assertEquals(1, writes)
    }

    @Test
    fun tvWritesRequireAnExplicitOnReply() {
        var reply = listing(json("CNAME" to "power_mode", "VALUE" to 1))
        val tv = mock { method, path, _ ->
            assertEquals("GET", method)
            assertEquals("/state/device/power_mode", path)
            reply
        }
        tv.requirePower()
        reply = listing(json("CNAME" to "power_mode", "VALUE" to 0))
        assertThrows(IllegalStateException::class.java) { tv.requirePower() }
        for (invalid in listOf(listing(), listing(json("CNAME" to "power_mode", "VALUE" to 7)))) {
            reply = invalid
            assertThrows(IllegalStateException::class.java) { tv.requirePower() }
        }
        val unreachable = mock { _, _, _ -> throw java.net.SocketTimeoutException() }
        assertThrows(java.net.SocketTimeoutException::class.java) { unreachable.requirePower() }
    }

    @Test
    fun mobileDevicesUseFirmwareNamesAndMarkOnlyTheMatchingPhone() {
        val records =
            JSONArray()
                .put(json("DEVICE ID" to "other", "DEVICE NAME" to "Lumo Remote"))
                .put(json("DEVICE ID" to "current", "DEVICE NAME" to "Lumo Remote"))
        val menu =
            Menus(
                mock { method, path, _ ->
                    assertEquals("GET", method)
                    assertEquals("/menu_native/dynamic/tv_settings/system/mobile_devices", path)
                    listing(
                        json("TYPE" to "T_LIST_PAIRED_DEVICES_V1", "VALUE" to records),
                        json("TYPE" to "T_ACTION_V1"),
                    )
                },
                "tv",
            )
        val phones = menu.mobileDevices("current")
        assertEquals(listOf("Lumo Remote", "Lumo Remote"), phones.map { it.label })
        assertEquals(
            listOf(R.string.mobile_paired, R.string.mobile_current),
            phones.map { it.valueLabel },
        )
        assertTrue(phones.all { it.kind == ControlKind.INFO && !it.enabled })
        records.remove(1)
        records.remove(0)
        assertTrue(menu.mobileDevices("current").isEmpty())
    }

    @Test
    fun inputChangesUseTheFirmwareNameAndRequireSelectionOnReadback() {
        var selected = false
        var accept = false
        val tv = mock { method, path, body ->
            when (path) {
                INPUT + "s" ->
                    listing(
                        json(
                            "VALUE" to
                                JSONArray()
                                    .put(
                                        json(
                                            "CNAME" to "hdmi1",
                                            "NAME" to "HDMI-1",
                                            "CUSTOM_NAME" to "Console",
                                            "ENABLED" to true,
                                            "SELECTED" to selected,
                                        )
                                    )
                        )
                    )
                INPUT -> {
                    if (method == "PUT") {
                        assertEquals("HDMI-1", body!!.getString("VALUE"))
                        assertEquals(83, body.getInt("HASHVAL"))
                        selected = accept
                    }
                    listing(json("HASHVAL" to 83))
                }
                else -> error("Unexpected fixture request")
            }
        }
        assertEquals("Console", tv.inputs().single().label)
        assertThrows(IllegalStateException::class.java) { tv.selectInput("Console") }
        assertFalse(tv.selectInput("hdmi1"))
        accept = true
        assertTrue(tv.selectInput("hdmi1"))
    }

    @Test
    fun changingAddressReusesIdAndPreservesPrivateSettings() {
        val state = json("devices" to JSONArray())
        val saved =
            json(
                "host" to peer.host,
                "auth" to peer.auth,
                "pin" to peer.pin,
                "serial" to "unit",
                "model" to "Test display",
                "privacy_setup" to json("Viewing Data" to "private"),
            )
        val id = remember(state, "tv", saved)
        val moved = saved.fields("serial", "pin", "auth").put("host", "192.0.2.25")
        assertEquals(id, remember(state, "tv", moved))
        val public = publicDevices(state).devices.single()
        val report = checkNotNull(public.privacy)
        assertEquals(1, report.checked)
        assertEquals(1, report.confirmed)
        assertTrue(report.hasUnknown)
        assertFalse(public.toString().contains(peer.auth!!))
        assertFalse(public.toString().contains(peer.pin!!))
        assertThrows(IllegalArgumentException::class.java) {
            remember(state, "tv", moved.copyJson().put("pin", "different"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            remember(state, "tv", moved.copyJson().put("serial", "different"))
        }
        val bar =
            remember(state, "soundbar", json("host" to peer.host, "pin" to "bar", "model" to "SB"))
        selectDevice(state, "all")
        removeDevice(state, id)
        assertEquals(bar, state.getString("selected"))
        assertThrows(IllegalArgumentException::class.java) { selectDevice(state, "all") }
        removeDevice(state, bar)
        assertTrue(state.isNull("selected"))
    }

    @Test
    fun staticDefaultsWithoutLiveValuesCannotConfirmPrivacy() {
        val tv = mock { method, path, _ ->
            assertEquals("GET", method)
            val admin = !path.endsWith("/advertising")
            val values = privacyControls.filter { (it.name == "smart_interactivity") == admin }
            listing(
                *values
                    .map { control ->
                        json(
                                "CNAME" to control.name,
                                "TYPE" to "T_LIST_V1",
                                "ELEMENTS" to JSONArray(listOf("On", "Off")),
                            )
                            .apply {
                                if (path.startsWith("/menu_native/static/"))
                                    put("VALUE", control.privateValue)
                            }
                    }
                    .toTypedArray()
            )
        }
        val controls = Menus(tv, "tv").privacy().readings
        assertEquals(List(3) { PrivacyState.UNVERIFIED }, controls.map { it.state })
        assertTrue(controls.all { it.value == null })
    }

    @Test
    fun privacyOffersResetOnlyForConfirmedAcceptanceAndAnAvailableResetAction() {
        val reset = json("CNAME" to "factory_reset", "TYPE" to "T_ACTION_V1")
        val tv = mock { method, path, body ->
            assertEquals("GET", method)
            assertNull(body)
            if (path.endsWith("/reset_and_admin")) listing(reset) else listing()
        }
        val menu = Menus(tv, "tv")
        val accepted = menu.privacy(terms = TvTerms.ACCEPTED)
        assertTrue(accepted.canClearTerms)
        assertEquals(privacyControls, accepted.readings.map { it.control })
        assertFalse(menu.privacy(terms = TvTerms.PENDING).canClearTerms)
        assertFalse(menu.privacy(terms = TvTerms.UNKNOWN).canClearTerms)
        for ((key, value) in listOf("READONLY" to true, "HIDDEN" to true, "ENABLED" to false)) {
            reset.put(key, value)
            assertFalse(key, menu.privacy(terms = TvTerms.ACCEPTED).canClearTerms)
            reset.remove(key)
        }
        reset.put("TYPE", "T_MENU_V1")
        assertFalse(menu.privacy(terms = TvTerms.ACCEPTED).canClearTerms)
        reset.remove("CNAME")
        assertFalse(menu.privacy(terms = TvTerms.ACCEPTED).canClearTerms)
    }

    @Test
    fun privacyWritesAreIndependentlyVerifiedWithFreshLeafHashes() {
        var viewing = "On"
        val written = mutableListOf<String>()
        val tv = mock { method, path, body ->
            if (path == "/state/device/power_mode")
                listing(json("CNAME" to "power_mode", "VALUE" to 1))
            else {
                val ad = path.contains("advertising")
                val name = if (ad) "limit_ad_tracking" else "smart_interactivity"
                val leaf = path.endsWith("/" + name)
                if (method == "PUT") {
                    assertEquals(91, body!!.getInt("HASHVAL"))
                    written.add(name)
                    if (!ad) viewing = body.getString("VALUE")
                }
                listing(
                    json(
                        "CNAME" to name,
                        "TYPE" to "T_LIST_V1",
                        "ELEMENTS" to JSONArray(listOf("Off", "On")),
                        "VALUE" to if (ad) "Off" else viewing,
                        "HASHVAL" to if (leaf) 91 else 23,
                    )
                )
            }
        }
        val summary = tv.privacyDefaults()
        assertEquals(listOf("smart_interactivity", "limit_ad_tracking"), written)
        assertEquals("private", summary.getString("Viewing Data"))
        assertEquals("unverified", summary.getString("Limit Ad Tracking"))
        assertEquals("unavailable", summary.getString("Ad Replacement"))
        val result = summary.savedPrivacy()
        assertEquals(1, result.checked)
        assertEquals(1, result.confirmed)
        assertTrue(result.hasUnknown)
    }

    @Test
    fun privacyReportsDistinguishUnconfirmedUnsupportedAndShared() {
        val absent = json().savedPrivacy()
        assertEquals(0, absent.checked)
        assertTrue(absent.hasUnknown)
        val data = json()
        for (control in privacyControls) data.put(control.savedKey, "unavailable")
        val unsupported = data.savedPrivacy()
        assertEquals(0, unsupported.checked)
        assertFalse(unsupported.hasUnknown)
        data.put("Viewing Data", "shared").put("Ad Replacement", "private")
        val verified = data.savedPrivacy()
        assertEquals(1, verified.confirmed)
        assertEquals(2, verified.checked)
        assertFalse(verified.hasUnknown)
        data
            .put("Limit Ad Tracking", "unknown firmware value")
            .put("Unexpected saved key", "private")
        val partial = data.savedPrivacy()
        assertTrue(partial.hasUnknown)
        assertEquals(1, partial.confirmed)
        assertEquals(2, partial.checked)
        assertEquals(3, partial.states.size)
    }

    @Test
    fun tvInStandbyGetsNoPrivacyWrites() {
        val tv = mock { method, path, _ ->
            assertEquals("GET", method)
            assertEquals("/state/device/power_mode", path)
            listing(json("CNAME" to "power_mode", "VALUE" to 0))
        }
        val summary = tv.privacyDefaults()
        assertTrue(summary.keys().asSequence().all { summary.string(it) == "unverified" })
        assertEquals(3, summary.length())
    }

    @Test
    fun remoteEditsKeepBackspacesAndTextInOrder() {
        val chunks = mutableListOf<List<Int>>()
        val tv = mock { method, path, body ->
            assertEquals("PUT", method)
            assertEquals("/key_command/", path)
            chunks.add(
                body!!.rows("KEYLIST").map {
                    assertEquals(0, it.getInt("CODESET"))
                    assertEquals("KEYPRESS", it.getString("ACTION"))
                    it.getInt("CODE")
                }
            )
            json()
        }
        val text = "abcdefghijklmnopqr"
        tv.type(text, 2)
        assertEquals(listOf(16, 4), chunks.map { it.size })
        assertEquals(listOf(8, 8) + text.map { it.code }, chunks.flatten())
        assertNull(typingError("q".repeat(200)))
        for (invalid in listOf("A☀B", "café", "two\nlines", "q".repeat(201))) {
            assertNotNull(typingError(invalid))
            assertThrows(IllegalArgumentException::class.java) { tv.type(invalid) }
        }
        assertEquals(2, chunks.size)
        assertThrows(IllegalArgumentException::class.java) { tv.type("", 201) }
    }

    @Test
    fun parsesOnlyUsCatalogAndGenericChipsetLaunches() {
        fun row(id: Int, country: String) =
            json("id" to id, "name" to "Sample $id", "country" to JSONArray(listOf(country)))
        fun available(id: Int, payload: String, chipset: String = "*") =
            json(
                "id" to id,
                "chipsets" to json(chipset to JSONArray().put(json("app_type_payload" to payload))),
            )
        val launch = json("NAME_SPACE" to 2, "APP_ID" to "1", "MESSAGE" to null)
        val names = JSONArray(listOf(row(1, "USA"), row(2, "GBR"), row(3, "*"), row(4, "USA")))
        val launches =
            JSONArray(
                listOf(
                    available(1, launch.toString()),
                    available(2, launch.toString()),
                    available(3, "bad JSON"),
                    available(4, launch.toString(), "special"),
                )
            )
        val apps = parseCatalog(names, launches)
        assertEquals(listOf("1"), apps.keys.toList())
        val shortcut =
            json(
                "id" to "theater",
                "name" to "Theater",
                "url" to "https://example.org/player/index.html",
                "opens" to "tv",
            )
        val launchable = launchable(apps, json("custom_apps" to JSONArray().put(shortcut)))
        assertEquals("1", identifyApp(launch.copyJson().put("NAME_SPACE", 4), launchable))
        assertEquals(
            "theater",
            identifyApp(
                json(
                    "NAME_SPACE" to 4,
                    "APP_ID" to "17",
                    "MESSAGE" to "https://example.org/player/changed.html#play",
                ),
                launchable,
            ),
        )
    }

    @Test
    fun legacyPinsAndOfflineCatalogPinsSurviveEditing() {
        val state =
            json(
                "shortcuts" to
                    JSONArray(
                        listOf(
                            json(
                                "type" to "link",
                                "label" to "My site",
                                "url" to "https://example.org",
                            ),
                            json("type" to "app", "app" to "599", "label" to "Offline"),
                        )
                    )
            )
        val file = MemoryFile().apply { replace(state.toString().toByteArray()) }
        val migrated = DeviceStore(file, { "fixture" }, { null }, {}).snapshot()
        val seen = shortcuts(migrated)
        val id = seen.pins.first().app
        assertTrue(seen.custom.any { it.id == id && it.url == "https://example.org" })
        assertEquals(seen, saveShortcuts(migrated, seen, emptySet()))
        assertEquals("app", migrated.rows("shortcuts").first().string("type"))
    }

    @Test
    fun deviceActionsRequireExactConfirmationAndFreshFirmwareMetadata() {
        var writes = 0
        val tv = mock { method, path, body ->
            assertTrue(path.endsWith("/factory_reset"))
            if (method == "PUT") {
                assertEquals("ACTION", body!!.string("REQUEST"))
                assertEquals(74, body.getInt("HASHVAL"))
                writes++
            }
            listing(
                json(
                    "CNAME" to "factory_reset",
                    "TYPE" to "T_ACTION_V1",
                    "HASHVAL" to 74,
                    "VALUE" to "T_ACTION_V1",
                )
            )
        }
        val menu = Menus(tv, "tv")
        assertThrows(IllegalArgumentException::class.java) {
            menu.action("system/reset_and_admin", "factory_reset")
        }
        assertThrows(IllegalArgumentException::class.java) {
            menu.action("system/reset_and_admin", "another_action")
        }
        assertThrows(IllegalArgumentException::class.java) {
            menu.change("network", "current_access_point", "example")
        }
        assertEquals(0, writes)
        assertTrue(menu.action("system/reset_and_admin", "factory_reset", "RESET"))

        assertEquals(1, writes)
    }

    @Test
    fun pictureActionsUseTheExactModeNameAndConfirmReadback() {
        var current = "Custom*"
        val tv = mock { method, path, body ->
            when {
                path == INFO ->
                    listing(
                        json(
                            "VALUE" to json("SYSTEM_PICTURE_MODES" to JSONArray(listOf("Standard")))
                        )
                    )
                path.endsWith("/picture_mode") ->
                    listing(
                        json(
                            "VALUE" to current,
                            "ELEMENTS" to
                                JSONArray(
                                    if (current.startsWith("Custom")) listOf("Standard", current)
                                    else listOf("Standard")
                                ),
                        )
                    )
                path.endsWith("/delete_picture_mode") -> {
                    if (method == "PUT") {
                        assertEquals("Custom*", body!!.string("VALUE"))
                        current = "Standard"
                    }
                    listing(
                        json(
                            "CNAME" to "delete_picture_mode",
                            "TYPE" to "T_ACTION_V1",
                            "HASHVAL" to 12,
                        )
                    )
                }
                else -> error(path)
            }
        }
        val picture = PictureModes(tv)
        val result = picture.action("delete_picture_mode")
        assertEquals("Standard", result)
        assertThrows(IllegalArgumentException::class.java) { picture.action("delete_picture_mode") }
    }
}
