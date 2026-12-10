/**
 * Reads and selects advertised television inputs on a worker. The TV owns the state. A change uses
 * the firmware name and a fresh hash, then reads the selected inputs back for confirmation.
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
}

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

internal fun Device.selectInput(id: String): Boolean {
    val input = inputs().find { it.id == id && it.enabled } ?: error("Choose an enabled input.")
    modify(INPUT, leaf(INPUT), input.name)
    return inputs().any { it.id == id && it.selected }
}
