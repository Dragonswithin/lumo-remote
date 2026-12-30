/**
 * Watches the paired TV's app list while Shortcuts or Lumo program buttons are visible. The
 * main thread owns the current report. Reads run on workers. Failures clear stale permissions
 * and use the same backoff for both views. Nothing persists here.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.runtime.*

internal abstract class AppListModel(app: Application) : RemoteScreenModel(app) {
    private var read: (RemoteBackend.(Boolean, () -> Boolean) -> InstalledApps)? = null
    private var received: ((InstalledApps) -> Unit)? = null

    protected fun watchApps(
        fetch: RemoteBackend.(Boolean, () -> Boolean) -> InstalledApps,
        onReport: ((InstalledApps) -> Unit)? = null,
    ) {
        stopReadingApps()
        read = fetch
        received = onReport
        readInstalled()
    }

    var installedApps by mutableStateOf<InstalledApps?>(null)
        private set

    var listIssue by mutableStateOf<String?>(null)
        private set

    private val readingApps = RequestLifetime()
    private val appInterval = PollInterval(10_000)
    private val readAgain = Runnable { refreshInstalled(automatic = true) }

    fun readInstalled() {
        appInterval.reset()
        refreshInstalled(automatic = false)
    }

    private fun scheduleAppRead(error: Throwable? = null) {
        appInterval.nextAppRead(error)?.let { main.postDelayed(readAgain, it) }
    }

    /** Read on entry and resume. Schedule from completion so slow sets never queue extra polls. */
    private fun refreshInstalled(automatic: Boolean) {
        main.removeCallbacks(readAgain)
        readingApps.end()
        val visible = readingApps.capture()
        val fetch = read ?: return
        val probe = installedApps?.lumo != false
        if (!automatic) listIssue = null
        run(
            RemoteWorker.READ,
            { fetch(probe, visible) },
            {
                if (visible()) {
                    listIssue = display(it.userMessage())
                    installedApps = null
                    scheduleAppRead(it)
                }
            },
        ) { rows ->
            if (visible()) {
                listIssue = null
                installedApps = rows
                received?.invoke(rows)
                scheduleAppRead()
            }
        }
    }

    fun stopReadingApps() {
        read = null
        received = null
        readingApps.end()
        main.removeCallbacks(readAgain)
        installedApps = null
        listIssue = null
    }

    override fun leave() {
        stopReadingApps()
        super.leave()
    }
}
