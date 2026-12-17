/**
 * Owns one app-requested setup network or manual Wi-Fi watch. Android callbacks are delivered on
 * the main thread with a generation check. The setup worker registers and releases the request. A
 * timeout or lost network returns to the connection step. No state survives process death.
 */
package app.lumoremote

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal sealed interface SetupWifiEvent {
    data object WaitingForAddress : SetupWifiEvent

    data object Lost : SetupWifiEvent

    data object Unavailable : SetupWifiEvent

    data class Ready(val hotspot: SetupHotspot) : SetupWifiEvent
}

internal class SetupWifiRequest(
    private val backend: () -> RemoteBackend,
    private val report: (Guidance) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = RemoteWorker.SETUP.executor
    private var request: AutoCloseable? = null // Access only on the serial setup worker.
    private var generation = 0
    private var lost = false
    var handoff by mutableStateOf(false)
    // From the Android picker request until release, Lumo owns the network. A manual PIN action
    // must never drop it while Android is still resolving the user's choice.
    var automatic by mutableStateOf(false)
        private set

    var waiting by mutableStateOf(false)
        private set

    var openSettings by mutableStateOf(false)
        private set

    fun start(manual: Boolean, ready: (SetupHotspot) -> Unit) {
        close()
        val ticket = generation
        automatic = !manual
        waiting = true
        val timeout = if (manual) 120_000L else 60_000L
        deadline(timeout, Guidance(R.string.issue_setup_timeout))
        worker.execute {
            try {
                request =
                    backend().requestSetupWifi(manual) { event ->
                        main.post {
                            if (ticket != generation) return@post
                            when (event) {
                                SetupWifiEvent.WaitingForAddress ->
                                    deadline(30_000L, Guidance(R.string.issue_missing_address))
                                SetupWifiEvent.Lost -> {
                                    lost = true
                                    if (!handoff) disconnected()
                                }
                                SetupWifiEvent.Unavailable ->
                                    report(Guidance(R.string.issue_setup_wifi_cancelled))
                                is SetupWifiEvent.Ready -> {
                                    clearDeadline()
                                    openSettings = false
                                    waiting = false
                                    ready(event.hotspot)
                                }
                            }
                        }
                    }
                if (manual) main.post { if (ticket == generation && waiting) openSettings = true }
            } catch (e: Exception) {
                main.post { if (ticket == generation) report(e.userMessage()) }
            }
        }
    }

    fun openedSettings() {
        openSettings = false
    }

    private var timeout: Runnable? = null

    private fun deadline(delay: Long, message: Guidance) {
        clearDeadline()
        timeout = Runnable { report(message) }.also { main.postDelayed(it, delay) }
    }

    private fun clearDeadline() {
        timeout?.let(main::removeCallbacks)
        timeout = null
    }

    private fun disconnected() = report(Guidance(R.string.issue_setup_wifi_lost))

    fun failedHandoff() {
        handoff = false
        if (lost) disconnected()
    }

    fun close() {
        generation++
        clearDeadline()
        waiting = false
        openSettings = false
        automatic = false
        lost = false
        handoff = false
        worker.execute {
            request?.close()
            request = null
        }
    }
}
