/**
 * Decides from the power readings of one visit whether the TV has removed this phone. Two refusals of
 * the saved key in a row confirm it, because a TV may give one wrong answer. Over Bluetooth the
 * second can be [BluetoothPause] repeating the first, but only a Lumo TV has that link. An
 * unreachable or busy TV refuses nothing. It ends an unconfirmed series and leaves a confirmed one,
 * and any power state ends both. A soundbar is saved without a key, so [PowerCommands] never reports
 * a refusal for one. In memory, main thread only. Compose observes [confirmed].
 */
package app.lumoremote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

internal class RemovedPhone {
    private var refusals by mutableIntStateOf(0)
    val confirmed get() = refusals >= 2

    fun read(reading: PowerReading) {
        if (reading.refused) refusals++
        else if (reading.state != DevicePower.UNKNOWN || !confirmed) refusals = 0
    }

    fun clear() {
        refusals = 0
    }
}
