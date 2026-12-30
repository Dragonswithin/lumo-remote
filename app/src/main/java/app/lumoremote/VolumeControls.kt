/**
 * Applies the selected TV volume route and verifies optional synchronization on workers. Calls are
 * serialized against other volume writes. Device failures are reported per output. The monitor
 * retains its last reading only in memory and rechecks the active route before writing. The
 * handset can reuse a bar's display range. Live levels, mute and sync samples are never cached.
 */
package app.lumoremote

import java.util.concurrent.locks.ReentrantLock
import kotlin.math.abs
import kotlin.math.round
import org.json.JSONObject

private const val BAR_VOLUME_MAX = 35
internal val volumeActions = setOf("up", "down", "mute")

internal data class VolumeReading(val level: Int?, val maximum: Int, val muted: Boolean)

internal fun PairedDevice.readVolume(transport: DeviceTransport, target: BluetoothVolume? = null) =
    connect(transport).readVolume(kind, target)

/** Only the visible meter can reuse the same bar's range. Sync and edits always use full metadata. */
internal fun PairedDevice.meter(
    transport: DeviceTransport, previous: DeviceVolume?, target: BluetoothVolume? = null,
): DeviceVolume {
    val reading = if (kind == "soundbar" && previous?.id == id) {
        val live = Menus(connect(transport), kind).liveItems("audio")
        volumeReading(kind, live["volume"], live["mute"], previousMaximum = previous.reading.maximum)
    } else readVolume(transport, target)
    return DeviceVolume(id, reading)
}

internal fun Device.readVolume(kind: String, target: BluetoothVolume? = null): VolumeReading =
    Menus(this, kind).items("audio").volumeReading(kind, target)

internal fun Map<String, AdvertisedSetting>.volumeReading(
    kind: String, target: BluetoothVolume? = null,
): VolumeReading {
    val volume = this["volume"]
    // An HDMI bar can take relative keys without publishing a level. In that case the TV's
    // disabled volume field contains the remembered speaker value. Never label it as the bar.
    fun reported(field: AdvertisedSetting?) = field?.live?.takeIf {
        target != BluetoothVolume.SOUNDBAR || settingEnabled(it)
    }
    return volumeReading(kind, reported(volume), reported(this["mute"]), volume?.wire)
}

private fun volumeReading(
    kind: String,
    volume: JSONObject? = null,
    mute: JSONObject? = null,
    metadata: JSONObject? = volume,
    previousMaximum: Int? = null,
): VolumeReading {
    // Some bars advertise a signed tone-control range for their unsigned volume level.
    val signed = kind == "soundbar" && (metadata?.optInt("MINIMUM") ?: 0) < 0
    val maximum = if (signed) BAR_VOLUME_MAX
        else metadata?.optInt("MAXIMUM")?.takeIf { it > 0 } ?: previousMaximum
    return VolumeReading(
        volume?.string("VALUE")?.toIntOrNull(),
        maximum ?: if (kind == "soundbar") BAR_VOLUME_MAX else 100,
        mute?.string("VALUE").equals("On", true),
    )
}

private fun Device.level() = leaf(TV_AUDIO + "volume").getInt("VALUE")

private fun Device.speakers() = value(TV_AUDIO + "tv_speakers") == "On"

internal fun volumeTarget(
    bar: Int,
    balance: Int,
    barMax: Int = BAR_VOLUME_MAX,
    tvMax: Int = 100,
): Int {
    requireInput(barMax > 0 && tvMax > 0 && balance in 0..100) {
        Guidance(R.string.issue_volume_range)
    }
    return round(bar.coerceIn(0, barMax).toDouble() / barMax * balance * tvMax / 100).toInt()
}

internal fun syncPreview(tv: Device, bar: Device): SyncPreview {
    if (!tv.speakers()) return SyncPreview(volumeReading("tv"), volumeReading("soundbar"), speakersOn = false)
    return SyncPreview(tv.readVolume("tv"), bar.readVolume("soundbar"), speakersOn = true)
}

internal class VolumeControls {
    private val lock = ReentrantLock()

    private data class Levels(
        val tv: Endpoint,
        val bar: Endpoint,
        val route: VolumeRoute,
        val preview: SyncPreview,
    )

    private class Candidate(val levels: Levels, val valid: () -> Boolean)

    private var previous: Candidate? = null
    @Volatile private var manualRevision = 0L

    fun <T> exclusive(block: () -> T): T {
        requireInput(lock.tryLock()) { Guidance(R.string.issue_volume_busy) }
        try {
            return block()
        } finally {
            ++manualRevision
            lock.unlock()
        }
    }

    fun adjust(action: String, tv: Device, bar: Device?, tvLocked: Boolean, route: VolumeRoute) =
        exclusive {
            requireInput(action in volumeActions) {
                Guidance(R.string.issue_volume_action)
            }
            val key = if (action == "mute") action else "volume-$action"
            if (route.output == VolumeOutput.TV) {
                requireInput(route.adjustable) { Guidance(R.string.issue_tv_volume_off) }
                requireInput(!tvLocked) { Guidance(R.string.issue_tv_volume_off) }
                tv.key(key, "tv")
                return@exclusive VolumeResult(null, null)
            }
            requireInput(bar != null) { Guidance(R.string.issue_missing_bar) }
            var mute: String? = null
            val barError = attempt {
                if (action == "mute") {
                    val menu = Menus(bar, "soundbar")
                    val setting =
                        menu.items("audio")["mute"]
                            ?: unavailable(Guidance(R.string.issue_missing_mute))
                    val next =
                        when (setting.live?.string("VALUE")?.lowercase()) {
                            "on" -> "Off"
                            "off" -> "On"
                            else -> unavailable(Guidance(R.string.issue_bar_mute_unknown))
                        }
                    mute = menu.change("audio", "mute", next, setting).toString()
                } else bar.key(key, "soundbar")
            }
            if (route.output == VolumeOutput.SOUNDBAR || tvLocked)
                return@exclusive VolumeResult(null, barError)
            // Sync follows the confirmed level on the monitor. Never redirect a failed press.
            val tvError = attempt {
                if ((action == "mute" || !route.sync) && tv.speakers()) {
                    if (action != "mute" || mute != null && !tv.value(TV_AUDIO + "mute").toString().equals(mute, true))
                        tv.key(key, "tv")
                }
            }
            VolumeResult(tvError, barError)
        }

    fun monitor(tv: Device?, bar: Device?, route: VolumeRoute?, stillLinked: () -> Boolean) {
        val prior = previous
        previous = null
        if (tv == null || bar == null || route?.sync != true || route.output != VolumeOutput.BOTH)
            return
        try {
            val revision = manualRevision
            val valid = { stillLinked() && revision == manualRevision }
            val preview = syncPreview(tv, bar)
            val target = preview.target(route.share) ?: return
            if (preview.television.level == target || !valid()) return
            // Both samples must belong to the same uninterrupted monitor and route. A correction
            // consumes the pair even if it fails or only some keys get through.
            val current = Levels(tv.peer, bar.peer, route, preview)
            if (prior?.levels != current || !prior.valid()) {
                previous = Candidate(current, valid)
                return
            }
            // Keep manual controls available during slow reads. Any intervening press invalidates
            // this adjustment, even if the TV has not yet reported its new level.
            if (tv.power() != DevicePower.ON || !tv.speakers()) return
            if (!valid() || bar.readVolume("soundbar") != preview.bar) return
            val level = tv.level()
            if (level != preview.television.level || !lock.tryLock()) return
            try {
                val count = (target - level).coerceIn(-100, 100)
                val key = TvKey.codes(if (count > 0) "volume-up" else "volume-down")
                if (valid()) tv.presses(List(abs(count)) { key })
            } finally {
                lock.unlock()
            }
        } catch (_: Exception) {
            // A later monitor pass starts with a fresh sample.
        }
    }

    private fun attempt(action: () -> Unit): Guidance? =
        try {
            action()
            null
        } catch (e: Exception) {
            e.userMessage()
        }
}

internal data class VolumeResult(val televisionError: Guidance?, val soundbarError: Guidance?) {
    // When both outputs are selected, the bar is the meter source.
    fun meterDelivered(route: VolumeRoute) =
        if (route.output == VolumeOutput.TV) televisionError == null else soundbarError == null
}
