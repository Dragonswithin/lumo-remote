/**
 * Defines each paired device's power choices: whether opening Lumo turns it on, and which other
 * devices its Power button also controls. Both live in the device's row in remote.json, which
 * DeviceStore owns. A TV without a saved link follows its volume soundbar, and any other device
 * controls only itself. Links join a TV and a soundbar and hold pairing IDs. A manually entered
 * Samsung wake address stays with the local pairing and out of backups and device recognition.
 * Permission to broadcast a TV address is local to that pairing and is never restored from a file.
 *
 * PowerCopy carries the choices in the settings file under hashed device identities, because pairing
 * again gives a device a new ID. Loading fills in only choices this phone has not made. Everything here
 * is pure JSON work on the caller's worker. Unknown devices and stale selections are refused.
 */
package app.lumoremote

import org.json.JSONArray
import org.json.JSONObject

internal const val POWER_ON_OPEN = "power_on_open"
private const val POWER_WITH = "power_with"
private const val MAX_POWER_DEVICES = 64
internal const val SAMSUNG_WAKE_MAC = "samsung_wake_mac"
internal const val SAMSUNG_WAKE_ALLOWED = "samsung_wake_allowed"

private fun JSONObject.device(id: String) = rows("devices").singleOrNull { it.string("id") == id }

/** The roster exposes only how to set up wake, never the address. */
internal enum class SamsungWake { FROM_TV, ENTERED, MISSING }

internal fun JSONObject.samsungWakeSource(): SamsungWake? = when {
    string("maker") != DeviceMaker.SAMSUNG.saved || string("kind") != "tv" -> null
    SamsungProtocol.mac(string("mac")) != null -> SamsungWake.FROM_TV
    SamsungProtocol.mac(string(SAMSUNG_WAKE_MAC)) != null -> SamsungWake.ENTERED
    else -> SamsungWake.MISSING
}

/** Old pairings and imported power preferences do not grant permission to broadcast. */
internal fun JSONObject.allowsSamsungWake() =
    opt(SAMSUNG_WAKE_ALLOWED) == true && when (samsungWakeSource()) {
        SamsungWake.FROM_TV, SamsungWake.ENTERED -> true
        else -> false
    }

/** The single gate for individual, linked, automatic and group wake requests. */
internal fun JSONObject.samsungWakeMac(id: String): String {
    val row = device(id)?.takeIf { it.allowsSamsungWake() } ?: return ""
    return when (row.samsungWakeSource()) {
        SamsungWake.FROM_TV -> row.string("mac")
        SamsungWake.ENTERED -> row.string(SAMSUNG_WAKE_MAC)
        else -> ""
    }
}

/** The devices that [row]'s Power button also turns on and off. A removed device drops out. */
internal fun powerPartners(state: JSONObject, row: JSONObject): Set<String> {
    val others = state.rows("devices").filter { it.string("kind") != row.string("kind") }.map { it.string("id") }
    val saved = row.optJSONArray(POWER_WITH)
    if (saved != null) return others.filter { it in saved.values() }.toSet()
    return if (row.smartCastTv()) setOfNotNull(volumeRoute(state, row).activeBarId) else emptySet()
}

internal fun setPowerOnOpen(state: JSONObject, id: String, enabled: Boolean) {
    val row = state.device(id)
    requireInput(row != null && state.string("selected") == id) { Guidance(R.string.issue_remote_changed) }
    row.put(POWER_ON_OPEN, enabled)
}

internal fun setPowerPartner(state: JSONObject, id: String, partner: String, linked: Boolean) {
    val row = state.device(id)
    val other = state.device(partner)
    requireInput(
        row != null && other != null && state.string("selected") == id && row.string("kind") != other.string("kind")
    ) { Guidance(R.string.issue_remote_changed) }
    val current = powerPartners(state, row)
    row.put(POWER_WITH, JSONArray(if (linked) current + partner else current - partner))
}

/** [partners] is null for a device whose links were never changed. */
internal data class PowerCopyRow(val onOpen: Boolean, val partners: Set<String>?)

/** Choices by hashed device identity. */
internal data class PowerCopy(val rows: Map<String, PowerCopyRow> = emptyMap()) {
    init {
        require(rows.size <= MAX_POWER_DEVICES && rows.keys.all(sourceKey::matches))
        for (row in rows.values) {
            val linked = row.partners.orEmpty()
            require(linked.size <= MAX_POWER_DEVICES && linked.all(sourceKey::matches))
        }
    }

    fun encode() = JSONObject().apply {
        for ((identity, row) in rows)
            put(identity, json("on_open" to row.onOpen).apply {
                if (row.partners != null) put("with", JSONArray(row.partners.toList()))
            })
    }

    /** Edits [state] in memory. True if a choice was added. */
    fun merge(state: JSONObject): Boolean {
        val devices = state.rows("devices").associateBy(BackupProfile::savedIdentity)
        var changed = false
        for ((identity, saved) in rows) {
            val row = devices[identity] ?: continue
            if (saved.onOpen && !row.has(POWER_ON_OPEN)) {
                row.put(POWER_ON_OPEN, true)
                changed = true
            }
            if (saved.partners == null || row.has(POWER_WITH)) continue
            // Wait for every linked device to be paired. Loading the file again then restores the link.
            val partners = saved.partners.map { devices[it]?.string("id") ?: "" }
            if ("" in partners) continue
            row.put(POWER_WITH, JSONArray(partners))
            changed = true
        }
        return changed
    }

    companion object {
        fun collect(state: JSONObject): PowerCopy {
            val devices = state.rows("devices")
            val identities = devices.associate { it.string("id") to BackupProfile.savedIdentity(it) }
            val rows = devices.mapNotNull { row ->
                val partners = powerPartners(state, row).takeIf { row.has(POWER_WITH) }
                val onOpen = row.optBoolean(POWER_ON_OPEN)
                if (!onOpen && partners == null) null
                else identities.getValue(row.string("id")) to
                    PowerCopyRow(onOpen, partners?.map(identities::getValue)?.toSet())
            }
            return PowerCopy(rows.take(MAX_POWER_DEVICES).toMap())
        }

        /** Throws on a value of the wrong type. */
        fun decode(body: JSONObject) = PowerCopy(
            body.keys().asSequence().associateWith { identity ->
                val row = body.getJSONObject(identity)
                PowerCopyRow(
                    row.get("on_open") as Boolean,
                    if (row.has("with")) row.getJSONArray("with").values().map { it as String }.toSet() else null,
                )
            }
        )
    }
}
