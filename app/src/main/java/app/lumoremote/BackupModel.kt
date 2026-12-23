/**
 * Owns the foreground backup check, saved-copy list and restore selection for one remote. The
 * main thread validates the starting preset and keeps picture selections together. A worker handles
 * device and file I/O, including saving every TV and soundbar copy and the shortcuts to a document the user
 * picks and loading it back through BackupDocuments. Leaving cancels device work only.
 * Failures use fixed guidance.
 */
package app.lumoremote

import android.app.Application
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.atomic.AtomicBoolean

internal val WifiDevice.backupRoute get() = if (this == WifiDevice.TV) "tv-backups" else "bar-backups"

internal class BackupModel(
    app: Application,
    val type: WifiDevice,
    val documents: BackupDocuments,
) : RemoteScreenModel(app) {
    private val RemoteBackend.backups get() = backupsFor(type)
    val soundbar get() = type == WifiDevice.SOUNDBAR

    var offer by mutableStateOf<BackupSuggestion?>(null)
        private set
    val copies get() = documents.inventory.copies(type)
    var addresses by mutableStateOf(emptyMap<String, String>())
        private set
    var destination by mutableStateOf<BackupProfile?>(null)
        private set
    var automatic by mutableStateOf<Boolean?>(null)
        private set
    var plan by mutableStateOf<RestorePlan?>(null)
        private set
    var checked by mutableStateOf(emptySet<String>())
        private set
    var report by mutableStateOf<RestoreReport?>(null)
        private set
    var progress by mutableStateOf("")
        private set
    val busy get() = progress.isNotEmpty() || documents.busy
    var restoring by mutableStateOf(false)
        private set
    private var live = AtomicBoolean()
    private var target: String? = null
    private var interrupted: String? = null
    private var autoProblem: Pair<String, Guidance>? = null

    fun watch(id: String, input: String, volumeFor: String? = null) {
        leave()
        if (id.isBlank()) return
        target = id
        val active = AtomicBoolean(true).also { live = it }
        fun poll() {
            run(
                RemoteWorker.BACKUPS,
                { backups.observe(id, input, volumeFor, active::get) },
                {
                    autoProblem = id to it.userMessage()
                    main.postDelayed(::poll, 60_000)
                },
            ) {
                autoProblem = null
                // A linked bar with a pending recovery waits for its own remote. Leave the
                // original copies intact and do not interrupt the TV remote with a prompt.
                if (volumeFor == null) offer = it
                if (it == null) main.postDelayed(::poll, 30_000)
            }
        }
        main.postDelayed(::poll, 1000)
    }

    fun answer(suggestion: BackupSuggestion, review: Boolean, navigate: (String) -> Unit) {
        if (offer != suggestion) return
        val id = target ?: return
        offer = null
        run(RemoteWorker.BACKUPS, {
            if (suggestion.recovery) backups.archive.dismissRecovery(suggestion.copy.id)
            else backups.archive.acknowledge(suggestion.owner)
        }, {
            autoProblem = id to it.userMessage()
        }) {
            if (!review) watch(id, suggestion.copy.input)
        }
        if (review) navigate("${type.backupRoute}/${suggestion.copy.id}")
    }

    fun enter(remoteId: String, online: Boolean, requested: String?) {
        leave()
        target = remoteId
        live = AtomicBoolean(true)
        task(R.string.backup_loading, {
            Triple(library.inventory(), backups.automatic(remoteId), backups.sourceAddresses())
        }) { (list, enabled, hosts) ->
            documents.inventory = list
            addresses = hosts
            automatic = enabled
            if (online) {
                task(R.string.backup_loading, { alive -> backups.profile(remoteId, alive) }) {
                    destination = it
                    if (interrupted == remoteId) {
                        message = uiString(R.string.backup_cancelled)
                        interrupted = null
                    } else if (requested != null) {
                        review(requested)
                    } else {
                        val problem = autoProblem?.takeIf { failure -> failure.first == remoteId }
                        message = problem?.second?.let(::display).orEmpty()
                    }
                }
            }
        }
    }

    fun automatic(enabled: Boolean) {
        val id = target ?: return
        if (automatic == null || enabled == automatic) return
        task(R.string.backup_loading, {
            backups.setAutomatic(id, enabled)
        }) {
            automatic = enabled
            autoProblem = null
        }
    }

    fun previousAutomatic(copy: SettingsCopy) = soundbar && copies.firstOrNull {
        it.kind == CopyKind.AUTOMATIC && it.owner == copy.owner
    }?.id != copy.id

    fun save() {
        val remoteId = target ?: return
        if (destination == null) return
        task(R.string.backup_scanning, { active ->
            backups.save(remoteId, active, onRead = { scanned(active, it) })
            library.inventory()
        }) {
            documents.inventory = it
            message = uiString(R.string.backup_saved)
        }
    }

    fun delete(id: String) {
        if (copies.none { it.id == id }) return
        task(R.string.backup_loading, {
            backups.archive.delete(id)
            library.inventory()
        }) { documents.inventory = it }
    }

    fun review(id: String) {
        val remoteId = target ?: return
        val copy = copies.find { it.id == id } ?: return
        if (destination?.accepts(copy.owner) != true) return
        task(R.string.backup_scanning, { active ->
            backups.preview(remoteId, id, { scanned(active, it) }, active)
        }) {
            plan = it
            checked = it.selectable
        }
    }

    fun select(paths: Set<String>, add: Boolean) {
        val current = plan ?: return
        if (busy || !current.selectable.containsAll(paths)) return
        checked = current.choose(checked, paths, add)
    }

    fun startingPreset(name: String) {
        val current = plan ?: return
        if (!busy && name in current.bases && BACKUP_MODE in checked) plan = current.copy(base = name)
    }

    fun apply() {
        val remoteId = target ?: return
        val preview = plan ?: return
        val paths = checked
        if (busy || paths.isEmpty() || !preview.selectable.containsAll(paths)) return
        if (preview.newMode != null && BACKUP_MODE in paths && preview.base !in preview.bases) return
        restoring = true
        task(R.string.backup_preparing, { active ->
            val reading = { count: Int, verify: Boolean -> scanned(active, count, verify) }
            val result = backups.restore(remoteId, preview, paths, active, reading) { index, total ->
                main.post { if (active()) progress = uiString(R.string.backup_progress, index, total) }
            }
            result to library.inventory()
        }) { (result, list) ->
            restoring = false
            documents.inventory = list
            report = result
            plan = null
        }
    }

    private fun scanned(active: () -> Boolean, count: Int, verify: Boolean = false) {
        main.post {
            val label = if (verify) R.string.backup_verifying else R.string.backup_found_count
            if (active()) progress = uiString(label, count)
        }
    }

    fun list() {
        if (busy) return
        dismiss()
        plan = null
        report = null
        checked = emptySet()
    }

    private fun <T> task(
        @StringRes label: Int,
        action: RemoteBackend.(() -> Boolean) -> T,
        receive: (T) -> Unit,
    ) {
        if (progress.isNotEmpty()) return
        val current = live
        progress = uiString(label)
        dismiss()
        run(
            RemoteWorker.BACKUPS,
            {
                check(current.get())
                action(current::get)
            },
            {
                restoring = false
                progress = ""
                message = display(it.userMessage())
            },
        ) {
            progress = ""
            receive(it)
        }
    }

    override fun leave() {
        live.set(false)
        super.leave()
        if (restoring) interrupted = target
        restoring = false
        progress = ""
        target = null
        automatic = null
        offer = null
        addresses = emptyMap()
        destination = null
        plan = null
        report = null
        checked = emptySet()
    }
}
