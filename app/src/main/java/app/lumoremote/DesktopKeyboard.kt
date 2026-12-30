/**
 * Owns one foreground desktop keyboard on main. Reads and writes never block the UI thread.
 * One immutable batch can cross a handover until its deadline. A refusal or expiry stops the
 * queue. Only certainly unsent text can be submitted by hand. Closing forgets all input, timers
 * and callbacks. No diagnostics, saved state or persistence.
 */
package app.lumoremote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal enum class DesktopLatch { OFF, ONCE, LOCKED }

internal class DesktopKeyboard(
    private val link: DesktopLink,
    private val enter: () -> Unit = {},
    private val gone: () -> Unit = {},
) {
    private val lifetime = RequestLifetime()
    private val poll = Runnable { refresh() }
    private var padOpen = false
    private var fieldOpen = false
    private var reading = false
    private var again = false
    private var retrying = false
    private var confirmed = false
    var showing by mutableStateOf(false)
        private set
    var ordinary by mutableStateOf(false)
        private set
    var notice by mutableStateOf<Int?>(null)
        private set

    private val latches = mutableStateMapOf<DesktopModifier, DesktopLatch>()
    private var lastTap: DesktopModifier? = null
    private var tappedAt = 0L
    private var held: String? = null
    private val repeat = Runnable { repeatKey() }

    private val queue = ArrayDeque<DesktopEvent>()
    private var visit = 0L
    private var sequence = 0L
    private var writing: DesktopWrite? = null
    private val expiry = Runnable { writing?.let { interrupt(it, false) } }
    private val retry = Runnable {
        retrying = true
        refresh()
    }
    private var draft = ""
    var needsSend by mutableStateOf(false)
        private set
    var draftSize by mutableIntStateOf(0)
        private set
    var maskedCount by mutableIntStateOf(0)
        private set
    val ready get() = showing && !needsSend

    fun pad(open: Boolean) {
        if (padOpen == open) return
        padOpen = open
        if (open) refresh() else if (!fieldOpen) stopReading()
    }

    fun focus(open: Boolean) {
        if (fieldOpen == open) return
        fieldOpen = open
        if (open) {
            refresh()
        } else {
            ordinary = false
            showing = false
            clear()
            if (!padOpen) stopReading()
        }
    }

    fun leave() {
        padOpen = false
        focus(false)
        stopReading()
    }

    private fun stopReading() {
        lifetime.end()
        reading = false
        again = false
        link.cancel(poll)
    }

    fun refresh() {
        if (!fieldOpen && !padOpen) return
        // Do not drain the next batch into a screen that may have just changed.
        confirmed = false
        link.cancel(poll)
        if (reading) {
            again = true
            return
        }
        reading = true
        val active = lifetime.capture()
        link.checkScreen(active) { status, bluetooth ->
            if (!active()) return@checkScreen
            reading = false
            if (again) {
                again = false
                refresh()
            } else received(status, bluetooth)
        }
    }

    private fun received(status: DesktopStatus?, bluetooth: Boolean) {
        val delay = if (bluetooth) 3000L else 2000L
        if (status == null) {
            // A lost GET cannot authorize a replay or redirect the input to the ordinary field.
            link.after(if (retrying) 750L else delay, poll)
            return
        }
        if (status == DesktopStatus.WAITING) link.after(delay, poll)
        if (!fieldOpen) return
        if (status != DesktopStatus.AVAILABLE) {
            if (showing) {
                focus(false)
                gone()
            } else ordinary = true
            return
        }
        if (!showing) {
            ordinary = false
            showing = true
            startVisit()
            enter()
        }
        confirmed = true
        if (retrying) {
            retrying = false
            writing?.let { send(it) }
        } else drain()
    }

    private fun startVisit() {
        visit = desktopVisit()
        sequence = 0
    }

    private fun clear() {
        lift()
        latches.clear()
        lastTap = null
        writing?.let { finish(it) }
        confirmed = false
        queue.clear()
        draft = ""
        draftSize = 0
        maskedCount = 0
        needsSend = false
        notice = null
    }

    fun modifierState(mod: DesktopModifier) = latches[mod] ?: DesktopLatch.OFF

    fun modifier(mod: DesktopModifier) {
        if (!ready) return
        val now = link.now()
        when (modifierState(mod)) {
            DesktopLatch.OFF -> {
                latches[mod] = DesktopLatch.ONCE
                lastTap = mod
                tappedAt = now
            }
            DesktopLatch.ONCE -> {
                if (lastTap == mod && now - tappedAt <= 320L) lock(mod) else latches.remove(mod)
            }
            DesktopLatch.LOCKED -> latches.remove(mod)
        }
    }

    fun lock(mod: DesktopModifier) {
        if (!ready) return
        lastTap = null
        latches[mod] = DesktopLatch.LOCKED
    }

    private fun consume(): Set<DesktopModifier> {
        val result = latches.keys.toSet()
        lastTap = null
        for (mod in result) if (latches[mod] == DesktopLatch.ONCE) latches.remove(mod)
        return result
    }

    fun key(name: String) {
        if (!showing) return
        if (needsSend) {
            if (name == "BACKSPACE" && draft.isNotEmpty()) {
                edit(draft.substring(0, draft.offsetByCodePoints(draft.length, -1)))
            }
            return
        }
        notice = null
        val mods = consume()
        if (name == "BACKSPACE" && mods.isEmpty()) {
            maskedCount = (maskedCount - 1).coerceAtLeast(0)
        }
        // Preserve even Backspace as a boundary between two sections of unsent text.
        queue.addLast(DesktopEvent.Key(name, mods))
        drain()
    }

    fun press(name: String) {
        lift()
        if (!ready) return
        held = name
        key(name)
        if (held != null) link.after(400L, repeat)
    }

    fun lift() {
        held = null
        link.cancel(repeat)
    }

    private fun repeatKey() {
        val name = held ?: return
        // Never build up a train of repeats behind a slow write.
        if (writing == null && queue.isEmpty() && confirmed) key(name)
        if (held != null) link.after(100L, repeat)
    }

    fun text(value: String) {
        if (!showing || value.isEmpty()) return
        if (!desktopTextValid(value)) {
            notice = R.string.desktop_unsupported
            return
        }
        if (needsSend) return edit(draft + value)
        notice = null
        var offset = 0
        while (latches.isNotEmpty() && offset < value.length) {
            val end = value.offsetByCodePoints(offset, 1)
            val letter = value.substring(offset, end)
            val mods = consume()
            if (mods.any { it != DesktopModifier.SHIFT }) {
                val name = when (letter.singleOrNull() ?: '\u0000') {
                    in 'a'..'z', in 'A'..'Z', in '0'..'9' -> letter.uppercase()
                    '-' -> "MINUS"
                    '=' -> "EQUAL"
                    ' ' -> "SPACE"
                    else -> null
                }
                if (name == null) notice = R.string.desktop_unsupported
                else queue.addLast(DesktopEvent.Key(name, mods))
            } else typed(letter.uppercase())
            offset = end
        }
        typed(value.substring(offset))
        drain()
    }

    private fun typed(value: String) {
        maskedCount += value.codePointCount(0, value.length)
        append(value)
    }

    private fun append(value: String) {
        if (value.isEmpty()) return
        val tail = queue.lastOrNull() as? DesktopEvent.Text
        if (tail != null) queue.removeLast()
        queue.addLast(DesktopEvent.Text(tail?.value.orEmpty() + value))
    }

    private fun edit(value: String) {
        draft = value
        draftSize = value.codePointCount(0, value.length)
        maskedCount = draftSize
    }

    fun sendRemaining() {
        if (!showing || !needsSend || draft.isEmpty()) return
        val value = draft
        edit("")
        needsSend = false
        text(value)
        if (!confirmed) refresh()
    }

    private fun drain() {
        if (!confirmed || writing != null || queue.isEmpty()) return
        val event = queue.removeFirst()
        val batch = desktopBatch(visit, ++sequence, event)
        if (event is DesktopEvent.Text) {
            val tail = event.value.drop((batch.event as DesktopEvent.Text).value.length)
            if (tail.isNotEmpty()) queue.addFirst(DesktopEvent.Text(tail))
        }
        val request = DesktopWrite(batch, link.now() + 10_000L)
        writing = request
        link.after(10_000L, expiry)
        send(request)
    }

    private fun send(request: DesktopWrite) {
        if (link.now() >= request.deadline) return interrupt(request, false)
        link.write(request) { reply ->
            if (request !== writing) return@write
            when (reply) {
                DesktopReply.ACCEPTED -> {
                    finish(request)
                    drain()
                }
                DesktopReply.REFUSED -> interrupt(request, true)
                DesktopReply.LOST -> {
                    if (link.now() >= request.deadline) interrupt(request, false)
                    else link.after(400L, retry)
                }
                DesktopReply.EXPIRED, DesktopReply.FAILED -> interrupt(request, false)
            }
        }
    }

    private fun finish(request: DesktopWrite) {
        link.cancel(retry)
        link.cancel(expiry)
        retrying = false
        request.discard()
        writing = null
    }

    private fun interrupt(request: DesktopWrite, refused: Boolean) {
        val uncertainText = !refused && request.payload?.event is DesktopEvent.Text
        finish(request)
        lift()
        latches.clear()
        lastTap = null
        // Adjacent text is already combined by append(). A key can submit a command or
        // change fields. Never reconstruct a line by joining text from opposite sides.
        val prefix = (queue.firstOrNull() as? DesktopEvent.Text)?.value.orEmpty()
        val dropped = queue.any { it is DesktopEvent.Key }
        edit(prefix)
        queue.clear()
        needsSend = uncertainText || draft.isNotEmpty()
        notice = when {
            dropped && refused -> R.string.desktop_refused_dropped
            dropped -> R.string.desktop_lost_dropped
            refused -> R.string.desktop_refused
            needsSend -> R.string.desktop_interrupted
            else -> R.string.desktop_key_lost
        }
        startVisit()
        confirmed = false
        refresh()
    }
}
