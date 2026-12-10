/**
 * Loads the catalog and edits shortcuts from worker queues. DeviceStore owns persisted edits.
 * Foreground app reads and launches use the selected TV. Failed operations report to the open page.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.runtime.*

internal class AppsModel(app: Application) : RemoteScreenModel(app) {
    var buttons by mutableStateOf(ShortcutList(emptyList(), emptyList()))
        private set

    var listing by mutableStateOf<CatalogListing?>(null)
        private set

    var active by mutableStateOf<String?>(null)
        private set

    var saving by mutableStateOf(false)
        private set

    var refreshing by mutableStateOf(false)
        private set

    var standby by mutableStateOf(false)
        private set

    private var target = ""

    fun enter(id: String) {
        if (target == id) return
        leave()
        target = id
        run(RemoteWorker.READ, { shortcuts() to catalog.list() }) { (saved, cached) ->
            buttons = saved
            listing = cached
            refresh(false)
        }
        run(RemoteWorker.READ, { device(id, "tv").power() }, {}) { standby = it == "off" }
        foreground()
    }

    private fun foreground() {
        val id = target
        run(RemoteWorker.READ, { foregroundApp(id) }, { active = null }) { active = it }
    }

    fun refresh(force: Boolean) {
        if (refreshing) return
        refreshing = true
        run(
            RemoteWorker.CATALOG,
            { catalog.refresh(force) },
            {
                refreshing = false
                message = it.localizedMessage.orEmpty()
            },
        ) {
            listing = it
            refreshing = false
        }
    }

    fun save(
        pins: List<PinnedShortcut>,
        custom: List<CustomShortcut> = buttons.custom,
        done: () -> Unit = {},
    ) {
        if (saving) return
        val id = target
        saving = true
        message = ""
        run(
            RemoteWorker.MUTATION,
            { saveApps(id, ShortcutList(pins, custom)) },
            {
                saving = false
                message = it.localizedMessage.orEmpty()
            },
        ) {
            buttons = it
            saving = false
            done()
        }
    }

    fun open(id: String, phone: (String) -> Unit) {
        val remote = target
        if (buttons.custom.any { it.id == id && it.opens == "phone" })
            run(RemoteWorker.READ, { phoneShortcut(id) }) { it?.let(phone) }
        else run(RemoteWorker.LAUNCH, { launch(remote, id) }) { foreground() }
    }

    override fun leave() {
        super.leave()
        target = ""
        saving = false
        refreshing = false
        standby = false
        active = null
    }
}
