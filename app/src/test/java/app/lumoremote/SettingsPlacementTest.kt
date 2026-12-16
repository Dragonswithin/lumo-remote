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

        init {
            val source = checkNotNull(javaClass.getResourceAsStream("/${type.kind}.tsv"))
            val lines = source.bufferedReader().use { it.readLines() }.drop(1)
            assertEquals(if (type == WifiDevice.TV) 254 else 115, lines.size)
            for (line in lines) {
                val (path, title, wireType) = line.split('\t')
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
                    "T_LIST_V1", "T_LIST_X_V1" -> item.put("ELEMENTS", JSONArray().put("Example"))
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
        assertEquals(setOf("hide_input"), tv.names("devices/hdmi1"))
        tv.folders.getValue("devices/name_input").removeAll { it.name == "hdmi1" }
        assertEquals(setOf("hide_input", "name_input"), tv.names("devices/hdmi1"))
        tv.folders.remove("devices/name_input")
        assertTrue("name_input" in tv.names("devices/hdmi2"))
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
        val tv = Inventory(WifiDevice.TV)
        val path = "network/test_connection"
        assertEquals(setOf("test_connection"), tv.names(path))
        val test = tv.folders.getValue(path).single { it.name == "test_connection" }
        tv.folders.getValue(path).apply {
            remove(test)
            add(test.copy(enabled = false))
        }
        assertEquals(setOf("retest"), tv.names(path))
    }

    @Test
    fun menusNeverCrossDeviceTypes() {
        val pages = listOf("bar-menu", "tv-menu", "bar-tuning", "tv-tuning", "audio", "volume", "settings")
        assertEquals(listOf("tv-menu", "tv-tuning", "audio"), pages.filter(WifiDevice.TV::ownsMenu))
        assertEquals(listOf("bar-menu", "bar-tuning"), pages.filter(WifiDevice.SOUNDBAR::ownsMenu))
    }
}
