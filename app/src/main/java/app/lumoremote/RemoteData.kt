/**
 * Maps firmware and persisted JSON into device labels and roster operations. Runs in memory and
 * rejects invalid identities.
 */
package app.lumoremote

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal fun json(vararg pairs: Pair<String, Any?>) =
    JSONObject().apply { for ((key, value) in pairs) put(key, value ?: JSONObject.NULL) }

internal fun JSONObject.string(key: String) = if (isNull(key)) "" else optString(key)

internal fun JSONObject.copyJson() = JSONObject(toString())

internal fun JSONObject.merge(other: JSONObject) = apply {
    other.keys().forEach { put(it, other.get(it)) }
}

internal fun JSONObject.fields(vararg names: String) =
    JSONObject().also { out -> names.filter(::has).forEach { out.put(it, get(it)) } }

internal fun JSONArray.values() = (0 until length()).map(::get)

internal fun JSONArray.rows() = values().filterIsInstance<JSONObject>()

internal fun JSONObject.rows(key: String) = optJSONArray(key)?.rows().orEmpty()

internal fun JSONObject.items() = getJSONArray("ITEMS").rows()

internal fun JSONObject.firstItem() = getJSONArray("ITEMS").getJSONObject(0)

internal fun JSONObject.flag(key: String) = string(key).equals("true", true)

internal fun uid() = UUID.randomUUID().toString().replace("-", "")

internal fun model(info: JSONObject, hint: String = "") =
    listOf(
            info.string("MODEL_NAME"),
            info.optJSONObject("SYSTEM_INFO")?.string("MODEL_NAME").orEmpty(),
            hint,
            info.string("NAME"),
        )
        .firstOrNull { it.isNotBlank() }
        .orEmpty()
        .trim()
        .take(100)

internal fun serial(info: JSONObject) =
    info
        .string("SERIAL_NUMBER")
        .ifBlank { info.optJSONObject("SYSTEM_INFO")?.string("SERIAL_NUMBER").orEmpty() }
        .trim()

internal data class RemoteDevice(
    override val id: String,
    override val kind: String,
    val host: String,
    val model: String,
    val needsModel: Boolean,
    val privacy: Map<String, String>?,
) : DeviceIdentity

internal data class DeviceRoster(
    val devices: List<RemoteDevice>,
    val selected: String?,
    val complete: Boolean,
    val linkedVolume: Boolean,
    val lastTv: String?,
)

internal fun publicDevices(state: JSONObject): DeviceRoster {
    val devices =
        state.rows("devices").map { row ->
            val kind = row.string("kind")
            val model = row.string("model")
            val privacy = row.optJSONObject("privacy_setup")
            RemoteDevice(
                row.getString("id"),
                kind,
                row.getString("host"),
                model.ifEmpty { if (kind == "tv") "SmartCast TV" else "SmartCast soundbar" },
                model.isEmpty(),
                privacy?.keys()?.asSequence()?.associateWith(privacy::string),
            )
        }
    return DeviceRoster(
        devices,
        state.opt("selected") as? String,
        state.optBoolean("setup_complete"),
        state.optBoolean("linked_volume"),
        state.opt("last_tv") as? String,
    )
}

internal fun matching(state: JSONObject, kind: String, details: JSONObject): JSONObject? {
    val rows = state.rows("devices").filter { it.string("kind") == kind }
    val serial = details.string("serial")
    val address = rows.find { it.string("host") == details.string("host") }
    require(
        address == null ||
            serial.isEmpty() ||
            address.string("serial").isEmpty() ||
            serial == address.string("serial")
    ) {
        "That address belongs to a different saved remote. Remove it before adding this device."
    }
    val old = address ?: rows.find { serial.isNotEmpty() && it.string("serial") == serial }
    require(old == null || old.string("pin") == details.string("pin")) {
        "The device certificate changed. Remove its saved remote before adding it again."
    }
    return old
}

internal fun selectDevice(state: JSONObject, id: String) {
    val rows = state.rows("devices")
    val row = rows.find { it.string("id") == id }
    require(row != null || (id == "all" && rows.size > 1)) { "That remote is no longer available." }
    state.put("selected", id)
    if (row?.string("kind") == "tv") state.put("last_tv", id)
}

internal fun remember(state: JSONObject, kind: String, details: JSONObject): String {
    val row =
        matching(state, kind, details)
            ?: json("id" to uid(), "kind" to kind).also {
                state.getJSONArray("devices").put(it)
                state.put("linked_volume", false)
            }
    row.merge(details)
    return row.getString("id").also { selectDevice(state, it) }
}

internal fun removeDevice(state: JSONObject, id: String) {
    val rows = state.getJSONArray("devices")
    val index = rows.rows().indexOfFirst { it.string("id") == id }
    require(index >= 0) { "Choose a saved device to remove." }
    rows.remove(index)
    state.put("linked_volume", false)
    if (state.string("last_tv") == id) state.remove("last_tv")
    if (state.string("selected") == id || (state.string("selected") == "all" && rows.length() < 2))
        state.put("selected", rows.optJSONObject(0)?.get("id") ?: JSONObject.NULL)
}
