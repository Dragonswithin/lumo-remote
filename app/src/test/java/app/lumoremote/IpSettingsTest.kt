/**
 * Exercises DHCP, IPv4 review and readback against two disposable JVM device types. Everything
 * runs synchronously in memory. No files, traffic or hardware. Unexpected requests fail the test.
 */
package app.lumoremote

import java.io.IOException
import javax.net.ssl.SSLException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class IpSettingsTest {
    private val initial = IpSettings(true, "10.0.2.15", "255.255.255.0", "10.0.2.1", "10.0.2.1", "")
    private val manual = initial.copy(automatic = false, address = "10.0.2.17")

    private inner class UnitUnderTest(val kind: WifiDevice) : DeviceTransport {
        private val peer = Endpoint("fixture", 0, "test")
        val device = Device(this, peer)
        val requests = mutableListOf<JSONObject>()
        var conflict = false
        var current = initial
        var leaf = initial
        var disabled = false
        var readonly = false
        var powered = true
        var accepted = true
        var failure: IOException? = null
        var loseReadback = false

        fun apply(wanted: IpSettings = manual) = device.changeIp(kind, initial, wanted) { conflict }

        fun describe() = Menus(device, kind.kind).browse("network").singleOrNull()

        override fun exchange(device: Endpoint, method: String, path: String, body: JSONObject?): DeviceReply {
            assertEquals(peer, device)
            val folder = "${kind.root}/network"
            val endpoint = "/menu_native/dynamic/$folder/manual_setup"
            fun reply(item: JSONObject) = DeviceReply(json("ITEMS" to JSONArray().put(item)), "test")
            if (method == "PUT") {
                assertEquals(endpoint, path)
                assertEquals(42, body!!.getInt("HASHVAL"))
                assertEquals("MODIFY", body.string("REQUEST"))
                requests.add(body)
                failure?.let { throw it }
                if (accepted) {
                    val value = body.getJSONObject("VALUE")
                    assertEquals(6, value.length())
                    assertFalse(value.has("RJ45_MAC") || value.has("WIFI_MAC"))
                    leaf = checkNotNull(IpSettings.read(item(value)))
                }
                return reply(json())
            }
            assertEquals("GET", method)
            when (path) {
                "/state/device/power_mode" ->
                    return reply(json("CNAME" to "power_mode", "VALUE" to if (powered) 1 else 0))
                "/menu_native/static/$folder" -> return reply(
                    json("CNAME" to MANUAL_SETUP, "TYPE" to "T_MANUAL_IP_CONFIG_V1", "ENABLED" to !disabled)
                )
                "/menu_native/dynamic/$folder" -> return reply(item(current.wire()).put("HASHVAL", 12))
                endpoint -> {
                    if (loseReadback && requests.isNotEmpty()) throw IOException()
                    return reply(item(leaf.wire()).put("READONLY", readonly))
                }
                else -> error("Unexpected endpoint")
            }
        }
    }

    private fun item(value: JSONObject = initial.wire()) = json(
        "CNAME" to MANUAL_SETUP,
        "TYPE" to "T_MANUAL_IP_CONFIG_V1",
        "VALUE" to value.put("WIFI_MAC", "fixture").put("RJ45_MAC", "fixture"),
        "HASHVAL" to 42,
    )

    @Test
    fun requireCompleteLiveFieldsAndOmitNonEditableHardwareAddresses() {
        assertEquals(initial, IpSettings.read(item()))
        assertEquals(initial, IpSettings.read(item(initial.wire().put("ALT_DNS", ""))))
        assertEquals(manual, IpSettings.read(item(manual.wire())))
        for (key in listOf("IP_ADDRESS", "SUBNET_MASK", "DEFAULT_GATEWAY", "PREF_DNS", "ALT_DNS", "DHCP_MODE")) {
            assertNull(IpSettings.read(item(initial.wire().apply { remove(key) })))
            assertNull(IpSettings.read(item(initial.wire().put(key, "invalid"))))
        }
        for ((name, value) in listOf("TYPE" to "T_STRING_V1", "READONLY" to true, "ENABLED" to "FALSE",
            "VALUE" to "bad", "HASHVAL" to JSONObject.NULL, "CNAME" to "other")
        ) assertNull(IpSettings.read(item().put(name, value)))
    }

    @Test
    fun subnetRulesRejectImpossibleHostsAndAmbiguousAddresses() {
        assertNull(initial.error())
        assertNull(manual.error())
        assertNull(manual.copy(address = "10.0.2.2", mask = "255.255.255.252").error())
        for (invalid in listOf("example", "0.0.0.0", "10.0.2.0", "10.0.2.255", "10.0.2.017", "169.254.0.1",
            "127.0.0.1", "192.0.2.42", "10.0.2.1", "10.0.3.20")) {
            assertNotNull(manual.copy(address = invalid).error())
        }
        for (invalid in listOf("255.255.0.1", "252.0.0.0", "255.255.255.254", "255.255.255.255", "24")) {
            assertNotNull(manual.copy(mask = invalid).error())
        }
        for (invalid in listOf("10.0.2.0", "10.0.2.255", "10.0.2.17", "10.0.3.1", "localhost"))
            assertNotNull(manual.copy(gateway = invalid).error())
        for (invalid in listOf("127.0.0.1", "255.255.255.255", "224.0.0.1", "0.1.0.0", "other")) {
            assertNotNull(manual.copy(primary = invalid).error())
            assertNotNull(manual.copy(secondary = invalid).error())
        }
    }

    @Test
    fun onlyReviewedValidChangesCanLeaveTheEditor() {
        val editor = IpEditor()
        editor.open(initial)
        editor.review()
        assertNull(editor.submission())
        editor.edit(manual.copy(mask = ""))
        editor.review()
        assertNotNull(editor.error)
        assertNull(editor.submission())
        editor.edit(manual)
        editor.review()
        assertEquals(manual, editor.submission()?.value)
        editor.edit(initial)
        assertEquals(manual, editor.submission()?.value)
        editor.revise()
        assertNull(editor.submission())
        editor.close()
        assertNull(editor.draft)
        editor.open(manual)
        editor.edit(initial.copy(gateway = "invalid"))
        editor.review()
        assertEquals(manual.copy(automatic = true), editor.submission()?.value)
    }

    @Test
    fun explicitConfirmedFormHasOneHomeAndOneWriteOnEachDevice() {
        for (kind in WifiDevice.entries) {
            val fixture = UnitUnderTest(kind)
            val config = checkNotNull(fixture.describe())
            assertEquals(initial, config.ip)
            assertNull(SavedSetting.from(kind, "network", config))
            val rows = menuEntries(kind, "${kind.menuRoot}/network", "network") { path ->
                if (path.isEmpty()) emptyList()
                else listOf(
                    config,
                    MenuEntry("dhcp", "DHCP", true, ControlKind.INFO),
                    MenuEntry("ip_address", "IP", true, ControlKind.INFO),
                    MenuEntry("subnet_mask", "Subnet", true, ControlKind.INFO),
                    MenuEntry("gateway", "Gateway", true, ControlKind.INFO),
                    MenuEntry("preferred_dns_server", "DNS", true, ControlKind.INFO),
                )
            }
            assertEquals(config, rows.single().entry)
            assertTrue(fixture.apply(initial))
            assertTrue(fixture.requests.isEmpty())
            assertTrue(fixture.apply())
            assertEquals(manual, fixture.leaf)
            assertEquals(1, fixture.requests.size)
            fixture.current = manual
            assertTrue(fixture.device.changeIp(kind, manual, initial) { true })
            assertTrue(fixture.leaf.automatic)
            assertEquals(2, fixture.requests.size)
        }
    }

    @Test
    fun changedOrLockedSettingsAndKnownConflictsNeverSendAWrite() {
        for (kind in WifiDevice.entries) {
            val fixture = UnitUnderTest(kind)
            assertThrows(IllegalArgumentException::class.java) { fixture.apply(manual.copy(address = "invalid")) }
            fixture.conflict = true
            assertThrows(IllegalArgumentException::class.java) { fixture.apply() }
            fixture.conflict = false
            fixture.disabled = true
            assertNull(fixture.describe())
            assertThrows(IllegalArgumentException::class.java) { fixture.apply() }
            fixture.disabled = false
            fixture.readonly = true
            assertThrows(IllegalArgumentException::class.java) { fixture.apply() }
            fixture.readonly = false
            fixture.leaf = manual
            assertThrows(IllegalArgumentException::class.java) { fixture.apply() }
            fixture.current = manual
            assertThrows(IllegalArgumentException::class.java) { fixture.apply() }
            fixture.powered = false
            assertThrows(IllegalStateException::class.java) { fixture.apply() }
            assertTrue(fixture.requests.isEmpty())
        }
    }

    @Test
    fun lostRepliesAndMismatchesNeverCauseASecondWrite() {
        for (kind in WifiDevice.entries) {
            val mismatch = UnitUnderTest(kind).apply { accepted = false }
            assertFalse(mismatch.apply())
            val dropped = UnitUnderTest(kind).apply { failure = IOException() }
            assertFalse(dropped.apply())
            val moved = UnitUnderTest(kind).apply { loseReadback = true }
            assertFalse(moved.apply())
            val tls = UnitUnderTest(kind).apply { failure = SSLException("changed") }
            assertThrows(SSLException::class.java) { tls.apply() }
            for (fixture in listOf(mismatch, dropped, moved, tls)) assertEquals(1, fixture.requests.size)
        }
    }
}
