/**
 * Presents the selected TV's screen toggle on the UI thread without I/O or persistence. Ignore
 * older readings. A failed command briefly marks the button and never opens a message or dialog.
 */
package app.lumoremote

import android.os.Handler
import androidx.compose.runtime.*

internal class ScreenButton(private val main: Handler) {
    private var reading by mutableStateOf(ScreenReading())
    val off get() = reading.off
    var busy by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    private val clearFailure = Runnable { failed = false }

    fun update(value: ScreenReading) {
        if (value.revision >= reading.revision) reading = value
    }

    fun begin() {
        main.removeCallbacks(clearFailure)
        failed = false
        busy = true
    }

    fun complete(value: ScreenReading?) {
        busy = false
        if (value != null) update(value)
        else {
            failed = true
            main.postDelayed(clearFailure, 1800)
        }
    }

    fun reset() {
        reading = ScreenReading()
        failed = false
        busy = false
    }
}
