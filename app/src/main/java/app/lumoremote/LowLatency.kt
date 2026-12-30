/**
 * Keeps Game Low Latency on where a TV model is known to show green bars without it: in Computer and
 * custom picture modes on HDMI 1 to 4. Other models, and TVs without the setting, have no such limit.
 * Neither has the same model with Lumo TV: there no picture takes the path with the bars, and keeping the
 * setting on would lock judder, blur and noise reduction for nothing.
 * An affected TV accepts and confirms Off there, so its reply can't reveal the problem.
 * [Menus.change] refuses that value, and [PictureModes] locks the row and calls [ensureLowLatency]
 * after a mode change. The tested TV software corrects the setting by itself after an input or signal
 * change. Runs on a worker, stores nothing and reports a setting that stays off.
 */
package app.lumoremote

import org.json.JSONObject

internal const val MORE_PICTURE = "picture/more_picture"
internal const val LOW_LATENCY = "game_low_latency"

/** Only models on which the bars were seen. */
private val affectedModels = setOf("M60-D1")
private val affectedPorts = setOf("hdmi1", "hdmi2", "hdmi3", "hdmi4")

/**
 * The bars need an RGB or 4:4:4 signal and a mode based on Computer. The TV reports neither the color
 * format nor the preset a custom mode came from, so every signal and every custom mode counts.
 * Without a preset list only Computer can be recognized.
 */
internal fun needsLowLatency(model: String, port: String?, mode: String, presets: List<String>): Boolean {
    val name = mode.removeSuffix("*")
    if (normalizedTvModel(model) !in affectedModels || port !in affectedPorts || name.isBlank()) return false
    return name.equals("Computer", true) || presets.isNotEmpty() && presets.none { it.equals(name, true) }
}

/** Asks for the TV's system last, so only a TV that the rule would cover gets that request. */
internal fun Device.needsLowLatency(mode: String): Boolean {
    val info = value(INFO) as JSONObject
    val port = inputs().singleOrNull { it.selected }?.id
    return needsLowLatency(reportedModel(info), port, mode, info.picturePresets()) && !isLumoTv()
}

/** A custom mode keeps one value for all inputs, so choosing it can bring back an Off from HDMI 5. */
internal fun Menus.ensureLowLatency(mode: String) {
    if (!device.needsLowLatency(mode)) return
    var off = false
    // Look again briefly. The value may follow the mode name, or the TV may correct it meanwhile.
    repeat(3) { look ->
        if (look > 0) Thread.sleep(150)
        val row = lowLatencyRow() ?: return
        off = row.string("VALUE").equals("Off", true) && writable(row)
        if (off && runCatching { change(MORE_PICTURE, LOW_LATENCY, "On") }.isSuccess) return
    }
    checkDevice(!off) { Guidance(R.string.issue_low_latency_off) }
}

private fun Menus.lowLatencyRow() = try {
    liveItems(MORE_PICTURE)[LOW_LATENCY]
} catch (failure: RemoteException) {
    if (!failure.notOffered) throw failure
    null
}
