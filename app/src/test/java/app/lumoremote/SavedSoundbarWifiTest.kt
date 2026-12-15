/**
 * Tests saved soundbar moves with a simulated LAN and in-memory pairing store. Runs on the JVM,
 * touches no hardware or files and fails if verification changes the wrong record or its links.
 */
package app.lumoremote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SavedSoundbarWifiTest {
    private val old = "10.0.2.3"
    private val next = "10.0.2.4"
    private val store = DeviceStore(MemoryFile(), { "phone" }, { null }, {})
    private val bar = add("soundbar", old)
    private val tv = add("tv", "10.0.2.5")
    private val route = VolumeRoute(VolumeOutput.BOTH, bar, sync = true, share = 35)
    private var joined = false
    private var pin = "fixture"
    private val network =
        object : SetupNetwork by SetupDisplay() {
            override fun exchange(
                device: Endpoint,
                method: String,
                path: String,
                body: JSONObject?,
            ): DeviceReply {
                assertEquals("fixture", device.pin)
                assertNull(device.auth)
                val name = path.substringAfterLast('/')
                if (name == "set_wifi_password" && method == "PUT") joined = true
                val value =
                    when {
                        path == INFO -> json("SETTINGS_ROOT" to "audio_settings", "MODEL_NAME" to "Example")
                        name == "wireless_access_points" -> JSONArray().put(json("NAME" to "New", "EM" to "WPA2"))
                        name == "connection_type" -> "Wireless"
                        name == "connection_status" -> "Connected"
                        name == "current_ssid_name" -> if (joined && device.host == next) "New" else "Old"
                        else -> 1
                    }
                val entry = json("CNAME" to name, "VALUE" to value, "HASHVAL" to 1, "TYPE" to "T_ACTION_V1")
                return DeviceReply(json("ITEMS" to JSONArray().put(entry)), pin)
            }
        }
    private val setup = DeviceSetup(network, store) { 1L }

    private fun add(kind: String, host: String) =
        store.update {
            remember(it, kind, json("host" to host, "pin" to "fixture", "model" to "Example"))
        }

    private fun open(): String {
        store.update {
            saveVolumeRoute(it, tv, route)
            selectDevice(it, bar)
        }
        return setup.openBar(old, "Example", false, expectedId = bar).session
    }

    @Test
    fun verifiedMoveWithoutSerialRetainsTheRemoteAndItsVolumeRoute() {
        val token = open()
        val original = store.snapshot()
        setup.joinNetwork(token, "New", "example-only")
        pin = "changed"
        assertThrows(IllegalArgumentException::class.java) { setup.verifyDevice(token, next, true) }
        assertEquals(original.toString(), store.snapshot().toString())
        pin = "fixture"
        setup.verifyDevice(token, next, true)
        original.rows("devices").single { it.string("id") == bar }.put("host", next)
        val saved = store.snapshot()
        assertEquals(original.toString(), saved.toString())
        assertEquals(route, volumeRoute(saved, saved.rows("devices").single { it.string("id") == tv }))
    }

    @Test
    fun explicitlyAddingTheSameSoundbarAgainStartsANewBackupPairing() {
        open()
        setup.close()
        val token = setup.openBar(old, "Example", false).session
        setup.verifyDevice(token, "", true)
        val saved = store.snapshot()
        val first = selectedDeviceRecord(saved, bar, WifiDevice.SOUNDBAR).string(BACKUP_PAIR)
        assertTrue(first.isNotBlank())
        assertEquals(route, volumeRoute(saved, saved.rows("devices").single { it.string("id") == tv }))
        val repeat = setup.openBar(old, "Example", false).session
        setup.verifyDevice(repeat, "", true)
        assertNotEquals(first, selectedDeviceRecord(store.snapshot(), bar, WifiDevice.SOUNDBAR).string(BACKUP_PAIR))
    }

    @Test
    fun aDifferentSelectionBlocksCredentialsAndAConflictingAddressBlocksSaving() {
        add("soundbar", next)
        val token = open()
        store.update { selectDevice(it, tv) }
        assertThrows(IllegalArgumentException::class.java) { setup.joinNetwork(token, "New", "example-only") }
        assertFalse(joined)
        store.update { selectDevice(it, bar) }
        setup.joinNetwork(token, "New", "example-only")
        val before = store.snapshot().toString()
        assertThrows(IllegalArgumentException::class.java) { setup.verifyDevice(token, next, true) }
        assertEquals(before, store.snapshot().toString())
    }
}
