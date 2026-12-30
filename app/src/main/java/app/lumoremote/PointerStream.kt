/**
 * Paired TV pointer protocol and single-flight queue. The UI thread accumulates gestures and
 * advances the visit on each reply. Device calls and JSON encoding run on a worker. Nothing is
 * saved. An uncertain write is consumed once and the next visit starts by releasing both buttons.
 */
package app.lumoremote

import java.util.concurrent.ThreadLocalRandom
import org.json.JSONArray
import org.json.JSONObject

internal const val POINTER_PATH = "/lumo/pointer"

// Leave time to send a release or heartbeat within 400 ms, well before the TV's 1 s safety release.
internal const val POINTER_INTERVAL_MS = 350
private const val MAX_EVENTS = 32
// Round a 60 Hz frame up to whole milliseconds. Faster links need one movement batch
// per frame at most. A slow reply already covers this interval.
private const val MOTION_MS = 17L

internal fun JSONObject?.isPointerRelease(): Boolean {
    val events = this?.optJSONArray("EVENTS") ?: return false
    return events.length() == 1 && events.optJSONObject(0)?.opt("T") == "X"
}

internal sealed interface PointerEvent {
    data class Move(val dx: Int, val dy: Int) : PointerEvent
    data class Wheel(val dx: Int, val dy: Int) : PointerEvent
    data class Down(val button: Int) : PointerEvent {
        init { require(button in 1..2) }
    }
    data class Up(val button: Int) : PointerEvent {
        init { require(button in 1..2) }
    }
    data object Cancel : PointerEvent
}

internal class PointerBatch(val visit: Long, val sequence: Long, val events: List<PointerEvent>) {
    init {
        require(visit in 0..0xffffffffL && sequence > 0 && events.size <= MAX_EVENTS)
    }

    fun body(): JSONObject {
        val wire = JSONArray()
        for (event in events) {
            wire.put(when (event) {
                is PointerEvent.Move -> json("T" to "M", "DX" to event.dx, "DY" to event.dy)
                is PointerEvent.Wheel -> json("T" to "W", "DX" to event.dx, "DY" to event.dy)
                is PointerEvent.Down -> json("T" to "D", "B" to event.button)
                is PointerEvent.Up -> json("T" to "U", "B" to event.button)
                PointerEvent.Cancel -> json("T" to "X")
            })
        }
        return json("VERSION" to 1, "VISIT" to visit, "SEQ" to sequence, "EVENTS" to wire)
    }
}

internal enum class PointerStatus { UNSUPPORTED, UNAVAILABLE, AVAILABLE }

internal fun Device.pointerStatus(): PointerStatus {
    if (peer.pin.isNullOrBlank() || peer.auth.isNullOrBlank()) return PointerStatus.UNSUPPORTED
    val item = try {
        get(POINTER_PATH).optJSONObject("ITEM")
    } catch (error: RemoteException) {
        if (error.result == "URI_NOT_FOUND") return PointerStatus.UNSUPPORTED
        throw error
    }
    return when {
        item?.opt("VERSION") != 1 -> PointerStatus.UNSUPPORTED
        item.opt("AVAILABLE") == true -> PointerStatus.AVAILABLE
        else -> PointerStatus.UNAVAILABLE
    }
}

internal class PointerStream(private val random: () -> Int = { ThreadLocalRandom.current().nextInt() }) {
    private var visit = random().toLong() and 0xffffffffL
    private var sequence = 0L
    private val waiting = ArrayDeque<PointerEvent>()
    private var held = 0
    val holding get() = held != 0
    private var pending: PointerBatch? = null
    private var releaseFirst = false
    private var lastSent = 0L
    private var wheeling = false
    var closing = false
        private set
    var finished = false
        private set

    fun add(event: PointerEvent) {
        if (closing) return
        val last = waiting.lastOrNull()
        when {
            last is PointerEvent.Move && event is PointerEvent.Move ->
                waiting[waiting.lastIndex] = PointerEvent.Move(last.dx + event.dx, last.dy + event.dy)
            last is PointerEvent.Wheel && event is PointerEvent.Wheel ->
                waiting[waiting.lastIndex] = PointerEvent.Wheel(last.dx + event.dx, last.dy + event.dy)
            else -> waiting.add(event)
        }
    }

    fun close() {
        closing = true
        waiting.clear()
        // Android can interrupt the gesture just before it pauses the activity. The
        // gesture's in-flight release already covers this exit.
        if (pending?.events?.lastOrNull() != PointerEvent.Cancel) waiting.add(PointerEvent.Cancel)
    }

    /** Only schedule a wake-up for coalesced motion or for a stationary held button.
     * An edge flushes the motion ahead of it immediately, in the same ordered request. */
    fun wakeAt(): Long? {
        if (pending != null || finished) return null
        if (waiting.isEmpty()) return if (held != 0) lastSent + POINTER_INTERVAL_MS else null
        if (sequence == 0L || releaseFirst) return null
        val next = waiting.singleOrNull()
        return if (next is PointerEvent.Move || next is PointerEvent.Wheel && wheeling)
            lastSent + MOTION_MS else null
    }

    fun next(now: Long): PointerBatch? {
        if (pending != null || finished) return null
        if (now < (wakeAt() ?: Long.MIN_VALUE)) return null
        val events = mutableListOf<PointerEvent>()
        if (releaseFirst && waiting.isNotEmpty()) {
            if (waiting.first() != PointerEvent.Cancel) events.add(PointerEvent.Cancel)
            releaseFirst = false
        }
        while (events.size < MAX_EVENTS && waiting.isNotEmpty()) {
            val event = waiting.removeFirst()
            when (event) {
                is PointerEvent.Down -> {
                    val bit = 1 shl event.button
                    if (held and bit != 0) continue
                    held = held or bit
                }
                is PointerEvent.Up -> {
                    val bit = 1 shl event.button
                    if (held and bit == 0) continue
                    held = held and bit.inv()
                }
                PointerEvent.Cancel -> held = 0
                else -> Unit
            }
            events.add(event)
        }
        if (events.isEmpty() && (held == 0 || now < lastSent + POINTER_INTERVAL_MS)) return null
        lastSent = now
        wheeling = events.lastOrNull() is PointerEvent.Wheel
        return PointerBatch(visit, ++sequence, events).also { pending = it }
    }

    fun answered(success: Boolean, sentAt: Long = lastSent) {
        val batch = checkNotNull(pending)
        pending = null
        // The worker may have started later than dispatch, especially when opening a pad.
        lastSent = sentAt
        if (closing && waiting.isEmpty()) {
            finished = true
            return
        }
        if (success) return
        val next = random().toLong() and 0xffffffffL
        visit = if (next == visit) visit xor 1L else next
        sequence = 0
        held = 0
        releaseFirst = true
        // Recover immediately even if the finger is still. If the reset itself failed, wait
        // for real input rather than spinning on a disconnected TV.
        if (waiting.isEmpty() && batch.events != listOf(PointerEvent.Cancel)) waiting.add(PointerEvent.Cancel)
    }
}
