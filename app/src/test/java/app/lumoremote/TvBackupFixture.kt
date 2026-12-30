/**
 * Simulates a pinned TV with dynamic menu hashes and input, preset and firmware changes for JVM
 * tests. Runs synchronously, with only in-memory files. Wrong credentials, unapproved actions, unknown
 * endpoints or hashes and commands sent to the wrong unit immediately fail the test.
 */
package app.lumoremote

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*

internal class TvBackupFixture : DeviceTransport {
    private val remotes = MemoryFile()
    val store = DeviceStore(remotes, { "handset" }, { null }, {})
    val file = MemoryFile()
    val archive = SettingsArchive(file)
    val backups = SettingsBackups(store, this, archive, Any())
    val writes = mutableListOf<String>()
    val reads = mutableListOf<String>()
    var serial = "fixture-a"
    var model = "Panel 100"

    /** Only a TV with Lumo TV names its system. */
    var software: String? = null
    var input = "hdmi1"
    var powered = true
    var missingFolder = ""
    var readonly = ""
    var hidden = ""
    var ignoreWrite = ""
    var pretendsToBeBar = false
    var maxBrightness = 100
    var presets = listOf("Standard", "Cinema")
    var modes = listOf("Standard", "Cinema*")
    var offersSave = true
    var requiresEdit = false
    var rejectSave = false
    var refusal: String? = null
    var loseReply = false
    val saveNames = mutableListOf<String>()
    val writesByMode = mutableListOf<Pair<String, String>>()
    private val savedLevels = mutableMapOf<String, Map<String, Any>>()
    private val savePath = "$EDIT_MODES/$SAVE_MODE"
    var afterWrite: () -> Unit = {}
    var afterMenu: (String) -> Unit = {}
    var target = ""
    var peer = Endpoint("home", 7345, "pin", "token")
    private var counter = 0
    private val requested = mutableMapOf<String, Int>()

    val values = linkedMapOf<String, Any>(
        "picture/brightness" to 61,
        BACKUP_MODE to "Cinema*",
        "picture/more_picture/color_temperature" to "Warm*",
        "audio/tv_speakers" to "Off",
        "devices/hdmi1/name_input" to "Player",
        "devices/hdmi1/hdmi_color" to "On",
        "$TV_ADMIN/smart_interactivity" to "Off",
        "$TV_ADMIN/advertising/limit_ad_tracking" to "On",
        "system/power_mode" to "Quick Start",
        "timers/auto_power_off_timer" to "10 minutes",
    )

    init {
        pair()
    }

    fun pair(number: String = serial, type: String = model, host: String = "home"): String {
        serial = number
        model = type
        peer = Endpoint(host, 7345, "pin-$number", "private-token-" + uid())
        target = store.update {
            remember(
                it, "tv", json(
                    "host" to host, "pin" to peer.pin, "auth" to peer.auth, "model" to type, "serial" to serial,
                    BACKUP_PAIR to uid(),
                )
            )
        }
        return target
    }

    fun save() = backups.save(target, { true })

    fun preview(copy: SettingsCopy) = backups.preview(target, copy.id) { true }

    fun restore(plan: RestorePlan, paths: Set<String> = plan.selectable) =
        backups.restore(target, plan, paths, { true }) { index, total ->
            assertTrue(index in 1..total && total == paths.size)
        }

    private fun menu(name: String) = json("CNAME" to name, "TYPE" to "T_MENU_V1")

    private fun setting(path: String, dynamic: Boolean): JSONObject {
        val name = path.substringAfterLast('/')
        val type = when (name) {
            "brightness" -> "T_VALUE_V1"
            "picture_mode" -> "T_LIST_X_V1"
            "name_input" -> "T_DEVICE_V1"
            else -> "T_LIST_V1"
        }
        val item = json("CNAME" to name, "TYPE" to type)
        if (dynamic) {
            val value = values.getValue(path)
            val actual = if (name == "name_input") json("NAME" to value, "METADATA" to "target-metadata") else value
            requested[path] = ++counter
            item.put("HASHVAL", counter).put("VALUE", actual)
            if (path == readonly) item.put("READONLY", true)
            if (path == hidden) item.put("HIDDEN", true)
        } else item.put("VALUE", "STATIC")
        if (type == "T_VALUE_V1") {
            return item.put("MINIMUM", 0).put("MAXIMUM", maxBrightness).put("INCREMENT", 1)
        }
        if (type == "T_DEVICE_V1") return item
        val options = when (name) {
            "picture_mode" -> modes
            "color_temperature" -> listOf("Cool", "Warm*")
            "power_mode" -> listOf("Quick Start", "Eco Mode")
            "auto_power_off_timer" -> listOf("Off", "10 minutes")
            else -> listOf("Off", "On")
        }
        return item.put("ELEMENTS", JSONArray(options))
    }

    private fun response(items: List<JSONObject>) = DeviceReply(json("ITEMS" to JSONArray(items)), peer.pin!!)

    private fun saveAction(dynamic: Boolean): JSONObject {
        val entry = json("CNAME" to SAVE_MODE, "TYPE" to "T_ACTION_V1")
        if (dynamic) {
            requested[savePath] = ++counter
            entry.put("HASHVAL", counter).put("ENABLED", !requiresEdit || values["picture/brightness"] != 50)
            if (savePath == readonly) entry.put("READONLY", true)
            if (savePath == hidden) entry.put("HIDDEN", true)
        }
        return entry
    }

    private fun rememberPicture() {
        val original = values.getValue(BACKUP_MODE).toString()
        savedLevels[original] = values.filterKeys { it.startsWith("picture/") && it != BACKUP_MODE }
    }

    private fun switch(name: String) {
        assertTrue(name in modes)
        rememberPicture()
        values[BACKUP_MODE] = name
        values.putAll(savedLevels[name] ?: mapOf("picture/brightness" to 50))
    }

    override fun exchange(device: Endpoint, method: String, path: String, body: JSONObject?): DeviceReply {
        assertEquals(peer, device)
        if (method == "GET") reads += path
        fun value(raw: Any) = response(listOf(json("VALUE" to raw)))
        when (path) {
            INFO -> return value(json(
                "SETTINGS_ROOT" to if (pretendsToBeBar) "audio_settings" else "tv_settings",
                "SERIAL_NUMBER" to serial, "MODEL_NAME" to model, "NAME" to "User display name",
                "SYSTEM_PICTURE_MODES" to JSONArray(presets),
            ))
            "/state/device/power_mode" -> return response(
                listOf(json("CNAME" to "power_mode", "VALUE" to if (powered) 1 else 0))
            )
            INPUT + "s" -> return value(JSONArray().put(json("CNAME" to input, "SELECTED" to true)))
        }
        val dynamic = path.startsWith("/menu_native/dynamic/")
        val folder = path.substringAfter("/tv_settings").removePrefix("/")
        assertTrue("Sensitive folder $folder", folder.substringBefore('/') !in listOf("network", "cast"))
        assertFalse(folder.startsWith(MOBILE_DEVICES))
        if (method == "PUT") {
            writesByMode += values.getValue(BACKUP_MODE).toString() to folder
            refusal?.let { throw RemoteException("Refused", it) }
            if (folder == savePath) {
                assertTrue(dynamic && offersSave && (!requiresEdit || values["picture/brightness"] != 50))
                assertEquals("ACTION", body!!.string("REQUEST"))
                assertEquals(requested[folder], body.getInt("HASHVAL"))
                val name = body.getString("VALUE")
                assertNull(pictureNameError(name, modes))
                saveNames += name
                writes += folder
                if (rejectSave) throw RemoteException("Save declined", "BLOCKED")
                modes += name
                rememberPicture()
                values[BACKUP_MODE] = name
                afterWrite()
                if (loseReply) throw IOException("lost save reply")
                return response(emptyList())
            }
            assertTrue(dynamic && folder in values)
            assertEquals("MODIFY", body!!.string("REQUEST"))
            assertEquals(requested[folder], body.getInt("HASHVAL"))
            val new = if (folder.endsWith("name_input")) {
                val details = body.getJSONObject("VALUE")
                assertEquals("target-metadata", details.string("METADATA"))
                details.getString("NAME")
            } else body.get("VALUE")
            if (folder != ignoreWrite) {
                if (folder == BACKUP_MODE) switch(new.toString()) else values[folder] = new
            }
            writes += folder
            afterWrite()
            return response(emptyList())
        }
        if (folder == EDIT_MODES || folder == savePath) {
            return response(if (offersSave) listOf(saveAction(dynamic)) else emptyList())
        }
        if (folder in values) return response(listOf(setting(folder, dynamic)))
        if (folder.isNotEmpty() && folder == missingFolder) throw RemoteException("missing", "URI_NOT_FOUND")
        val parent = if (folder.isEmpty()) "" else "$folder/"
        val children = values.keys.filter { it.startsWith(parent) }.map {
            it.removePrefix(parent).substringBefore('/')
        }.distinct().map {
            if (parent + it in values) setting(parent + it, dynamic) else menu(it)
        }.toMutableList()
        fun extra(name: String, type: String = "T_LIST_V1") {
            children += json(
                "CNAME" to name, "TYPE" to type, "VALUE" to "private-excluded",
                "ELEMENTS" to JSONArray().put("private-excluded"),
            )
        }
        when (folder) {
            "" -> children.addAll(listOf(menu("network"), menu("cast"), menu("..")))
            "system" -> children.addAll(listOf(menu("mobile_devices"), menu("system_information")))
            "audio" -> {
                extra("volume")
                extra("mute")
                extra("wifi_password")
                extra("control/../unsafe")
                extra("unexpected", "T_ACTION_V1")
            }
            TV_ADMIN -> {
                extra(TV_FACTORY_RESET, "T_ACTION_V1")
                extra("store_demo")
                extra("system_pin", "T_PIN_V1")
            }
            "timers" -> extra("sleep_timer")
            TV_INFORMATION -> software?.let { children += json("CNAME" to TV_SOFTWARE, "VALUE" to it) }
            "picture" -> children.add(menu("picture_mode_edit"))
        }
        if (dynamic) afterMenu(folder)
        return response(children)
    }
}
