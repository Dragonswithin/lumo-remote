/**
 * Checks live setting metadata, membership, validation and readback on a JVM worker. The fake
 * transport has no disk or LAN access. Unexpected requests, targets or values fail the test.
 */
package app.lumoremote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SettingCapabilitiesTest {
    private class Fixture(kind: String, val path: String, type: String, var value: Any) : DeviceTransport {
        private val root = if (kind == "tv") "tv_settings" else "audio_settings"
        private val peer = Endpoint("example", 0, "pin")
        val menu = Menus(Device(this, peer), kind)
        val folder = path.substringBeforeLast('/')
        val name = path.substringAfterLast('/')
        val row = json("CNAME" to name, "TYPE" to type)
        val leaf = JSONObject()
        var accepted = true
        val requests = mutableListOf<JSONObject>()

        fun control() = menu.browse(folder).singleOrNull()

        fun change(target: String) = menu.change(folder, name, target)

        override fun exchange(device: Endpoint, method: String, path: String, body: JSONObject?): DeviceReply {
            assertEquals(peer, device)
            val endpoint = "/menu_native/dynamic/$root/${this.path}"
            val direct = path == endpoint
            val item = row.copyJson()
            if (method == "PUT") {
                assertEquals(endpoint, path)
                assertEquals(24, body!!.getInt("HASHVAL"))
                requests += body
                if (accepted) value = body.get("VALUE")
            } else assertEquals("GET", method)
            when (path) {
                "/menu_native/static/$root/$folder" -> item.put("VALUE", "static")
                "/menu_native/dynamic/$root/$folder", endpoint -> {
                    item.put("VALUE", value).put("HASHVAL", if (direct) 24 else 3)
                    if (direct) item.merge(leaf)
                }
                else -> error("Unexpected path")
            }
            return DeviceReply(json("ITEMS" to JSONArray().put(item)), "pin")
        }
    }

    @Test
    fun nameChangesRequireTheMatchingKindFieldAndTypeAndPreserveThePhysicalIdentity() {
        for (kind in WifiDevice.entries) {
            val names = if (kind == WifiDevice.TV) listOf("system/cast_name", "cast/device_name")
                else listOf("cast/device_name", "cast/receiver_name")
            for (path in names) {
                val type = if (path.startsWith("system")) "T_TEXT_ENTRY_V1" else "T_STRING_V1"
                val f = Fixture(kind.kind, path, type, "Den")
                val entry = checkNotNull(f.control())
                assertEquals(ControlKind.TEXT, entry.kind)
                assertEquals("Den", entry.value)
                assertEquals(R.string.confirm_device_name, entry.confirm)
                assertNull(SavedSetting.from(kind, f.folder, entry))
                assertNull(entry.inputError("Studio"))
                assertEquals("Den", f.change("Den"))
                for (bad in listOf("  ", "x".repeat(25), "a\nb", "a\u200db")) {
                    assertNotNull(entry.inputError(bad))
                    assertThrows(IllegalArgumentException::class.java) { f.change(bad) }
                }
                assertTrue(f.requests.isEmpty())
                assertEquals("Studio", f.change(" Studio "))
                assertEquals("MODIFY", f.requests.single().string("REQUEST"))
                assertEquals("Studio", f.value)
                assertEquals("Studio", f.control()?.value)
                f.accepted = false
                assertThrows(IllegalArgumentException::class.java) { f.change("Den") }
                assertEquals(2, f.requests.size)
            }
        }
    }

    @Test
    fun alternateCastFieldsServiceDataAndStaleNamesRemainProtected() {
        for (path in listOf("cast/tos_accepted", "cast/serial_device_id", "cast/google_privacy_policy",
            "cast/soft_ap_mode", "system/system_information/uli_information/reg", "network/manual_setup_info/dhcp")
        ) {
            val f = Fixture("soundbar", path, "T_LIST_V1", "Off")
            f.row.put("ELEMENTS", JSONArray(listOf("On", "Off")))
            assertTrue(f.control()!!.fixed)
            assertThrows(IllegalArgumentException::class.java) { f.change("On") }
            assertTrue(f.requests.isEmpty())
        }
        val wrongKind = Fixture("tv", "cast/receiver_name", "T_STRING_V1", "Old")
        assertEquals(ControlKind.INFO, wrongKind.control()?.kind)
        assertThrows(IllegalArgumentException::class.java) { wrongKind.change("New") }
        val f = Fixture("tv", "system/cast_name", "T_TEXT_ENTRY_V1", "Old")
        for ((key, value) in listOf("ENABLED" to false, "READONLY" to 1, "TYPE" to "T_PIN_V1",
            "CNAME" to "system_pin", "VALUE" to JSONArray(), "HASHVAL" to JSONObject.NULL)
        ) {
            f.leaf.put(key, value)
            assertThrows(IllegalArgumentException::class.java) { f.change("New") }
            f.leaf.remove(key)
        }
        f.row.put("READONLY", true)
        assertFalse(f.control()!!.enabled)
        assertThrows(IllegalArgumentException::class.java) { f.change("New") }
        assertTrue(f.requests.isEmpty())
    }

    @Test
    fun onlyLiveOnOffControlsBecomeSwitchesAndUseTheOriginalSpelling() {
        val f = Fixture("soundbar", "audio/truvolume", "T_LIST_V1", "off")
        f.row.put("ELEMENTS", JSONArray(listOf("ON", "OFF")))
        val control = f.control()!!
        assertEquals("OFF" to "ON", control.switchChoices())
        assertEquals("ON", f.change("On"))
        for (entry in listOf(
            control.copy(kind = ControlKind.INFO),
            control.copy(choices = listOf("On", "On")),
            control.copy(choices = listOf("Off", "Movie")),
            control.copy(value = "Unknown"),
            control.copy(choices = listOf("Off", "On", "Night")),
        )) assertNull(entry.switchChoices())
        f.row.put("ELEMENTS", JSONArray(listOf("Off", "On", "Night")))
        assertEquals("Night", f.change("Night"))
        f.leaf.put("ELEMENTS", JSONArray(listOf("On", "Off")))
        assertThrows(IllegalStateException::class.java) { f.change("Night") }
        assertEquals(2, f.requests.size)
    }

    @Test
    fun validateTheExactLeafAfterTheUserOpensAnOrdinaryInactiveMenu() {
        val f = Fixture("tv", "audio/equalizer/100_hz", "T_VALUE_ABS_V1", 0)
        f.row.put("MINIMUM", -10).put("MAXIMUM", 10).put("INCREMENT", 1)
        assertTrue(f.control()!!.enabled)
        assertEquals(-2, f.change("-2"))
        for ((key, value) in listOf("ENABLED" to 0, "READONLY" to true, "TYPE" to "T_ACTION_V1",
            "CNAME" to "other", "INCREMENT" to 0, "MINIMUM" to -1.5, "MAXIMUM" to Long.MAX_VALUE,
            "HASHVAL" to JSONObject.NULL, "VALUE" to JSONObject.NULL)
        ) {
            f.leaf.put(key, value)
            assertThrows(IllegalArgumentException::class.java) { f.change("-3") }
            f.leaf.remove(key)
        }
        f.leaf.put("INCREMENT", 2)
        assertThrows(IllegalArgumentException::class.java) { f.change("-3") }
        assertEquals(1, f.requests.size)
        assertFalse(writable(json("ENABLED" to "invalid")))
        assertFalse(writable(json("READONLY" to "unknown")))
        assertTrue(writable(json("ENABLED" to 1, "READONLY" to "0")))
    }

    @Test
    fun tvNamesUsePortMetadataAndDoNotFollowAChangedPortOrReadOnlyShortcut() {
        val f = Fixture("tv", "devices/hdmi1/name_input", "T_DEVICE_V1", json("NAME" to "", "METADATA" to "hdmi"))
        assertTrue(f.control()!!.enabled)
        assertEquals("Console", f.change("Console"))
        assertEquals("hdmi", f.requests.single().getJSONObject("VALUE").string("METADATA"))
        f.leaf.put("CNAME", "other")
        assertThrows(IllegalArgumentException::class.java) { f.change("New") }
        f.leaf.remove("CNAME")
        f.leaf.put("READONLY", true)
        assertThrows(IllegalArgumentException::class.java) { f.change("New") }
        assertEquals(1, f.requests.size)
    }

    @Test
    fun statusListsDisplayOnlyKnownFieldsWithoutCreatingAnyWritePath() {
        val results = JSONArray().put(json("DHCP" to "Connected", "secret" to "ignored"))
            .put(json("INTERNET" to "Offline", "LAN" to "x\nbad"))
        val network = Fixture("soundbar", "network/test_connection/test_connection_results",
            "T_TEST_CONNECTION_V1", results)
        assertEquals("DHCP · Connected\nInternet · Offline", network.control()?.value)
        network.value = JSONArray()
        assertEquals(R.string.no_test_results, network.control()?.valueLabel)
        val devices = JSONArray().put(json("OSD_NAME" to "Disc player")).put(json("DEVICE_NAME" to "Console"))
            .put(json("NAME" to "Receiver")).put(json("serial" to "ignored")).put(1).put("Streamer")
        val cec = Fixture("tv", "system/cec/device_discovery", "T_LIST_CEC_DEVICE_V1", devices)
        assertEquals("Disc player\nConsole\nReceiver\nStreamer", cec.control()?.value)
        cec.value = JSONArray()
        assertEquals(R.string.no_cec_devices, cec.control()?.valueLabel)
        for (fixture in listOf(cec, network)) {
            assertEquals(ControlKind.INFO, fixture.control()?.kind)
            assertThrows(IllegalArgumentException::class.java) { fixture.change("new") }
            assertTrue(fixture.requests.isEmpty())
        }
    }

    @Test
    fun pictureLockAndSystemPinStayOnTheTvEvenWhenTheMenuAllowsChanges() {
        for (path in listOf(EDIT_MODES, "picture", "picture/more_picture")) {
            val control = Fixture("tv", "$path/lock_unlock_picture_mode", "T_LIST_V1", "Off")
            control.row.put("ELEMENTS", JSONArray(listOf("Off", "On")))
            assertNull(control.control())
            assertThrows(IllegalArgumentException::class.java) { control.change("On") }
            assertTrue(control.requests.isEmpty())
            val entry = MenuEntry(PICTURE_LOCK, "Lock", true, ControlKind.CHOICE, "Off", choices = listOf("Off", "On"))
            assertNull(SavedSetting.from(WifiDevice.TV, path, entry))
        }
        val pin = Fixture("tv", "$TV_ADMIN/system_pin", "T_PIN_V1", "private")
        assertNull(pin.control())
        assertThrows(IllegalArgumentException::class.java) { pin.change("1234") }
        assertTrue(pin.requests.isEmpty())
    }

    @Test
    fun credentialsAreNeitherDisplayedNorEditableEvenIfListedAsOrdinaryChoices() {
        for (kind in WifiDevice.entries) {
            for (path in listOf("$TV_ADMIN/system_pin", "system/password", "network/set_wifi_password",
                "network/hidden_network_info/ssid")
            ) {
                val field = Fixture(kind.kind, path, "T_LIST_V1", "Example")
                field.row.put("ELEMENTS", JSONArray(listOf("Example", "Other")))
                assertNull(field.control())
                assertThrows(IllegalArgumentException::class.java) { field.change("Other") }
                assertTrue(field.requests.isEmpty())
            }
        }
    }

    @Test
    fun tvMenusKeepStaticFoldersButRequireLiveActionsAndRespectHiddenFlags() {
        val f = Fixture("tv", "timers/blank_screen", "T_ACTION_V1", 0)
        val folder = json("CNAME" to "timers", "TYPE" to "T_MENU_V1")
        val root = f.menu.browse("", mapOf("timers" to AdvertisedSetting(folder, null)))
        assertEquals("timers", root.single().path)
        val factoryOnly = mapOf(f.name to AdvertisedSetting(f.row, null))
        assertTrue(f.menu.browse(f.folder, factoryOnly).isEmpty())
        assertTrue(f.control()!!.enabled)
        for (hidden in listOf(true, 1, "TRUE", "unknown")) {
            f.row.put("HIDDEN", hidden)
            assertNull(f.control())
            assertThrows(IllegalArgumentException::class.java) { f.menu.action(f.folder, f.name) }
        }
        f.row.put("HIDDEN", "false")
        assertTrue(f.control()!!.enabled)
        f.leaf.put("HIDDEN", true)
        assertThrows(IllegalArgumentException::class.java) { f.menu.action(f.folder, f.name) }
        assertTrue(f.requests.isEmpty())
    }

    @Test
    fun aVisibleTimerCannotBeChangedAfterTheTvHidesIt() {
        val f = Fixture("tv", "timers/sleep_timer", "T_LIST_V1", "Off")
        f.row.put("ELEMENTS", JSONArray(listOf("Off", "30")))
        assertTrue(f.control()!!.enabled)
        f.leaf.put("HIDDEN", 1)
        assertThrows(IllegalArgumentException::class.java) { f.change("30") }
        f.row.put("HIDDEN", true)
        assertNull(f.control())
        assertTrue(f.requests.isEmpty())
    }

    @Test
    fun advertiserActionBelongsToTheTvAndRechecksTheDevice() {
        val tv = Fixture("tv", "$TV_ADS/$RESET_AD_ID", "T_ACTION_V1", "start")
        assertEquals(R.string.confirm_ad_reset, tv.control()?.confirm)
        assertTrue(tv.menu.action(TV_ADS, RESET_AD_ID))
        tv.leaf.put("READONLY", true)
        assertThrows(IllegalArgumentException::class.java) { tv.menu.action(TV_ADS, RESET_AD_ID) }
        val bar = Fixture("soundbar", "$TV_ADS/$RESET_AD_ID", "T_ACTION_V1", "start")
        assertNull(bar.control())
        assertThrows(IllegalArgumentException::class.java) { bar.menu.action(TV_ADS, RESET_AD_ID) }
        assertEquals(1, tv.requests.size)
        assertTrue(bar.requests.isEmpty())
    }

    @Test
    fun guidanceIsLimitedToActualLocksAndExplainsSignalDependentControls() {
        val entry = MenuEntry("backlight", "Level", false, ControlKind.RANGE)
        assertEquals(R.string.locked_backlight, entry.availabilityHint())
        assertEquals(R.string.locked_auto_brightness, entry.copy(name = "auto_brightness_control").availabilityHint())
        assertEquals(R.string.locked_processing, entry.copy(name = "reduce_judder").availabilityHint())
        assertEquals(R.string.locked_video_signal, entry.copy(name = "color_space").availabilityHint())
        assertEquals(R.string.locked_time, entry.copy(name = "timezone").availabilityHint())
        assertEquals(R.string.locked_lut, entry.copy(name = "lut_selection_cool").availabilityHint())
        assertEquals(R.string.locked_reset_mode, entry.copy(name = "reset_picture_mode").availabilityHint())
        assertEquals(R.string.locked_delete_mode, entry.copy(name = "delete_picture_mode").availabilityHint())
        assertEquals(R.string.locked_tuner_reset, entry.copy(name = RESET_TUNER).availabilityHint())
        assertEquals(R.string.no_setting_choices, entry.copy(kind = ControlKind.CHOICE).availabilityHint())
        assertEquals(R.string.setting_locked_now, entry.copy(name = "other").availabilityHint())
        assertNull(entry.copy(enabled = true).availabilityHint())
        assertNull(entry.copy(fixed = true).availabilityHint())
        assertNull(entry.copy(kind = ControlKind.INFO).availabilityHint())
    }

    @Test
    fun networkTestUsesOnlyTheChosenDevicesBuiltInActionAndRejectsLockedLeaves() {
        for (kind in WifiDevice.entries) for (key in listOf("test_connection", "retest")) {
            val f = Fixture(kind.kind, "network/test_connection/$key", "T_ACTION_V1", "start")
            assertEquals(R.string.confirm_network_test, f.control()?.confirm)
            assertTrue(f.menu.action(f.folder, f.name))
            assertEquals("ACTION", f.requests.single().string("REQUEST"))
            for ((field, value) in listOf("ENABLED" to "FALSE", "VALUE" to JSONObject.NULL,
                "HASHVAL" to JSONObject.NULL, "READONLY" to 1, "CNAME" to "other", "TYPE" to "T_MENU_V1")
            ) {
                f.leaf.put(field, value)
                assertThrows(IllegalArgumentException::class.java) { f.menu.action(f.folder, f.name) }
                f.leaf.remove(field)
            }
            assertFalse(f.menu.describe(f.folder, f.name, AdvertisedSetting(f.row, null))!!.enabled)
            assertThrows(IllegalArgumentException::class.java) { f.menu.action("system", "service_check") }
            assertEquals(1, f.requests.size)
        }
    }
}
