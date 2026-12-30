/**
 * Watches the paired TV's app list while Shortcuts or Lumo program buttons are visible. The
 * main thread owns the current report. Reads run on workers. The picker requires a fresh list.
 * A saved button remembers explicit refusals during this visit. Nothing persists here.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.runtime.*

/** A fresh directory is required to suggest a program. A saved button needs a definite reason
 * to disable it. A failed or incomplete read says nothing about programs omitted from it. */
internal enum class AppListUse {
    DIRECTORY, BUTTONS;

    fun update(previous: InstalledApps?, result: InstalledApps?): InstalledApps? {
        if (this == DIRECTORY || previous == null || result?.complete == true) return result
        if (result == null) return previous
        val reported = result.programs.map { it.id }.toSet()
        return result.copy(
            programs = result.programs + previous.programs.filterNot { it.id in reported },
            complete = previous.complete,
        )
    }

    fun problem(list: InstalledApps?, id: String, failed: Boolean): Guidance? {
        if (this == BUTTONS && list?.complete != true)
            return list?.programs?.firstOrNull { it.id == id }?.problem
        if (list?.lumo != true)
            return Guidance(if (failed) R.string.app_list_partial else R.string.label_loading_apps)
        return list.pinProblem(id)
    }

    fun delay(interval: PollInterval, error: Throwable? = null): Long? =
        if (this == BUTTONS) 60_000L else interval.nextAppRead(error)
}

internal abstract class AppListModel(app: Application, private val use: AppListUse) : RemoteScreenModel(app) {
    private var read: (RemoteBackend.(Boolean, () -> Boolean) -> InstalledApps)? = null
    private var received: ((InstalledApps) -> Unit)? = null

    protected fun watchApps(
        fetch: RemoteBackend.(Boolean, () -> Boolean) -> InstalledApps,
        onReport: ((InstalledApps) -> Unit)? = null,
    ) {
        stopReadingApps(keepReport = use == AppListUse.BUTTONS)
        read = fetch
        received = onReport
        readInstalled()
    }

    var installedApps by mutableStateOf<InstalledApps?>(null)
        private set

    var listIssue by mutableStateOf<String?>(null)
        private set

    fun programProblem(id: String) = use.problem(installedApps, id, listIssue != null)

    private val readingApps = RequestLifetime()
    private val appInterval = PollInterval(10_000)
    private val readAgain = Runnable { refreshInstalled(automatic = true) }

    fun readInstalled() {
        appInterval.reset()
        refreshInstalled(automatic = false)
    }

    private fun scheduleAppRead(error: Throwable? = null) {
        use.delay(appInterval, error)?.let { main.postDelayed(readAgain, it) }
    }

    /** Read on entry and resume. Schedule from completion so slow sets never queue extra polls. */
    protected fun refreshInstalled(automatic: Boolean, onSuccess: () -> Unit = {}) {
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
                    installedApps = use.update(installedApps, null)
                    scheduleAppRead(it)
                }
            },
        ) { rows ->
            if (visible()) {
                listIssue = null
                installedApps = use.update(installedApps, rows)
                received?.invoke(rows)
                onSuccess()
                scheduleAppRead()
            }
        }
    }

    fun stopReadingApps(keepReport: Boolean = false) {
        read = null
        received = null
        readingApps.end()
        main.removeCallbacks(readAgain)
        if (!keepReport) installedApps = null
        listIssue = null
    }

    override fun leave() {
        stopReadingApps()
        super.leave()
    }
}
