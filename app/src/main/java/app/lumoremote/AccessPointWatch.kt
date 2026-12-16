/**
 * Schedules read-only checks while one Network screen is visible. The main thread owns the timer
 * and display. The read queue does all device I/O. Closing drops in-flight results. Nothing is
 * persisted. A missed read immediately invalidates the last known broadcast state.
 */
package app.lumoremote

import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean

internal class AccessPointWatch(
    private val current: () -> SetupWifiStatus?,
    private val checking: () -> Boolean,
    private val read: (SetupWifiStatus) -> SetupWifiStatus,
    private val update: (SetupWifiStatus) -> Unit,
) : AutoCloseable, Runnable {
    private val main = Handler(Looper.getMainLooper())
    private val active = AtomicBoolean(true)

    init {
        schedule()
    }

    private fun schedule() {
        main.postDelayed(this, if (checking()) 800L else 10_000L)
    }

    override fun run() {
        val previous = current() ?: return
        RemoteWorker.READ.executor.execute {
            if (!active.get()) return@execute
            val next = runCatching { read(previous) }.getOrElse {
                previous.copy(hotspot = null, canChange = false)
            }
            main.post {
                if (active.get() && current() === previous) {
                    update(next)
                    schedule()
                }
            }
        }
    }

    override fun close() {
        active.set(false)
        main.removeCallbacks(this)
    }
}
