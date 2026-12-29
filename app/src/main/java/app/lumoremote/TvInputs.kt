/**
 * Reads TV ports and confirms source changes on a worker. Hidden inputs still report status
 * but cannot be selected. Switching writes the input's fixed ID once and never reads or changes
 * HDMI color settings. No persistence. Missing ports fail validation, and an unconfirmed switch
 * returns false.
 */
package app.lumoremote

import org.json.JSONArray

internal data class TvInput(
    val id: String,
    val name: String,
    val customName: String,
    val enabled: Boolean,
    val selected: Boolean,
    val visible: Boolean = true,
    val appInput: Boolean = false,
) {
    val label
        get() = customName.ifBlank { name }

    val tvOnly
        get() = id.equals("airplay", true) || id.equals("watchfree", true)

    val enabledOnRemote
        get() = enabled && !tvOnly

    val availableOnRemote
        get() = enabledOnRemote && visible

    val smartCast
        get() = id.equals("cast", true) || id.equals("smartcast", true)
}

internal fun List<TvInput>.withDistinctLabels() = map { input ->
    if (count { it.label == input.label } > 1)
        input.copy(customName = "${input.label} (${input.id})")
    else input
}

internal fun Device.inputs() =
    (value(INPUT + "s") as JSONArray).rows().map {
        TvInput(
            it.string("CNAME"),
            it.string("NAME"),
            it.string("CUSTOM_NAME"),
            it.flag("ENABLED"),
            it.flag("SELECTED"),
            it.optBoolean("VISIBLE", true),
            it.opt("INPUT_TYPE") == 1,
        )
    }

/**
 * On stock sets that list SmartCast as an app input the quick name can still say HDMI
 * after an app opens. Read SELECTED on the same poll so the app can be identified.
 * Other sets need the full list only for unknown or ambiguous names. Writes use inputs().
 */
internal fun Device.currentInputs(cached: List<TvInput>?): List<TvInput> {
    if (cached.isNullOrEmpty()) return inputs()
    if (cached.any { it.smartCast && it.appInput } && cached.none { it.id == HUB_INPUT }) {
        val current = inputs()
        return if (current == cached) cached else current
    }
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

/**
 * Sends the input's fixed ID, such as hdmi1. Newer TVs refuse the firmware name HDMI-1, while the
 * tested older firmware accepts both, so no model check or second attempt is needed.
 */
internal fun Device.switchInput(input: TvInput, ready: () -> Boolean = { true }): Boolean {
    val current = leaf(INPUT)
    if (!ready()) return false
    modify(INPUT, current, input.id)
    val selected = inputs().singleOrNull { it.selected }
    return selected?.id == input.id && selected.enabled
}

internal fun Device.selectInput(id: String, ready: () -> Boolean = { true }): Boolean {
    val input = inputs().singleOrNull { it.id == id && it.availableOnRemote }
        ?: unavailable(Guidance(R.string.issue_select_input))
    return switchInput(input, ready)
}
