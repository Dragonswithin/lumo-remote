/**
 * Coalesces edits on the UI thread while a previous key batch is in flight. Each focus session
 * starts with an empty field, even when the last one is still draining on the key worker. Only the
 * current remote holds drafts in memory. Failure discards unsent edits and reports why.
 */
package app.lumoremote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** One change to send: [backspaces], then [text]. [field] is everything typed since the field opened. */
internal data class TypedEdit(val text: String, val backspaces: Int, val field: String)

internal class RemoteTyping(
    private val enabled: () -> Boolean,
    private val send: (TypedEdit, (Guidance?) -> Unit) -> Unit,
) {
    private class Draft {
        var text by mutableStateOf("")
        var sent = ""
        var backspaces = 0
    }

    private var current by mutableStateOf(Draft())
    private val pending = ArrayDeque<Draft>()
    private var sending = false
    val text
        get() = current.text

    var problem by mutableStateOf<Guidance?>(null)
        private set

    fun edit(value: String) {
        if (!enabled()) return
        problem = typingError(value)
        if (problem != null) return
        current.text = value
        enqueue()
    }

    fun erase() {
        if (!enabled()) return
        if (text.isNotEmpty()) edit(text.dropLast(1))
        else {
            problem = null
            current.backspaces++
            enqueue()
        }
    }

    fun finish() {
        current = Draft()
        problem = null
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
                continue
            }
            // Backspaces beyond the start of this draft apply to pre-existing text on the TV.
            val same = if (draft.backspaces > 0) 0 else wanted.commonPrefixWith(draft.sent).length
            val replace = draft.sent.length - same
            val extra = draft.backspaces.coerceAtMost(MAX_TYPED_CHARS - replace)
            val next = if (extra == draft.backspaces) wanted else ""
            sending = true
            send(TypedEdit(next.drop(same), replace + extra, next)) { failure ->
                if (pending.firstOrNull() !== draft) return@send
                if (failure != null) {
                    clear()
                    problem = failure
                } else {
                    draft.sent = next
                    draft.backspaces -= extra
                    sending = false
                    flush()
                }
            }
            return
        }
    }
}
