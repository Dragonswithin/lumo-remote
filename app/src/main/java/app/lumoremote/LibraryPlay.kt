/**
 * Holds one library tap while a worker checks playback and the user makes a choice.
 * UI thread only, no I/O or persistence. A late answer cannot authorize a different tap.
 * A failed read needs explicit confirmation. Only the TV can replace the current item.
 */
package app.lumoremote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class LibraryPlay(private val start: (LibraryRow, Boolean) -> Unit) {
    class Tap(val row: LibraryRow, val resume: Boolean)

    private var pending by mutableStateOf<Tap?>(null)
    var question by mutableStateOf<PlaybackWarning?>(null)
        private set
    val busy get() = pending != null

    fun begin(row: LibraryRow, resume: Boolean): Tap? {
        if (busy || "PLAY" !in row.flags || resume && "RESUME" !in row.flags) return null
        return Tap(row, resume).also { pending = it }
    }

    fun checked(tap: Tap, warning: PlaybackWarning?) {
        if (pending !== tap || question != null) return
        if (warning == null) finish(true) else question = warning
    }

    fun confirm() {
        if (question != null) finish(true)
    }

    fun cancel() = finish(false)

    private fun finish(play: Boolean) {
        val tap = pending ?: return
        pending = null
        question = null
        if (play) start(tap.row, tap.resume)
    }
}
