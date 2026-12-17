/**
 * Builds one handset button per available input from the latest TV status. The Chromecast
 * wallpaper action shares SmartCast's input. The UI thread schedules optional signal reads
 * through the model and ignores old results. No device I/O or persistence here. Failed reads
 * remove the signal caption without affecting the input buttons.
 */
package app.lumoremote

import androidx.compose.runtime.*

internal data class TvInputOption(
    val id: String,
    val label: String,
    val selected: Boolean,
    val wallpaper: Boolean = false,
)

internal fun TvState.handsetOptions(appsAvailable: Boolean): List<TvInputOption> {
    val options = inputs.filter { it.availableOnRemote }.distinctBy { it.id }.withDistinctLabels().map {
        TvInputOption(it.id, it.label, it.id == selected?.id)
    }
    if (!appsAvailable || inputs.any { it.id.equals("chromecast", true) }) return options
    val cast = inputs.singleOrNull { it.smartCast && it.availableOnRemote } ?: return options
    val button = options.single { it.id == cast.id }
    val active = button.selected && foregroundApp == "0/$CAST_BACKDROP"
    val title = if (button.label == button.label.uppercase()) CHROMECAST.uppercase() else CHROMECAST
    return options.map { if (it == button && active) it.copy(selected = false) else it } +
        button.copy(label = title, selected = active, wallpaper = true)
}

/** Share the visible remote's status poll. A burst of key presses must not start extra reads. */
internal class HandsetSignal(private val now: () -> Long) {
    class Read

    private var port: String? = null
    private var pending: Read? = null
    private var next = 0L

    var value by mutableStateOf<HdmiSignal?>(null)
        private set

    fun observe(input: TvInput?, refresh: Boolean = false): Read? {
        val active = input?.takeIf { it.selected && it.availableOnRemote && it.id.startsWith("hdmi", true) }?.id
        if (port != active) {
            port = active
            pending = null
            value = null
            next = 0L
        }
        if (active == null || pending != null) return null
        val time = now()
        if (!refresh && time < next) return null
        next = time + 4000
        return Read().also { pending = it }
    }

    fun finish(read: Read, result: HdmiSignal?) {
        if (read !== pending) return
        pending = null
        value = result
    }
}
