/**
 * Owns remote.json, legacy single-device migration, and the phone pairing ID. Access on workers.
 * Edits are serialized and published only after an atomic write succeeds.
 */
package app.lumoremote

import android.content.Context
import androidx.core.content.edit
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

internal class DeviceStore(
    private val file: SavedFile,
    private val phoneId: () -> String,
    private val previousPairing: () -> JSONObject?,
    private val clearLegacy: () -> Unit,
) {
    private constructor(
        context: Context,
        prefs: android.content.SharedPreferences,
    ) : this(
        PrivateFile(File(context.filesDir, "remote.json")),
        {
            prefs.getString("device_id", null)
                ?: UUID.randomUUID().toString().also { prefs.edit { putString("device_id", it) } }
        },
        {
            if (
                listOf("host", "auth_token", "cert_pin").all { prefs.getString(it, null) != null }
            ) {
                json(
                    "host" to prefs.getString("host", null),
                    "port" to prefs.getInt("port", SmartCastProtocol.TV_PORT),
                    "pin" to prefs.getString("cert_pin", null),
                    "auth" to prefs.getString("auth_token", null),
                    "name" to prefs.getString("device_name", ""),
                )
            } else null
        },
        {
            prefs.edit {
                listOf("host", "port", "cert_pin", "auth_token", "device_name").forEach {
                    remove(it)
                }
            }
        },
    )

    constructor(
        context: Context
    ) : this(context, context.getSharedPreferences("tv_pairing", Context.MODE_PRIVATE))

    fun deviceId() = phoneId()

    private val persisted =
        try {
            file.read()
        } catch (_: java.io.FileNotFoundException) {
            null
        }
    private var state = persisted?.let { JSONObject(it.toString(Charsets.UTF_8)) } ?: JSONObject()

    init {
        if (!state.has("devices")) {
            if (persisted == null)
                previousPairing()?.let { state.merge(it).put("device_id", phoneId()) }
            update { s ->
                val rows = JSONArray()
                val fields = arrayOf("host", "port", "pin", "auth", "device_id", "name")
                if (listOf("host", "pin", "auth").all { s.string(it).isNotEmpty() })
                    rows.put(
                        s.fields(*fields)
                            .merge(
                                json("id" to uid(), "kind" to "tv", "model" to s.string("tv_model"))
                            )
                    )
                s.optJSONObject("soundbar")
                    ?.takeIf { it.string("host").isNotEmpty() && it.string("pin").isNotEmpty() }
                    ?.let {
                        rows.put(
                            it.merge(
                                json(
                                    "id" to uid(),
                                    "kind" to "soundbar",
                                    "model" to it.string("model"),
                                )
                            )
                        )
                    }
                (fields.toList() + listOf("tv_model", "pending", "soundbar")).forEach(s::remove)
                s.merge(
                    json(
                        "devices" to rows,
                        "selected" to rows.optJSONObject(0)?.get("id"),
                        "setup_complete" to (rows.length() > 0),
                        "linked_volume" to (rows.length() == 2),
                    )
                )
            }
        }
        if (state.rows("shortcuts").any { it.string("type") == "link" }) update(::migratePhoneLinks)
        clearLegacy()
    }

    private fun migratePhoneLinks(state: JSONObject) {
        val apps =
            state.optJSONArray("custom_apps") ?: JSONArray().also { state.put("custom_apps", it) }
        val pins = state.getJSONArray("shortcuts")
        for (index in 0 until pins.length()) {
            val old = pins.optJSONObject(index) ?: continue
            if (old.string("type") != "link") continue
            val url = old.getString("url")
            val match =
                apps.rows().find { it.string("opens") == "phone" && it.string("url") == url }
            val id =
                match?.getString("id")
                    ?: ("link-" + SmartCastProtocol.sha256Hex(url.toByteArray()).take(10)).also {
                        apps.put(
                            CustomShortcut(it, old.string("label").ifEmpty { "Link" }, url, "phone")
                                .toJson()
                        )
                    }
            pins.put(index, PinnedShortcut(id, old.string("label")).toJson())
        }
    }

    @Synchronized fun snapshot() = state.copyJson()

    @Synchronized
    fun <T> update(change: (JSONObject) -> T): T {
        val next = state.copyJson()
        val result = change(next)
        file.replace(next.toString().toByteArray())
        state = next
        return result
    }
}
