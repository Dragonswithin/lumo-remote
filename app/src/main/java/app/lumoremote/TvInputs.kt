/**
 * Builds TV input choices and applies input and per-port Full UHD Color changes on workers. The TV
 * owns both settings. Unavailable port menus fall back to ordinary input selection. A failed switch
 * stops the color change. Firmware write and verification errors reach the caller.
 */
package app.lumoremote

import org.json.JSONArray

internal data class TvInput(
    val id: String,
    val name: String,
    val customName: String,
    val enabled: Boolean,
    val selected: Boolean,
) {
    val label
        get() = customName.ifBlank { name }

    val availableOnRemote
        get() = enabled && id !in listOf("airplay", "watchfree")
}

internal enum class UhdColor(val value: String) {
    ON("On"),
    OFF("Off"),
}

internal data class TvInputOption(
    val id: String,
    val label: String,
    val uhd: UhdColor?,
    val selected: Boolean,
)

internal fun Device.inputs() =
    (value(INPUT + "s") as JSONArray).rows().map {
        TvInput(
            it.string("CNAME"),
            it.string("NAME"),
            it.string("CUSTOM_NAME"),
            it.flag("ENABLED"),
            it.flag("SELECTED"),
        )
    }

private val hdmiPort = Regex("hdmi[a-z0-9_]*")

private fun Menus.uhdSetting(id: String): AdvertisedSetting? {
    if (!hdmiPort.matches(id)) return null
    val path = "devices/$id"
    val setting = items(path)["hdmi_color"] ?: return null
    val entry = describe(path, "hdmi_color", setting) ?: return null
    return setting.takeIf {
        entry.enabled &&
            entry.kind == ControlKind.CHOICE &&
            UhdColor.entries.all { mode -> entry.choices.any { it.equals(mode.value, true) } }
    }
}

internal fun Device.inputOptions(): List<TvInputOption> {
    val available = inputs().filter { it.availableOnRemote }
    val menus = Menus(this, "tv")
    return available.flatMap { input ->
        val name =
            if (available.count { it.label == input.label } > 1) "${input.label} (${input.id})"
            else input.label
        val setting =
            try {
                menus.uhdSetting(input.id)
            } catch (_: Exception) {
                null
            }
        if (setting == null) listOf(TvInputOption(input.id, name, null, input.selected))
        else
            UhdColor.entries.map { mode ->
                val active =
                    input.selected && mode.value.equals(setting.live?.string("VALUE"), true)
                TvInputOption(input.id, "$name · UHD ${mode.value}", mode, active)
            }
    }
}

internal fun Device.selectInput(id: String, uhd: UhdColor? = null): Boolean {
    val input = inputs().find { it.id == id && it.enabled } ?: error("Choose an enabled input.")
    val menus = Menus(this, "tv")
    val setting =
        uhd?.let { menus.uhdSetting(id) ?: error("This input no longer offers Full UHD Color.") }
    if (!input.selected || uhd == null) {
        modify(INPUT, leaf(INPUT), input.name)
        if (inputs().none { it.id == id && it.selected }) return false
    }
    if (uhd != null) menus.change("devices/$id", "hdmi_color", uhd.value, setting)
    return true
}
