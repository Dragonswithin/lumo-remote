/**
 * Synchronous JVM soundbar with in-memory settings, changing hashes and per-port metadata.
 * No files or sockets. JUnit rejects wrong destinations, credentials, reads and writes.
 */
package app.lumoremote

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*

internal class SoundbarFixture : DeviceTransport {
    var peer = Endpoint("home", 9000, "pin")
    val device get() = Device(this, peer)
    val writes = mutableListOf<String>()
    val reads = mutableListOf<String>()
    var powered = true
    var number = "fixture-bar"
    var model = "Audio 200"
    var root = "audio_settings"
    var missing = ""
    var readonly = ""
    var changedLeaf = ""
    var rejected = ""
    var afterWrite = {}
    var afterRead: (String) -> Unit = {}
    private val hashes = mutableMapOf<String, Int>()
    private var sequence = 0
    private val sources = mapOf("input/line" to "Line", "input/digital" to "Digital")
    var source = "Digital"
    val values = linkedMapOf<String, Any>(
        "input/line" to "",
        "input/digital" to "Console",
        "audio/eq" to "Movie",
        "audio/bass" to 2,
        "audio/treble" to -1,
        "audio/subwoofer" to 3,
        "audio/trusurround" to "On",
        "audio/truvolume" to "Off",
        "system/menu_language" to "English",
        "system/country" to "Canada",
        "system/vizio_tv_remote" to "Off",
        "system/eco_power" to "On",
        "system/local_time_settings/timezone" to "Pacific",
        "system/local_time_settings/daylight_savings_time" to "Auto",
    )

    private fun item(path: String, live: Boolean): JSONObject {
        val name = path.substringAfterLast('/')
        val item = json("CNAME" to name, "NAME" to (sources[path] ?: name))
        if (path !in values) return item.put("TYPE", "T_MENU_V1")
        val raw = values.getValue(path)
        if (live) {
            hashes[path] = ++sequence
            val value = if (path in sources) json("NAME" to raw, "METADATA" to "private-$number") else raw
            item.put("HASHVAL", sequence).put("VALUE", value)
            if (path == readonly) item.put("READONLY", true)
        }
        if (path in sources) return item.put("TYPE", "T_DEVICE_V1")
        if (raw is Int)
            return item.put("TYPE", "T_VALUE_ABS_V1").put("MINIMUM", -5).put("MAXIMUM", 5).put("INCREMENT", 1)
        val options = when (name) {
            "eq" -> listOf("Music", "Movie")
            "menu_language" -> listOf("French", "English")
            "country" -> listOf("Canada", "Mexico")
            "timezone" -> listOf("Pacific", "Eastern")
            "daylight_savings_time" -> listOf("Auto", "Off")
            else -> listOf("On", "Off")
        }
        return item.put("TYPE", "T_LIST_V1").put("ELEMENTS", JSONArray(options))
    }

    override fun exchange(device: Endpoint, method: String, path: String, body: JSONObject?): DeviceReply {
        assertEquals(peer, device)
        fun reply(vararg items: JSONObject) = DeviceReply(json("ITEMS" to JSONArray(items.toList())), peer.pin!!)
        fun value(raw: Any) = reply(json("VALUE" to raw))
        if (method == "GET") reads += path
        when (path) {
            INFO -> return value(json("SETTINGS_ROOT" to root, "MODEL_NAME" to model, "NAME" to "Friendly name"))
            "/state/device/power_mode" -> return reply(json("CNAME" to "power_mode", "VALUE" to if (powered) 1 else 0))
            BAR_AUDIO + "system/system_information/speaker_information/serial_number" -> return value(number)
            BAR_INPUT -> {
                if (method == "PUT") {
                    assertEquals(41, body!!.getInt("HASHVAL"))
                    source = body.getString("VALUE")
                    assertTrue(source in sources.values)
                    writes += "input/current_input"
                }
                return reply(json("CNAME" to "current_input", "VALUE" to source, "HASHVAL" to 41))
            }
        }
        assertTrue(path.startsWith("/menu_native/") && "/audio_settings" in path)
        val dynamic = path.startsWith("/menu_native/dynamic/")
        val folder = path.substringAfter("/audio_settings").removePrefix("/")
        if (method == "PUT") {
            assertTrue(dynamic && folder in values)
            assertEquals("MODIFY", body!!.string("REQUEST"))
            assertEquals(hashes[folder], body.getInt("HASHVAL"))
            val value = if (folder in sources) {
                val details = body.getJSONObject("VALUE")
                assertEquals("private-$number", details.string("METADATA"))
                details.getString("NAME")
            } else body.get("VALUE")
            if (folder != rejected) values[folder] = value
            if (folder == "audio/eq") values["audio/bass"] = 0
            writes += folder
            afterWrite()
            return reply()
        }
        if (folder.isNotEmpty() && folder == missing) throw RemoteException("missing", "URI_NOT_FOUND")
        if (folder in values) {
            val result = item(folder, dynamic)
            if (folder == changedLeaf) result.put("CNAME", "other")
            return reply(result)
        }
        val allowed = setOf("", "input", "audio", "system", "system/local_time_settings")
        assertTrue("Unexpected folder $folder", folder in allowed)
        val prefix = if (folder.isEmpty()) "" else "$folder/"
        val children = values.keys.filter { it.startsWith(prefix) }
            .map { it.removePrefix(prefix).substringBefore('/') }.distinct().map { item(prefix + it, dynamic) }
            .toMutableList()
        fun extra(name: String, type: String = "T_LIST_V1") {
            children += json(
                "CNAME" to name, "TYPE" to type, "VALUE" to "private-excluded",
                "ELEMENTS" to JSONArray().put("private-excluded"),
            )
        }
        when (folder) {
            "" -> listOf("network", "cast", "picture").forEach { extra(it, "T_MENU_V1") }
            "audio" -> {
                listOf("volume", "mute", "audio_pin", "unexpected")
                    .filter { "audio/$it" !in values }.forEach { extra(it) }
                extra("bluetooth_pair", "T_ACTION_V1")
            }
            "system" -> {
                extra("reset_defaults", "T_ACTION_V1")
                extra("system_information", "T_MENU_V1")
                extra("sleep_timer")
            }
            "input" -> extra("current_input", "T_STRING_V1")
        }
        if (dynamic) afterRead(folder)
        return reply(*children.toTypedArray())
    }
}
