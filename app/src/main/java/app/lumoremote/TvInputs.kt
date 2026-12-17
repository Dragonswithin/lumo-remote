/**
 * Builds TV input choices and applies input and per-port Full UHD Color changes on workers. The TV
 * owns both settings. A locked port may report a live color value without allowing changes. Missing
 * menus fall back to plain inputs. The handset caches only display data, never write hashes.
 * A failed switch stops the color change. The new source can
 * change the controls the TV allows, so check them again after switching. Write errors propagate.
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
        get() = enabled && id.lowercase() !in listOf("airplay", "watchfree")

    val smartCast
        get() = id.equals("cast", true) || id.equals("smartcast", true)
}

internal fun List<TvInput>.withDistinctLabels() = map { input ->
    if (count { it.label == input.label } > 1)
        input.copy(customName = "${input.label} (${input.id})")
    else input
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
    val readOnlyUhd: UhdColor? = null,
    val wallpaper: Boolean = false,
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

/** Keep the selection live between menu opens without fetching the whole input list.
 * A renamed or ambiguous source needs the TV's own selected flags. Writes always use inputs().
 */
internal fun Device.currentInputs(cached: List<TvInput>?): List<TvInput> {
    if (cached.isNullOrEmpty()) return inputs()
    val name = try {
        value(INPUT) as? String
    } catch (_: RemoteException) {
        // Some firmware only exposes the list.
        null
    }
    if (name.isNullOrBlank()) return inputs()
    val match = cached.singleOrNull { it.name == name || it.customName == name } ?: return inputs()
    if (!match.enabled) return inputs()
    if (cached.singleOrNull { it.selected } == match) return cached
    return cached.map { if (it.selected == (it == match)) it else it.copy(selected = it == match) }
}

private val hdmiPort = Regex("hdmi[a-z0-9_]*")

private data class PortColor(val writable: AdvertisedSetting?, val current: UhdColor?)

private fun Menus.uhdSetting(id: String): PortColor? {
    if (!hdmiPort.matches(id)) return null
    val path = "devices/$id"
    val setting = items(path)["hdmi_color"] ?: return null
    val entry = describe(path, "hdmi_color", setting) ?: return null
    val modes = UhdColor.entries
    // Static menu defaults can differ from the live state even when editing is disabled.
    val current = modes.find { it.value.equals(setting.live?.string("VALUE"), true) }
    val editable =
        entry.enabled &&
            !setting.wire.flag("HIDDEN") &&
            entry.kind == ControlKind.CHOICE &&
            modes.all { mode -> entry.choices.any { it.equals(mode.value, true) } }
    return PortColor(setting.takeIf { editable }, current)
}

internal data class InputColor(val editable: Boolean, val current: UhdColor?)

// A missing setting is a real change. A failed read of one port keeps just that port's
// previous display value. selectInput always checks the live permissions and hash again.
internal fun Device.inputColors(
    inputs: List<TvInput>,
    previous: Map<String, InputColor> = emptyMap(),
): Map<String, InputColor> {
    val menus = Menus(this, "tv")
    return buildMap {
        for (input in inputs.filter { it.availableOnRemote }) {
            val id = input.id
            try {
                val setting = menus.uhdSetting(id) ?: continue
                put(id, InputColor(setting.writable != null, setting.current))
            } catch (_: Exception) {
                previous[id]?.let { put(id, it) }
            }
        }
    }
}

internal fun List<TvInput>.inputOptions(colors: Map<String, InputColor>): List<TvInputOption> =
    filter { it.availableOnRemote }.withDistinctLabels().flatMap { input ->
        val setting = colors[input.id]
        if (setting?.editable != true)
            listOf(TvInputOption(input.id, input.label, null, input.selected, setting?.current))
        else
            UhdColor.entries.map { mode ->
                val active = input.selected && mode == setting.current
                TvInputOption(input.id, input.label, mode, active)
            }
    }

internal fun Device.switchInput(input: TvInput, ready: () -> Boolean = { true }): Boolean {
    val current = leaf(INPUT)
    if (!ready()) return false
    modify(INPUT, current, input.name)
    return inputs().any { it.id == input.id && it.selected }
}

internal fun Device.selectInput(id: String, uhd: UhdColor? = null): Boolean {
    val input =
        inputs().find { it.id == id && it.enabled }
            ?: unavailable(Guidance(R.string.issue_select_input))
    val menus = Menus(this, "tv")
    fun editableColor() =
        menus.uhdSetting(id)?.writable ?: unavailable(Guidance(R.string.issue_uhd_unavailable))
    val setting = uhd?.let { editableColor() }
    if ((!input.selected || uhd == null) && !switchInput(input)) return false
    if (uhd != null) {
        val current = if (input.selected) setting else editableColor()
        menus.change("devices/$id", "hdmi_color", uhd.value, current)
    }
    return true
}
