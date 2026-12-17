/**
 * Checks where firmware controls appear. The JVM reads the public inventories synchronously and
 * supplies sample values to the real menu decoder. No network or storage writes are allowed.
 * Unexpected controls, duplicates and missing paths fail the test.
 */
package app.lumoremote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SettingsPlacementTest {
    private class Inventory(val type: WifiDevice) {
        private val offline = DeviceTransport { _, _, _, _ -> error("Unexpected network access") }
        private val menu = Menus(Device(offline, Endpoint("192.0.2.1", 0)), type.kind)
        val folders = mutableMapOf<String, MutableList<MenuEntry>>()
        val inventory = mutableMapOf<String, String>()

        init {
            val source = checkNotNull(javaClass.getResourceAsStream("/${type.kind}.tsv"))
            val lines = source.bufferedReader().use { it.readLines() }.drop(1)
            assertEquals(if (type == WifiDevice.TV) 254 else 115, lines.size)
            for (line in lines) {
                val (path, title, wireType) = line.split('\t')
                assertNull("Duplicate reference path $path", inventory.put(path, wireType))
                val parent = path.substringBeforeLast('/', "")
                val name = path.substringAfterLast('/')
                val item = JSONObject()
                    .put("CNAME", name)
                    .put("NAME", title)
                    .put("TYPE", wireType)
                    .put("HASHVAL", 1)
                    .put("VALUE", "Example")
                when (wireType) {
                    "T_DEVICE_V1" -> item.put("VALUE", JSONObject().put("NAME", ""))
                    "T_VALUE_V1", "T_VALUE_ABS_V1" -> item.put("MINIMUM", 0).put("MAXIMUM", 10)
                        .put("INCREMENT", 1).put("VALUE", 1)
                    "T_LIST_V1", "T_LIST_X_V1" -> {
                        val switch = name in setOf("mute", "trusurround", "truvolume", "hdmi_color")
                        val options = if (switch) listOf("On", "Off") else listOf("Example")
                        item.put("ELEMENTS", JSONArray(options)).put("VALUE", options.first())
                    }
                }
                val row = menu.describe(parent, name, AdvertisedSetting(item, item)) ?: continue
                folders.getOrPut(parent) { mutableListOf() }.add(row)
            }
        }

        fun screen(
            path: String = "",
            page: String = listOf(type.menuRoot, path).filter(String::isNotEmpty).joinToString("/"),
        ) = menuEntries(type, page, path) { folders.getValue(it) }

        fun names(path: String = "", page: String? = null): Set<String> {
            val rows = if (page == null) screen(path) else screen(path, page)
            val names = rows.map { it.entry.name }.toSet()
            assertEquals("Duplicate controls at $path", rows.size, names.size)
            return names
        }
    }

    @Test
    fun everyUserListAndLevelHasOneRouteAcrossMenusAndDedicatedControls() {
        for (type in WifiDevice.entries) {
            val device = Inventory(type)
            val routes = mutableListOf<String>()
            fun walk(folder: String, page: String) {
                if (folder !in device.folders) return
                for ((source, entry) in device.screen(folder, page)) {
                    if (entry.canOpen) {
                        val child = checkNotNull(entry.path)
                        val next = if (child == "audio/equalizer") "tv-tuning"
                            else page.substringBefore('/') + "/" + child
                        walk(child, next)
                    } else if (!entry.fixed && entry.kind in setOf(ControlKind.CHOICE, ControlKind.RANGE)) {
                        routes += "$source/${entry.name}"
                    }
                }
            }
            walk("", type.menuRoot)
            routes += listOf("audio/volume", "audio/mute")
            if (type == WifiDevice.TV) {
                walk("audio", "audio")
                walk("devices", "tv-menu/devices")
                routes += listOf("timers/sleep_timer", "system/aspect_ratio", "picture/picture_mode")
                assertFalse(device.folders.getValue(EDIT_MODES).any { it.name == PICTURE_LOCK })
                routes += privacyControls.map { "${it.folder}/${it.name}" }
                val picture = listOf("picture", "picture/more_picture")
                for (name in pictureGroups.values.flatten()) {
                    routes += picture.map { "$it/$name" }.single { it in device.inventory }
                }
                // These controls have their own calibration page or per-port picture editor.
                routes += device.inventory.filter { (path, wireType) ->
                    wireType in editable && (path.startsWith("$CALIBRATION/") ||
                        "/picture_size/" in path || "/picture_position/" in path)
                }.keys
            } else {
                walk("audio", "bar-tuning")
                routes += listOf("system/sleep_timer", "audio/truvolume", "audio/trusurround")
            }
            val statusRoots = listOf("cast/", "network/", "system/system_information/")
            val expected = device.inventory.filter { (path, wireType) ->
                wireType in editable && statusRoots.none(path::startsWith) && path != "$EDIT_MODES/$PICTURE_LOCK"
            }.keys
            assertEquals(type.name, expected, routes.toSet())
            assertTrue(routes.groupingBy { it }.eachCount().filterValues { it != 1 }.isEmpty())
        }
    }

    @Test
    fun allActionsBelongToAnExplicitCommandOrKnownExclusion() {
        val wifi = setOf("network/start_ap_search", "network/stop_ap_search", "cast/start_soft_ap", "cast/stop_soft_ap")
        for (kind in WifiDevice.entries) {
            val device = Inventory(kind)
            val permitted = if (kind == WifiDevice.TV) {
                tvActions.keys + pictureActions.keys + namedActions.keys + "$TV_ADMIN/$TV_FACTORY_RESET"
            } else barActions.keys + BAR_RESET
            val excluded = if (kind == WifiDevice.TV) {
                setOf("audio/delete_audio_mode", "network/forget_wifi_network",
                    "system/service_check", "$TV_ADMIN/vizio_privacy_policy")
            } else setOf("system/system_information/service_check")
            val actions = device.inventory.filterValues { it == "T_ACTION_V1" }.keys
            assertEquals(actions, permitted + wifi + excluded)
            val decoded = device.folders.flatMap { (folder, rows) ->
                rows.filter { it.kind == ControlKind.ACTION }.map { "$folder/${it.name}" }
            }
            assertEquals(permitted, decoded.toSet())
        }
    }

    @Test
    fun tvMenusLeaveDedicatedControlsOnTheirOwnScreens() {
        val tv = Inventory(WifiDevice.TV)
        assertEquals(setOf("network", "cast", "closed_captions", "system", "timers"), tv.names())
        assertEquals(setOf("auto_power_off_timer"), tv.names("timers"))
        val system = tv.screen("system")
        assertEquals(TV_ADMIN, system.single { it.entry.name == "power_indicator" }.folder)
        assertFalse(system.any { it.entry.name == "aspect_ratio" })
        val admin = tv.names(TV_ADMIN)
        assertTrue(admin.contains(TV_FACTORY_RESET))
        assertTrue(admin.intersect(setOf("advertising", "smart_interactivity", "power_indicator")).isEmpty())
        assertFalse("tos_accepted" in tv.names("cast"))
        val audio = tv.names("audio", "audio")
        assertTrue(audio.containsAll(setOf("tv_speakers", "equalizer", "balance", "surround_sound")))
        assertFalse(audio.any { it == "volume" || it == "mute" })
        assertEquals(6, tv.names("audio/equalizer", "tv-tuning").size)
        assertTrue(tv.names("audio/equalizer", "audio").isEmpty())
    }

    @Test
    fun inputRenamesPreferTheGroupAndKeepIndividualPortsMissingFromIt() {
        val tv = Inventory(WifiDevice.TV)
        assertTrue("name_input" in tv.names("devices"))
        assertFalse(tv.names("devices").any { it.startsWith("current_input") })
        assertEquals(7, tv.names("devices/name_input").size)
        assertEquals(setOf("hide_input", "hdmi_color"), tv.names("devices/hdmi1"))
        tv.folders.getValue("devices/name_input").removeAll { it.name == "hdmi1" }
        assertEquals(setOf("hide_input", "name_input", "hdmi_color"), tv.names("devices/hdmi1"))
        tv.folders.remove("devices/name_input")
        assertTrue("name_input" in tv.names("devices/hdmi2"))
    }

    @Test
    fun disabledShortcutsNeverSuppressLivePerPortInputNames() {
        val tv = Inventory(WifiDevice.TV)
        val group = "devices/name_input"
        val shortcuts = tv.folders.getValue(group)
        shortcuts.replaceAll { it.copy(enabled = it.name == "hdmi2") }
        assertEquals(setOf("hdmi2"), tv.names(group))
        assertTrue("name_input" in tv.names("devices"))
        assertTrue("name_input" in tv.names("devices/hdmi1"))
        assertFalse("name_input" in tv.names("devices/hdmi2"))
        shortcuts.replaceAll { it.copy(enabled = false) }
        assertFalse("name_input" in tv.names("devices"))
        assertTrue(tv.names(group).isEmpty())
        assertTrue("name_input" in tv.names("devices/hdmi2"))
    }

    @Test
    fun inactiveUserMenusCanBeOpenedWithoutChangingAnyLeafPermission() {
        val tv = Inventory(WifiDevice.TV)
        for (path in listOf("audio/equalizer", "closed_captions", "devices/hdmi1/picture_size",
            "devices/comp/picture_position", "system/reset_and_admin")) {
            val entry = tv.folders.getValue(path.substringBeforeLast('/', "")).single { it.path == path }
            assertTrue(entry.canOpen)
            val inactive = entry.copy(enabled = false)
            assertEquals(path != TV_ADMIN, inactive.canOpen)
            assertNotNull(inactive.inputError("On"))
            assertFalse(inactive.copy(kind = ControlKind.CHOICE).canOpen)
        }
        assertFalse(MenuEntry("test", "Example", true, ControlKind.MENU).canOpen)
    }

    @Test
    fun extraAudioMenusAndSurroundModesHaveOneRouteAndReturnToTheRightParent() {
        val bar = Inventory(WifiDevice.SOUNDBAR)
        val tuning = bar.folders.getValue("audio")
        tuning.replaceAll {
            if (it.name == "trusurround") it.copy(choices = listOf("On", "Off", "Movie")) else it
        }
        tuning.add(MenuEntry("channels", "Channels", true, ControlKind.MENU, path = "audio/channels"))
        assertTrue(bar.names("audio", "bar-tuning").containsAll(setOf("trusurround", "channels")))
        assertFalse("truvolume" in bar.names("audio", "bar-tuning"))
        assertTrue(bar.names("audio").isEmpty())
        val tv = Inventory(WifiDevice.TV)
        tv.folders.getValue("audio").add(tuning.last())
        assertTrue("channels" in tv.names("audio", "audio"))
        for (route in listOf("audio/audio/channels", "bar-tuning/audio/channels", "tv-tuning/audio/equalizer/sub")) {
            assertEquals(route.substringBefore('/'), parentMenu(route))
            assertEquals(route, parentMenu("$route/more"))
        }
        assertEquals("tv-menu/system", parentMenu("tv-menu/system/cec"))
    }

    @Test
    fun deviceNamesHaveOneHomeWithFallbackWhenTheTvSystemNameIsUnavailable() {
        val tv = Inventory(WifiDevice.TV)
        assertEquals(ControlKind.TEXT, tv.screen("system").single { it.entry.name == "cast_name" }.entry.kind)
        assertFalse("device_name" in tv.names("cast"))
        assertFalse("cast_name" in tv.names("system/system_information/tv_information"))
        tv.folders.getValue("system").replaceAll {
            if (it.name == "cast_name") it.copy(enabled = false) else it
        }
        assertTrue("device_name" in tv.names("cast"))
        assertFalse("tos_accepted" in tv.names("cast"))
        assertFalse(GOOGLE_PRIVACY in tv.names("cast"))
        assertFalse("cast_name" in tv.names("system"))
        val bar = Inventory(WifiDevice.SOUNDBAR)
        assertEquals(setOf("device_name", "receiver_name"),
            bar.screen("cast").filter { it.entry.kind == ControlKind.TEXT }.map { it.entry.name }.toSet())
        assertFalse("cast_name" in bar.names("system/system_information/speaker_information"))
    }

    @Test
    fun soundbarKeepsPairingInSettingsAndTuningOnTheRemote() {
        val bar = Inventory(WifiDevice.SOUNDBAR)
        assertEquals(setOf("network", "system", "cast", "bluetooth_pair"), bar.names())
        assertEquals("audio", bar.screen().single { it.entry.name == "bluetooth_pair" }.folder)
        assertEquals(setOf("bass", "treble", "subwoofer", "eq"), bar.names("audio", "bar-tuning"))
        assertTrue(bar.names("audio").isEmpty())
        assertEquals(6, bar.names("input").size)
        assertTrue(bar.screen("input").all { it.entry.kind == ControlKind.TEXT })
        assertFalse("sleep_timer" in bar.names("system"))
        assertTrue("reset_defaults" in bar.names("system"))
        assertTrue("tos_accepted" in bar.names("cast"))
        assertTrue(GOOGLE_PRIVACY in bar.names("cast"))
        bar.folders.remove("audio")
        assertEquals(setOf("network", "system", "cast"), bar.names())
    }

    @Test
    fun networkSummaryAndDetailsOwnOneCopyOfEachFieldAcrossFirmwareAliases() {
        for (type in WifiDevice.entries) {
            val menus = Inventory(type)
            assertFalse(menus.names("cast").any { "soft_ap" in it })
            assertFalse("network_information" in menus.names("system/system_information"))
            val summary = WifiConnection("Wi-Fi", "Connected", "Example")
            val details = menuEntries(type, "${type.menuRoot}/network", "network", summary) {
                menus.folders.getValue(it)
            }
            val names = details.map { it.entry.name }
            assertEquals(names.size, names.toSet().size)
            assertTrue(names.containsAll(listOf("ip_address", "default_gateway", "pref_dns_server", "dhcp_mode")))
            val duplicates = setOf(
                "manual_setup_info", "hidden_network_info", "set_wifi_password", "gateway", "preferred_dns_server",
                "alternate_dns_server", "wlan_mac_address", "connection_type", "connection_status", "ssid",
                "current_ssid_name", "dhcp",
            )
            assertTrue(names.intersect(duplicates).isEmpty())
            assertTrue("connection_type" in menus.names("network"))
            menus.folders.remove("network/manual_setup_info")
            assertTrue("ip_address" in menus.names("network"))
            menus.folders.getValue("").removeAll { it.name == "network" }
            assertTrue(menus.screen().single { it.entry.path == "network" }.entry.enabled)
        }
    }

    @Test
    fun duplicateTestActionsChooseOneSupportedCommand() {
        val path = "network/test_connection"
        for (kind in WifiDevice.entries) {
            val inventory = Inventory(kind)
            assertEquals(setOf("test_connection"), inventory.names(path))
            val test = inventory.folders.getValue(path).single { it.name == "test_connection" }
            inventory.folders.getValue(path).apply {
                remove(test)
                add(test.copy(enabled = false))
            }
            assertEquals(setOf("retest"), inventory.names(path))
        }
    }

    @Test
    fun menusNeverCrossDeviceTypes() {
        val pages = listOf("bar-menu", "tv-menu", "bar-tuning", "tv-tuning", "audio", "volume", "settings")
        assertEquals(listOf("tv-menu", "tv-tuning", "audio"), pages.filter(WifiDevice.TV::ownsMenu))
        assertEquals(listOf("bar-menu", "bar-tuning"), pages.filter(WifiDevice.SOUNDBAR::ownsMenu))
    }
}
