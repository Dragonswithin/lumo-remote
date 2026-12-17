/**
 * Reads the active HDMI signal from the TV's dynamic display information on a worker. Only
 * recognized timings and dynamic ranges leave the adapter. Missing or ambiguous signals
 * return null. No writes or persistence. Transport failures go to the optional reading's caller.
 */
package app.lumoremote

internal data class HdmiSignal(val resolution: String, val hz: String?, val range: String?)

private val videoLines = Regex("(480|576|720|1080|1440|2160|4320)[ip]")
private val frameSize = Regex("[1-9][0-9]{2,3}x[1-9][0-9]{2,3}")
private val frequency = Regex("[1-9][0-9]{0,2}(?:[.][0-9]{1,3})?")

internal fun Device.hdmiSignal(): HdmiSignal? {
    val info = get("/menu_native/dynamic/tv_settings/system/system_information/tv_information").items()
    fun field(name: String) = info.singleOrNull { it.string("CNAME") == name }?.string("VALUE")?.trim().orEmpty()
    if (!field("source_type").equals("HDMI", ignoreCase = true)) return null
    val timing = field("resolution").lowercase().replace(" ", "").replace('×', 'x')
    val resolution = when {
        timing in setOf("3840x2160", "2160p", "4k", "uhd", "4kuhd") -> "4K UHD"
        timing in setOf("7680x4320", "4320p", "8k", "8kuhd") -> "8K UHD"
        videoLines.matches(timing) -> timing
        frameSize.matches(timing) -> timing.replace('x', '×')
        else -> return null
    }
    val rate = field("vertical_frequency").lowercase().removeSuffix("hz").trim()
        .takeIf(frequency::matches)?.let { if ('.' in it) it.trimEnd('0').trimEnd('.') else it }
    val range = when (field("hdr").uppercase()) {
        "NO", "OFF", "SDR", "FALSE", "0" -> "SDR"
        "YES", "ON", "HDR", "TRUE", "1" -> "HDR"
        "HDR10", "HDR 10" -> "HDR10"
        "HDR10+", "HDR 10+" -> "HDR10+"
        "DOLBY VISION", "DOLBYVISION", "DV" -> "Dolby Vision"
        "HLG" -> "HLG"
        else -> null
    }
    return HdmiSignal(resolution, rate, range)
}
