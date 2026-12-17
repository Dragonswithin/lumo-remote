/**
 * Keeps the last HDMI capabilities per TV and active source in memory. The UI thread drops
 * stale permissions on source changes and presents confirmed UHD results. Workers receive
 * immutable snapshots. A late or failed scan cannot replace a newer choice. No pairing data is stored.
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

    private data class Snapshot(val source: String?, val colors: Map<String, InputColor>)

    private val List<TvInput>.activeId get() = singleOrNull { it.selected }?.id
    private val snapshots = mutableMapOf<String, Snapshot>()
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

    // Plain buttons work immediately. Read UHD permissions on a source change and picker
    // open, never on each status poll. SmartCast can lock ports that HDMI just unlocked.
    fun observe(id: String, inputs: List<TvInput>): Read? {
        if (target != id) leave()
        if (sources == inputs) return null
        val source = inputs.activeId
        if (sources.activeId != source) reading = null
        if (snapshots[id]?.source != source) snapshots.remove(id)
        target = id
        sources = inputs
        options = inputs.inputOptions(snapshots[id]?.colors.orEmpty())
        return if (id in snapshots) null else request()
    }

    fun request(): Read? {
        if (reading != null || options.isEmpty()) return null
        return Read(sources, snapshots[target]?.colors.orEmpty()).also { reading = it }
    }

    fun finish(read: Read, result: Map<String, InputColor>?) {
        if (reading !== read) return
        reading = null
        if (result == null || result == snapshots[target]?.colors) return
        snapshots[target] = Snapshot(sources.activeId, result)
        options = sources.inputOptions(result)
    }

    fun changing() {
        reading = null
    }

    // A background refresh can replace the button between touch and delivery. Keep a
    // valid port selection, but never add a UHD change to a plain tap or one that lost permission.
    fun choice(id: String, requested: UhdColor?): TvInputOption? {
        val port = options.filter { it.id == id }
        return port.firstOrNull { it.uhd == requested } ?: port.firstOrNull()?.copy(uhd = null)
    }

    fun confirmed(id: String, color: InputColor?) {
        val before = snapshots[target] ?: return
        if (before.source != id) return
        val colors = if (color == null) before.colors - id else before.colors + (id to color)
        snapshots[target] = Snapshot(id, colors)
        options = sources.inputOptions(colors)
    }
}

internal fun InputSelection.colorNotice(label: String, requested: UhdColor): Guidance {
    val current = color?.current ?: return guidance(R.string.input_uhd_unavailable, label)
    val state = Guidance(if (current == UhdColor.ON) R.string.device_power_on else R.string.device_power_off)
    return guidance(
        if (current == requested) R.string.input_applied else R.string.input_uhd_unchanged,
        label,
        state,
    )
}
