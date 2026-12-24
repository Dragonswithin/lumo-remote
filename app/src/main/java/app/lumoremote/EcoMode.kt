/**
 * Decides when turning a TV off needs a warning, because a TV in Eco Mode can leave the network
 * and then cannot be turned on by Lumo. DeviceRemoteModel reads the TV's Power Mode on a worker
 * and calls [EcoWarning] on the main thread. An unavailable or late reading never blocks power off.
 * Nothing here is saved. The TV's own menu supplies both values, so none is guessed.
 */
package app.lumoremote

import androidx.compose.runtime.*

/** [ecoValue] and [quickValue] are the TV's own names, or null when the TV does not offer that mode. */
internal data class EcoReading(val on: Boolean, val ecoValue: String?, val quickValue: String?, val enabled: Boolean) {
    val changeable get() = enabled && ecoValue != null && quickValue != null
}

/** Null when the TV's system menu shows no Power Mode. */
internal fun List<MenuEntry>.ecoReading(): EcoReading? {
    val mode = find { it.name == "power_mode" } ?: return null
    fun String.matches(name: String) = filterNot(Char::isWhitespace).equals(name, ignoreCase = true)
    return EcoReading(
        mode.value?.matches("EcoMode") == true,
        mode.choices.find { it.matches("EcoMode") },
        mode.choices.find { it.matches("QuickStart") },
        mode.enabled,
    )
}

internal class EcoWarning {
    private var request = 0
    private var reading by mutableStateOf<EcoReading?>(null)
    private var proceed: (() -> Unit)? = null

    /** True after a read was started, until [clear]. */
    var asked = false
        private set

    private var inFlight = false

    /** A power off tap is held until the first reading arrives. */
    var waiting by mutableStateOf(false)
        private set
    var shown by mutableStateOf(false)
        private set
    var changing by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    val on get() = reading?.on == true
    val changeable get() = reading?.changeable == true

    /** Starts the one reading for this visit. Pass its result, or null on failure, to the returned function. */
    fun read(): (EcoReading?) -> Unit {
        val ticket = ++request
        asked = true
        inFlight = true
        return { result ->
            if (ticket == request) {
                reading = result
                inFlight = false
                resume()
            }
        }
    }

    /**
     * Runs [turnOff] now, after the reading that is on its way, or after the user confirms.
     * Returns true when the caller must call [resume] later, in case that reading takes too long.
     */
    fun beforePowerOff(turnOff: () -> Unit): Boolean {
        if (waiting || shown) return false
        proceed = turnOff
        waiting = true
        if (inFlight) return true
        resume()
        return false
    }

    fun resume() {
        if (!waiting) return
        waiting = false
        if (on) {
            failed = false
            shown = true
        } else confirm()
    }

    fun confirm() {
        val action = proceed
        dismiss()
        action?.invoke()
    }

    fun dismiss() {
        shown = false
        proceed = null
    }

    /** Returns the receiver for the reading taken after the change, or null on failure. */
    fun change(eco: Boolean): (EcoReading?) -> Unit {
        val ticket = request
        changing = true
        failed = false
        return { result ->
            if (ticket == request) {
                changing = false
                if (result != null) reading = result
                failed = result?.on != eco
            }
        }
    }

    fun value(eco: Boolean) = if (eco) reading?.ecoValue else reading?.quickValue

    fun clear() {
        request++
        reading = null
        asked = false
        inFlight = false
        waiting = false
        changing = false
        failed = false
        dismiss()
    }
}
