/**
 * Owns the selected TV's shortcut buttons on the remote and their editing state on the main
 * thread. Edits show at once and are saved in order on the mutation worker. A failed save reports
 * why and reloads the saved buttons. DeviceStore also keeps the two one-time tips, for every TV on
 * the phone. Launches belong to DeviceRemoteModel.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.runtime.*

/** Saved once the user has started editing, so the tip about holding a button goes away. */
internal const val PINS_EDITED = "pins_edited"
/** Saved once the user removes the Add Shortcut box from an empty remote. */
internal const val ADD_SHORTCUT_HIDDEN = "add_shortcut_hidden"

internal data class RemotePins(
    val buttons: ShortcutList,
    val installed: Set<String>,
    val hint: Boolean,
    val offerAdd: Boolean,
)

/** A button taken off the remote, with its place for Undo. */
internal data class RemovedPin(val pin: PinnedShortcut, val index: Int)

internal class RemotePinsModel(app: Application) : AppListModel(app, AppListUse.BUTTONS) {
    private var saved by mutableStateOf<RemotePins?>(null)
    private var target = ""

    val loaded
        get() = saved != null

    val buttons
        get() = saved?.buttons ?: ShortcutList(emptyList(), emptyList())

    val hint
        get() = saved?.hint == true

    val offerAdd
        get() = saved?.offerAdd == true

    var editing by mutableStateOf(false)
        private set

    var removed by mutableStateOf<RemovedPin?>(null)
        private set

    var renaming by mutableStateOf<Int?>(null)
        private set

    var label by mutableStateOf("")
        private set

    var labelError by mutableStateOf<Guidance?>(null)
        private set

    fun kind(id: String) = buttons.kind(id, saved?.installed.orEmpty())

    fun watchButtons(id: String) {
        val pinned = buttons.pins.map { it.app }.toSet()
        watchApps({ _, visible ->
            val list = device(id, "tv").whileActive(visible).lumoPrograms()
            list.copy(programs = list.programs.filter { it.id in pinned })
        })
    }

    fun launchRefused(id: String, explain: (Guidance) -> Unit) {
        refreshInstalled(automatic = false) { programProblem(id)?.let(explain) }
    }

    fun enter(id: String) {
        if (id == target) return
        leave()
        target = id
        load()
    }

    private fun load() {
        val id = target
        run(RemoteWorker.READ, { remotePins() }) { if (id == target) saved = it }
    }

    fun startEditing() {
        if (editing || !loaded) return
        editing = true
        if (hint) finishTip(PINS_EDITED) { it.copy(hint = false) }
    }

    fun finishEditing() {
        editing = false
        closeName()
    }

    fun hideAdd() = finishTip(ADD_SHORTCUT_HIDDEN) { it.copy(offerAdd = false) }

    private fun finishTip(name: String, change: (RemotePins) -> RemotePins) {
        saved = saved?.let(change)
        run(RemoteWorker.MUTATION, { finishTip(name) })
    }

    private fun save(updated: ShortcutList) {
        val id = target
        val shown = buttons
        if (updated == shown) return
        saved = saved?.copy(buttons = updated)
        dismiss()
        run(
            RemoteWorker.MUTATION,
            { saveApps(id, shown, updated) },
            {
                message = display(it.userMessage())
                removed = null
                load()
            },
        )
    }

    fun reorder(order: List<Int>) {
        removed = null
        save(buttons.reordered(order))
    }

    fun remove(index: Int) {
        val pin = buttons.pins.getOrNull(index) ?: return
        save(buttons.copy(pins = buttons.pins.filterIndexed { i, _ -> i != index }))
        removed = RemovedPin(pin, index)
    }

    fun undoRemove() {
        val (pin, index) = removed ?: return
        removed = null
        save(buttons.copy(pins = buttons.pins.toMutableList().apply { add(index.coerceAtMost(size), pin) }))
    }

    fun forgetRemoved() {
        removed = null
    }

    fun rename(index: Int) {
        label = buttons.pins.getOrNull(index)?.label ?: return
        labelError = null
        renaming = index
    }

    fun label(value: String) {
        label = value.take(128)
        labelError = null
    }

    fun saveName() {
        val index = renaming ?: return
        labelError = shortcutNameError(label)
        if (labelError != null) return
        val name = shortcutName(label)
        save(buttons.copy(pins = buttons.pins.mapIndexed { i, pin -> if (i == index) pin.copy(label = name) else pin }))
        closeName()
    }

    fun closeName() {
        renaming = null
        label = ""
        labelError = null
    }

    override fun leave() {
        super.leave()
        target = ""
        saved = null
        removed = null
        finishEditing()
    }
}
