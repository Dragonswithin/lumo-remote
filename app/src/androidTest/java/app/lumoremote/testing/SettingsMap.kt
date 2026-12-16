/**
 * Opt-in, read-only audit of advertised controls, on the instrumentation worker. The pinned
 * transport permits only GET. Reports reference paths, field shapes, counts and flags, never values,
 * names, credentials or identifiers. Stores no results. Unreadable folders are marked as such.
 */
package app.lumoremote.testing

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import app.lumoremote.*
import org.json.JSONArray
import org.json.JSONObject

class SettingsMap : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val audit = runCatching {
            val paired = DeviceStore(targetContext) {}.snapshot().rows("devices").map(PairedDevice::read)
            val pinned = DeviceNetwork(targetContext)
            val reads = DeviceTransport { peer, method, path, body ->
                check(method == "GET" && body == null && path.startsWith("/menu_native/"))
                pinned.exchange(peer, method, path, null)
            }
            for (kind in listOf("tv", "soundbar")) {
                val match = paired.singleOrNull { it.kind == kind }
                if (match == null) emit("$kind skipped, requires exactly one pairing")
                else scan(match.connect(reads), kind)
            }
        }
        finish(if (audit.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle())
    }

    private fun emit(text: String) {
        sendStatus(0, Bundle().apply { putString("control", text) })
    }

    private fun scan(device: Device, kind: String) {
        val menu = Menus(device, kind)
        val root = if (kind == "tv") "tv_settings" else "audio_settings"
        val paths = context.assets.open("$kind.tsv").bufferedReader().useLines { lines ->
            lines.drop(1).map { it.substringBefore('\t') }.toSet()
        }
        val known = mutableSetOf("")
        val inactive = mutableSetOf<String>()
        var castName: String? = null
        val skip = setOf(MOBILE_DEVICES, "network/hidden_network_info")
        for ((folder, fields) in paths.groupBy { it.substringBeforeLast('/', "") }.toSortedMap()) {
            if (folder !in known || folder in skip) continue
            val rows = runCatching { menu.items(folder) }.getOrNull()
            if (rows == null) {
                emit("$kind $folder unavailable")
                continue
            }
            val extra = rows.filterKeys { name ->
                (if (folder.isEmpty()) name else "$folder/$name") !in paths
            }
            if (extra.isNotEmpty()) {
                val adjustable = extra.values.count { it.live != null && it.wire.string("TYPE") in editable }
                emit("$kind ${folder.ifBlank { "root" }} additional=${extra.size} lists-or-levels=$adjustable")
            }
            for (path in fields) {
                val key = path.substringAfterLast('/')
                val item = rows[key] ?: continue
                val entry = runCatching { menu.describe(folder, key, item) }.getOrNull()
                if (entry?.kind == ControlKind.MENU) {
                    known.add(path)
                    if (!entry.enabled) inactive.add(path)
                }
                val wire = item.wire
                val decoded = entry?.kind?.name ?: "other"
                val state = if (item.live != null) "live" else "static"
                if (path == "cast/device_name") castName = item.live?.opt("VALUE") as? String
                if (path in setOf("system/cast_name", "cast/receiver_name") && castName != null) {
                    emit("$kind $path matches-cast=${castName == item.live?.opt("VALUE")}")
                }
                val control = wire.string("TYPE") in editable && (folder in inactive ||
                    entry?.kind == ControlKind.INFO || entry?.enabled == false && !wire.flag("READONLY"))
                val compare = (control && folder.substringBefore('/') !in setOf("network", "cast") &&
                    !folder.startsWith("system/system_information")) || path in setOf(
                        "cast/device_name", "cast/receiver_name", "system/cast_name", "network/manual_setup",
                        "network/test_connection/test_connection_results", "system/cec/device_discovery",
                    ) || (path.endsWith("/name_input") && folder != "devices")
                val detail = if (compare) runCatching {
                    val field = device.leaf("/menu_native/dynamic/$root/$path")
                    check(field.string("CNAME") == key)
                    " leaf=" + shape(field)
                }.getOrDefault(" leaf=unavailable") else ""
                emit("$kind $path $state $decoded ${shape(wire)}$detail")
            }
        }
        if (kind == "tv") {
            for (table in listOf("11_point_balance", "color_tuner_table")) {
                val path = "picture/color_calibration/color_tuner/$table"
                if (path in known) auditTable(menu, path)
            }
        }
    }

    /** Calibration row names depend on firmware. Only follow direct, advertised rows of known tables. */
    private fun auditTable(menu: Menus, path: String) {
        val rows = runCatching { menu.items(path) }.getOrNull()
        if (rows == null) {
            emit("tv $path rows-unavailable")
            return
        }
        var inactive = 0
        var readable = 0
        var adjustable = 0
        var locked = 0
        for ((key, item) in rows.entries.take(32)) {
            if (!key.matches(Regex("[a-z0-9_]{1,64}"))) continue
            val row = runCatching { menu.describe(path, key, item) }.getOrNull() ?: continue
            if (row.kind != ControlKind.MENU) continue
            if (!row.enabled) inactive++
            val fields = runCatching { menu.browse("$path/$key") }.getOrNull() ?: continue
            readable++
            for (field in fields) {
                if (field.kind != ControlKind.CHOICE && field.kind != ControlKind.RANGE) continue
                if (field.enabled) adjustable++ else locked++
            }
        }
        emit("tv $path rows=${rows.size} read=$readable inactive=$inactive editable=$adjustable locked=$locked")
    }

    /** Inspect only known public field names. Do not print map keys supplied by a device. */
    private fun fields(item: JSONObject): String {
        val keys = listOf(
            "NAME", "METADATA", "DHCP", "DHCP_MODE", "IP_ADDRESS", "SUBNET_MASK", "GATEWAY", "DEFAULT_GATEWAY",
            "IP", "MASK", "PREF_DNS", "ALT_DNS", "OSD_NAME",
            "DNS1", "DNS2", "PREF_DNS_SERVER", "ALT_DNS_SERVER", "DNS", "SPEED", "DOWNLOAD_SPEED", "ETHERNET",
            "CONNECTION", "INTERNET", "STATUS", "RESULT", "NETWORK", "LAN", "WIRELESS", "DEVICE_NAME", "INPUT",
        )
        val value = item.opt("VALUE")
        val objects = when (value) {
            is JSONObject -> listOf(value)
            is JSONArray -> value.rows()
            else -> return ""
        }
        return keys.filter { key -> objects.any { it.has(key) } }.joinToString(",", prefix = ",fields:")
    }

    private fun shape(item: JSONObject) = buildString {
        append(if (writable(item)) "allowed" else "locked")
        if (item.flag("READONLY")) append(",readonly")
        if (item.flag("HIDDEN")) append(",hidden")
        if (!item.isNull("HASHVAL")) append(",hash")
        if (item.has("ELEMENTS")) append(",choices")
        if (item.optJSONObject("VALUE")?.opt("NAME") is String) append(",has-name")
        if (listOf("MINIMUM", "MAXIMUM", "INCREMENT").all(item::has)) append(",range")
        append(
            when (item.opt("VALUE")) {
                is Boolean -> ",boolean"
                is Number -> ",number"
                is String -> ",string"
                is JSONArray -> ",list" + fields(item)
                is JSONObject -> ",object" + fields(item)
                else -> ",absent"
            }
        )
    }
}
