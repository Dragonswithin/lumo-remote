/**
 * Keeps the last HDMI capabilities per TV in this handset's memory. The UI thread combines
 * them with current names and selection from the normal status read. Workers receive immutable
 * snapshots. A late or failed scan cannot replace a newer choice. No pairing data is stored.
 */
package app.lumoremote

import androidx.compose.runtime.*

// Both screens use the same physical input. Keep the wallpaper action out of TV
// setup, Home and device writes, and group it beside SmartCast in the picker.
internal fun TvState.handsetOptions(options: List<TvInputOption>, appsAvailable: Boolean): List<TvInputOption> {
    if (!appsAvailable || inputs.any { it.id.equals("chromecast", true) }) return options
    val cast = inputs.singleOrNull { it.smartCast && it.availableOnRemote } ?: return options
    val button = options.singleOrNull { it.id == cast.id } ?: return options
    val active = cast.selected && foregroundApp == "0/$CAST_BACKDROP"
    val title = if (button.label == button.label.uppercase()) CHROMECAST.uppercase() else CHROMECAST
    return options.map { if (it == button && active) it.copy(selected = false) else it } +
        button.copy(label = title, selected = active, wallpaper = true)
}

internal class HandsetInputs {
    class Read(val sources: List<TvInput>, val previous: Map<String, InputColor>)

    private val colors = mutableMapOf<String, Map<String, InputColor>>()
    private var target = ""
    private var sources = emptyList<TvInput>()
    private var reading: Read? = null

    var options by mutableStateOf(emptyList<TvInputOption>())
        private set

    fun leave() {
        target = ""
        sources = emptyList()
        reading = null
        options = emptyList()
    }

    // The first status already has everything needed for plain input buttons. Scan HDMI
    // menus once in the background, then only when the user opens this picker.
    fun observe(id: String, inputs: List<TvInput>): Read? {
        if (target != id) leave()
        if (sources == inputs) return null
        target = id
        sources = inputs
        options = inputs.inputOptions(colors[id].orEmpty())
        return if (id in colors) null else request()
    }

    fun request(): Read? {
        if (reading != null || options.isEmpty()) return null
        return Read(sources, colors[target].orEmpty()).also { reading = it }
    }

    fun finish(read: Read, result: Map<String, InputColor>?) {
        if (reading !== read) return
        reading = null
        if (result == null || result == colors[target]) return
        colors[target] = result
        options = sources.inputOptions(result)
    }

    fun changing() {
        reading = null
    }

    fun confirmed(id: String, color: UhdColor) {
        val before = colors[target] ?: return
        colors[target] = before + (id to InputColor(true, color))
        options = sources.inputOptions(colors.getValue(target))
    }
}
