/**
 * Routes TV remote volume to an unambiguous paired soundbar and reads the active output on workers.
 * Serializes adjustments, reports device failures and uses DeviceStore for the saved TV volume
 * share.
 */
package app.lumoremote

import android.os.SystemClock
import java.util.concurrent.locks.ReentrantLock
import kotlin.math.abs
import kotlin.math.round
import org.json.JSONArray

internal val groupKeys = setOf("volume-up", "volume-down", "power-on", "power-off")

private const val BAR_VOLUME_MAX = 35

internal fun <T : DeviceIdentity> List<T>.soundbarForTv(target: String): T? {
    if (size != 2 || none { it.id == target && it.kind == "tv" }) return null
    return singleOrNull { it.kind == "soundbar" }
}

internal data class VolumeReading(val level: Int?, val maximum: Int, val muted: Boolean)

internal fun PairedDevice.readVolume(transport: DeviceTransport): VolumeReading {
    val items = Menus(connect(transport), kind).items("audio")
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

internal fun Device.presses(keys: List<Pair<Int, Int>>) {
    put(
        "/key_command/",
        json(
            "KEYLIST" to
                JSONArray(
                    keys.map { (set, code) ->
                        json("CODESET" to set, "CODE" to code, "ACTION" to "KEYPRESS")
                    }
                )
        ),
    )
}

internal fun Device.key(key: String, kind: String) {
    require(kind == "tv" || key in groupKeys) { "Unknown soundbar key." }
    presses(listOf(TvKey.codes(key)))
}

internal fun Device.type(text: String, back: Int = 0): Int {
    require(text.length <= 200 && text.all { it.code in 32..126 }) {
        "Type up to 200 plain keyboard characters at a time."
    }
    require(back in 0..200) { "Backspaces must be a whole number from 0 to 200." }
    val codes = List(back) { 0 to 8 } + text.map { 0 to it.code }
    require(codes.isNotEmpty()) { "Enter some text to type." }
    codes.chunked(16).forEach(::presses)
    return codes.size
}

private fun Device.level() = leaf(TV_AUDIO + "volume").getInt("VALUE")

private fun Device.speakers() = value(TV_AUDIO + "tv_speakers") == "On"

private fun Device.barLevel() = leaf(BAR_AUDIO + "audio/volume").getInt("VALUE")

internal fun volumeTarget(bar: Int, balance: Int) =
    round(bar.coerceIn(0, BAR_VOLUME_MAX) * balance / BAR_VOLUME_MAX.toDouble()).toInt()

private fun Device.setVolume(target: Int): Int {
    var current = level()
    repeat(2) {
        val count = (target - current).coerceIn(-100, 100)
        if (count == 0) return current
        presses(List(abs(count)) { TvKey.codes(if (count > 0) "volume-up" else "volume-down") })
        val start = SystemClock.elapsedRealtime()
        var lastChange = start
        current = level()
        while (current != target && SystemClock.elapsedRealtime() - start < 12_000) {
            Thread.sleep(150)
            val latest = level()
            if (latest != current) lastChange = SystemClock.elapsedRealtime()
            current = latest
            if (SystemClock.elapsedRealtime() - lastChange >= 600) break
        }
    }
    return current
}

internal class VolumeControls(private val store: DeviceStore) {
    private val lock = ReentrantLock()

    private data class Levels(
        val tv: Endpoint,
        val bar: Endpoint,
        val tvLevel: Int,
        val barLevel: Int,
    )

    private var previous: Levels? = null

    private fun balance() = store.snapshot().optInt("tv_balance", 50)

    private fun follow(tv: Device, level: Int) {
        if (!tv.speakers()) return
        val balance = balance()
        val target = volumeTarget(level, balance)
        tv.setVolume(target)
    }

    fun <T> exclusive(block: () -> T): T {
        require(lock.tryLock()) { "Volume adjustment in progress. Extra press ignored." }
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }

    fun setBalance(value: Int, tv: () -> Device, bar: () -> Device) {
        require(value in 0..100) { "Use a TV balance from 0 to 100." }
        store.update { it.put("tv_balance", value) }
        if (!lock.tryLock()) return
        try {
            attempt { follow(tv(), bar().barLevel()) }
        } finally {
            lock.unlock()
        }
    }

    fun adjust(action: String, tv: Device, bar: Device?, tvLocked: Boolean) = exclusive {
        require(action in listOf("up", "down", "mute")) { "Use up, down or mute." }
        val key = if (action == "mute") action else "volume-$action"
        if (bar == null) {
            require(!tvLocked) { "Turn on the TV to adjust its volume." }
            tv.key(key, "tv")
            return@exclusive VolumeResult(null, null)
        }
        var level: Int? = null
        var barMute: String? = null
        val barResult = attempt {
            if (action == "mute") {
                val menu = Menus(bar, "soundbar")
                val mute = menu.items("audio")["mute"] ?: error("Soundbar did not advertise mute.")
                val next =
                    when (mute.live?.string("VALUE")) {
                        "On" -> "Off"
                        "Off" -> "On"
                        else -> error("Could not read soundbar mute.")
                    }
                barMute = menu.change("audio", "mute", next, mute).toString()
            } else {
                bar.key(key, "soundbar")
                level = bar.barLevel()
            }
        }
        if (tvLocked) return@exclusive VolumeResult(null, barResult)
        val tvResult = attempt {
            val barLevel = level
            if (barLevel != null) follow(tv, barLevel)
            else if (tv.speakers() && (barMute == null || tv.value(TV_AUDIO + "mute") != barMute))
                tv.key(key, "tv")
        }
        require(tvResult == null || barResult == null) { "Device request failed." }
        VolumeResult(tvResult, barResult)
    }

    fun monitor(tv: Device?, bar: Device?, stillLinked: () -> Boolean) {
        if (tv == null || bar == null) {
            previous = null
            return
        }
        try {
            val barLevel = bar.barLevel()
            if (!tv.speakers()) {
                previous = null
                return
            }
            val current = Levels(tv.peer, bar.peer, tv.level(), barLevel)
            val stable = previous == current
            previous = current
            val target = volumeTarget(barLevel, balance())
            if (!stable || current.tvLevel == target || !lock.tryLock()) return
            try {
                if (stillLinked()) tv.setVolume(target)
                previous = null
            } finally {
                lock.unlock()
            }
        } catch (_: Exception) {
            previous = null
        }
    }

    private fun attempt(action: () -> Unit): String? =
        try {
            action()
            null
        } catch (e: Exception) {
            e.message ?: "Device unavailable."
        }
}

internal data class VolumeResult(val televisionError: String?, val soundbarError: String?)
