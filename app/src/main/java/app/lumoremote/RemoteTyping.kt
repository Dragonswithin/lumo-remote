/**
 * Coalesces edits on the UI thread while a previous key batch is in flight. Each focus session
 * starts with an empty field, even when the last one is still draining on the key worker. Only the
 * current remote holds drafts in memory. After a SmartCast interruption the open field keeps
 * only unsent text and waits for an explicit Send. Closing it discards that text. A TV with its
 * own keyboard can finish input after the last edit from an explicit Done. No I/O or persistence.
 */
package app.lumoremote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** One change to send: [backspaces], then [text]. [field] is everything typed since the field opened. */
internal data class TypedEdit(val text: String, val backspaces: Int, val field: String)

/** Only the batched SmartCast keyboard can distinguish a tail that was never submitted. */
internal data class TypingFailure(val reason: Guidance, val remaining: Int? = null)

internal class RemoteTyping(
    private val enabled: () -> Boolean,
    private val validate: (String) -> Guidance? = ::typingError,
    private val endInput: (() -> Unit)? = null,
    private val send: (TypedEdit, (TypingFailure?) -> Unit) -> Unit,
) {
    private class Draft {
        var text by mutableStateOf("")
        var sent = ""
        var backspaces = 0
        var edited = false
        var end = false

        // During one write, remember the original position of each surviving character.
        // A deletion followed by an append must not make the unchanged middle look new.
        var positions: IntArray? = null

        fun replace(value: String) {
            val before = text
            positions?.let { previous ->
                val same = before.commonPrefixWith(value).length
                val tail = before.drop(same).commonSuffixWith(value.drop(same)).length
                positions = IntArray(value.length) { i ->
                    when {
                        i < same -> previous[i]
                        i >= value.length - tail -> previous[i + before.length - value.length]
                        else -> -1
                    }
                }
            }
            text = value
        }

        fun unsent(boundary: Int): String {
            val original = checkNotNull(positions)
            return text.filterIndexed { index, _ -> original[index] < 0 || original[index] >= boundary }
        }
    }

    private var current by mutableStateOf(Draft())
    private val pending = ArrayDeque<Draft>()
    private var sending = false
    val text
        get() = current.text

    var problem by mutableStateOf<Guidance?>(null)
        private set
    var needsSend by mutableStateOf(false)
        private set

    /** Whole-field keyboards cannot delete pre-existing text one character at a time. */
    val replacesField get() = endInput != null
    val canErase get() = !replacesField || text.isNotEmpty()

    fun edit(value: String) {
        if (!enabled()) return
        problem = validate(value)
        if (problem != null) return
        current.replace(value)
        if (needsSend) {
            problem = Guidance(R.string.typing_interrupted)
            return
        }
        enqueue()
    }

    fun sendRemaining() {
        if (!enabled() || !needsSend || text.isEmpty()) return
        needsSend = false
        problem = null
        enqueue()
    }

    fun erase() {
        if (!enabled() || !canErase) return
        if (text.isNotEmpty()) edit(text.substring(0, text.offsetByCodePoints(text.length, -1)))
        else if (needsSend) {
            // A deliberate delete still goes on the ordered key queue. Keep the manual
            // draft separate so that its next edit cannot ride along with the deletion.
            val draft = current
            send(TypedEdit("", 1, "")) { failure ->
                if (failure != null && current === draft && needsSend) problem = failure.reason
            }
        } else {
            problem = null
            current.backspaces++
            enqueue()
        }
    }

    /** Dismissing the phone keyboard or changing remotes must never submit a field. */
    fun done() {
        if (endInput == null || !enabled() || current.end || problem != null) return
        if (!current.edited && pending.lastOrNull() !== current) return
        current.end = true
        enqueue()
    }

    fun finish() {
        current = Draft()
        problem = null
        needsSend = false
    }

    fun clear() {
        pending.clear()
        sending = false
        finish()
    }

    private fun enqueue() {
        if (pending.lastOrNull() !== current) pending.addLast(current)
        flush()
    }

    private fun flush() {
        if (sending) return
        if (!enabled()) return clear()
        while (pending.isNotEmpty()) {
            val draft = pending.first()
            val wanted = draft.text
            if (wanted == draft.sent && draft.backspaces == 0) {
                pending.removeFirst()
                if (draft.end) endInput?.invoke()
                continue
            }
            // Backspaces beyond the start of this draft apply to pre-existing text on the TV.
            val same = if (draft.backspaces > 0) 0 else wanted.commonPrefixWith(draft.sent).length
            val replace = draft.sent.length - same
            val extra = draft.backspaces.coerceAtMost(MAX_TYPED_CHARS - replace)
            val next = if (extra == draft.backspaces) wanted else ""
            draft.positions = IntArray(wanted.length) { it }
            sending = true
            send(TypedEdit(next.drop(same), replace + extra, next)) { failure ->
                if (pending.firstOrNull() !== draft) return@send
                if (failure != null) {
                    val remaining = failure.remaining
                    val open = enabled()
                    val tail = when {
                        !open || remaining == null -> ""
                        draft === current -> draft.unsent(next.length - remaining)
                        // The current field opened while the old one was draining. None of
                        // the new field has left the phone. Never restore the closed field.
                        else -> current.text
                    }
                    val report = open && (draft === current || tail.isNotEmpty())
                    clear()
                    current.text = tail
                    needsSend = tail.isNotEmpty()
                    if (report) problem = failure.reason
                } else {
                    draft.positions = null
                    draft.sent = next
                    draft.edited = true
                    draft.backspaces -= extra
                    sending = false
                    flush()
                }
            }
            return
        }
    }
}
