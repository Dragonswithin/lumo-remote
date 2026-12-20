/**
 * Owns the visible volume on the main thread. Each step updates the number and fill together,
 * before a worker sends its key. Rejected steps are removed in order and a fresh reading settles
 * the estimate. No device I/O or persistence. Unknown levels show only the requested change.
 */
package app.lumoremote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal data class VolumeDisplay(val reading: VolumeReading? = null, val change: Int = 0) {
    val number: String?
        get() = when {
            change > 0 -> "+$change"
            change < 0 -> change.toString()
            else -> reading?.level?.toString()
        }

    fun step(delta: Int): VolumeDisplay {
        if (delta == 0) return this
        val level = reading?.level ?: return copy(change = change + delta)
        val next = (level.toLong() + delta).coerceIn(0L, reading.maximum.toLong())
        return copy(reading = reading.copy(level = next.toInt()))
    }
}

internal class VolumeFeedback(
    schedule: (Runnable, Long) -> Unit,
    read: (VolumeReadback.Read) -> Unit,
) {
    private class Press(val delta: Int) {
        var delivered: Boolean? = null
    }

    private val readback = VolumeReadback(schedule, read)
    private val pending = ArrayDeque<Press>()
    private var earlierLevels: IntRange? = null
    private var acknowledged = VolumeDisplay()
    var display by mutableStateOf(VolumeDisplay())
        private set

    // An active Android volume panel can follow the visible remote without polling a second time.
    var onLevel: ((VolumeReading) -> Unit)? = null
        set(value) {
            field = value
            display.reading?.let { value?.invoke(it) }
        }

    private fun show(next: VolumeDisplay) {
        if (display == next) return
        display = next
        next.reading?.let { onLevel?.invoke(it) }
    }

    fun press(action: String): (Boolean) -> Unit {
        val delta = when (action) {
            "up", "volume-up" -> 1
            "down", "volume-down" -> -1
            "mute" -> 0
            else -> error("Unknown volume action")
        }
        val press = Press(delta)
        pending.addLast(press)
        readback.beginWrite()
        show(display.step(delta))
        return { delivered -> complete(press, delivered) }
    }

    private fun complete(press: Press, delivered: Boolean) {
        if (press.delivered != null || press !in pending) return
        press.delivered = delivered
        while (pending.firstOrNull()?.delivered != null) {
            val next = pending.removeFirst()
            if (next.delivered == true && next.delta != 0) acknowledge(next.delta)
        }
        // Reapply the remaining steps from the last good level. Simply reversing a failed
        // tap is wrong when a later tap hit zero or maximum.
        if (!delivered) {
            val remaining = pending.fold(acknowledged) { level, key ->
                if (key.delivered == false) level else level.step(key.delta)
            }
            show(remaining)
        }
        readback.endWrite()
    }

    private fun acknowledge(delta: Int) {
        // Single steps visit every value between the extremes, even after a direction change.
        // Keeping just the range bounds the history of a long hold.
        acknowledged.reading?.level?.let { previous ->
            val earlier = earlierLevels
            earlierLevels = if (earlier == null) previous..previous
                else minOf(previous, earlier.first)..maxOf(previous, earlier.last)
        }
        acknowledged = acknowledged.step(delta)
    }

    fun refresh(fresh: Boolean = false) = readback.refresh(fresh)

    fun receive(read: VolumeReadback.Read, value: VolumeReading?, error: Throwable? = null): Boolean {
        // A bar can acknowledge a whole burst while its meter still shows an intermediate
        // step. Recheck once. A new range or an unrelated external change wins immediately.
        val target = display.reading
        val lagging = value?.level != null && value.maximum == target?.maximum &&
            value.level != target.level && earlierLevels?.contains(value.level) == true
        if (!read.accept(error, lagging)) return false
        earlierLevels = null
        acknowledged = VolumeDisplay(value)
        show(acknowledged)
        return true
    }

    fun clear() {
        readback.clear()
        pending.clear()
        earlierLevels = null
        acknowledged = VolumeDisplay()
        show(acknowledged)
    }
}
