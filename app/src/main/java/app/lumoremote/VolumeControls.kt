/**
 * Applies the selected TV volume route and verifies optional synchronization on workers. Calls are
 * serialized against other volume writes. Device failures are reported per output. The monitor
 * retains its last reading only in memory and rechecks the active route before writing.
 */
package app.lumoremote

import java.util.concurrent.locks.ReentrantLock
import kotlin.math.abs
import kotlin.math.round

private const val BAR_VOLUME_MAX = 35

internal data class VolumeReading(val level: Int?, val maximum: Int, val muted: Boolean)

internal fun PairedDevice.readVolume(transport: DeviceTransport) =
    connect(transport).readVolume(kind)

internal fun Device.readVolume(kind: String): VolumeReading {
    val items = Menus(this, kind).items("audio")
    val volume = items["volume"]
    // Some bars advertise a signed tone-control range for their unsigned volume level.
    val range = volume?.wire?.takeUnless { kind == "soundbar" && it.optInt("MINIMUM") < 0 }
    val maximum = range?.optInt("MAXIMUM")?.takeIf { it > 0 }
    return VolumeReading(
        volume?.live?.string("VALUE")?.toIntOrNull(),
        maximum ?: if (kind == "soundbar") BAR_VOLUME_MAX else 100,
        items["mute"]?.live?.string("VALUE").equals("On", true),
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

internal fun syncPreview(tv: Device, bar: Device) =
    SyncPreview(tv.readVolume("tv"), bar.readVolume("soundbar"), tv.speakers())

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
            requireInput(action in listOf("up", "down", "mute")) {
                Guidance(R.string.issue_volume_action)
            }
            val key = if (action == "mute") action else "volume-$action"
            if (route.output == VolumeOutput.TV) {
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

internal data class VolumeResult(val televisionError: Guidance?, val soundbarError: Guidance?)
