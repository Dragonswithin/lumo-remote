/**
 * Reads device-advertised privacy choices and verifies writes on workers. Setup stores a summary
 * through DeviceStore. An unsupported, unreachable or unconfirmed control has its own outcome.
 */
package app.lumoremote

import org.json.JSONObject

internal data class PrivacyControl(
    val name: String,
    val folder: String,
    val privateValue: String,
    val label: String,
)

private const val admin = "system/reset_and_admin"
internal val privacyControls =
    listOf(
        PrivacyControl("smart_interactivity", admin, "Off", "Viewing Data"),
        PrivacyControl("limit_ad_tracking", "$admin/advertising", "On", "Limit Ad Tracking"),
        PrivacyControl("ad_replacement", "$admin/advertising", "Off", "Ad Replacement"),
    )

internal data class PrivacyReading(
    val control: PrivacyControl,
    val state: String,
    val value: String?,
    val enabled: Boolean,
    val choices: List<String>,
) {
    val canMakePrivate
        get() = enabled && value != control.privateValue && control.privateValue in choices
}

internal fun Menus.privacy(apply: Boolean = false): List<PrivacyReading> {
    val folders =
        privacyControls
            .map { it.folder }
            .distinct()
            .associateWith { runCatching { items(it) }.getOrNull() }
    return privacyControls.map { control ->
        val (name, path, target) = control
        val menu = folders[path]
        val item = menu?.get(name)
        var status = if (menu == null) "unverified" else "unavailable"
        var entry: MenuEntry? = null
        if (item?.live != null) {
            status = "unverified"
            try {
                entry = describe(path, name, item, item.live.opt("VALUE"))
                if (entry != null) {
                    if (apply && entry.enabled && target in entry.choices)
                        entry = entry.copy(value = change(path, name, target, item).toString())
                    if (entry.value != null)
                        status = if (entry.value == target) "private" else "shared"
                }
            } catch (_: Exception) {
                // Leave this setting unconfirmed and keep checking the others.
            }
        }
        PrivacyReading(
            control,
            status,
            entry?.value?.takeIf(String::isNotEmpty),
            entry?.enabled == true,
            entry?.choices.orEmpty(),
        )
    }
}

internal fun Device.privacyDefaults(): JSONObject {
    val standby = runCatching { power() == DevicePower.OFF }.getOrDefault(false)
    return JSONObject().apply {
        if (standby) privacyControls.forEach { put(it.label, "unverified") }
        else
            Menus(this@privacyDefaults, "tv").privacy(true).forEach {
                put(it.control.label, it.state)
            }
    }
}
