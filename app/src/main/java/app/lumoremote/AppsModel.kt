/**
 * Owns app browsing, shortcut edits, pin order and server selection on the main thread. Drafts stay
 * in memory for this TV. DeviceStore commits validated edits on a worker. A saved edit or pin
 * change shows no confirmation. Failed saves leave the editor open, report why and reload the list, in
 * case a settings file changed it. Catalog and launch checks run independently of remote commands.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.runtime.*

internal enum class AppsPage {
    CATALOG,
    PINNED,
    SHORTCUTS,
}

internal enum class ServerPicker {
    OPEN,
    PIN,
}

internal class AppsModel(app: Application) : RemoteScreenModel(app) {
    var buttons by mutableStateOf(ShortcutList(emptyList(), emptyList()))
        private set

    var listing by mutableStateOf<CatalogListing?>(null)
        private set

    var active by mutableStateOf<String?>(null)
        private set

    var loaded by mutableStateOf(false)
        private set

    var saving by mutableStateOf(false)
        private set

    var refreshing by mutableStateOf(false)
        private set

    var home by mutableStateOf("")
        private set

    var page by mutableStateOf(AppsPage.CATALOG)
        private set

    var query by mutableStateOf("")
        private set

    var expanded by mutableStateOf(emptySet<Int>())
        private set

    var reorder by mutableStateOf(false)
        private set

    var serverPicker by mutableStateOf<ServerPicker?>(null)
        private set

    var draft by mutableStateOf<CustomShortcut?>(null)
        private set

    var pinNew by mutableStateOf(true)
        private set

    var errors by mutableStateOf(ShortcutErrors())
        private set

    var rename by mutableStateOf<Int?>(null)
        private set

    var label by mutableStateOf("")
        private set

    var labelError by mutableStateOf<Guidance?>(null)
        private set

    var removing by mutableStateOf<CustomShortcut?>(null)
        private set

    var scrollTo by mutableStateOf<Int?>(null)
        private set

    var savedId by mutableStateOf("")
        private set

    val servers
        get() = buttons.custom.filter { it.jellyfin }

    private var target = ""
    private var original: CustomShortcut? = null
    val dirty
        get() = draft != original || draft != null && !pinNew

    fun enter(id: String) {
        if (target == id && loaded) return
        if (target != id) {
            closeEditor()
            page = AppsPage.CATALOG
            loaded = false
            query = ""
            expanded = emptySet()
            serverPicker = null
            reorder = false
            buttons = ShortcutList(emptyList(), emptyList())
            target = id
        }
        reload()
    }

    fun reload() {
        run(RemoteWorker.CATALOG, { Triple(shortcuts(), catalog.list(), homeId()) }) {
            (saved, cached, selected) ->
            buttons = saved
            loaded = true
            home = selected
            listing = cached
            val edit = draft?.id
            if (edit != null && edit.isNotBlank() && saved.custom.none { it.id == edit })
                closeEditor()
            val position = saved.custom.indexOfFirst { it.id == savedId }
            if (position >= 0) {
                page = AppsPage.SHORTCUTS
                scrollTo = position + 1
            }
            if (saved.pins.size < 2) reorder = false
        }
        foreground()
    }

    private fun foreground() {
        val id = target
        run(RemoteWorker.READ, { tvState(id).app }, { active = null }) { active = it }
    }

    fun downloadList() = changeCatalog {
        catalog.downloadList().also { if (!it.updateFailed) RemoteMonitor.changed() }
    }

    fun saveIcons(options: ArtworkOptions) = changeCatalog {
        saveArtwork(options)
        catalog.list()
    }

    fun clearDownloads() = changeCatalog {
        saveArtwork(ArtworkOptions())
        catalog.clearDownloads()
        RemoteMonitor.changed()
        catalog.list()
    }

    private fun changeCatalog(action: RemoteBackend.() -> CatalogListing) {
        if (refreshing) return
        refreshing = true
        run(
            RemoteWorker.CATALOG,
            {
                try {
                    action()
                } finally {
                    main.post { ArtworkModel.invalidate() }
                }
            },
            {
                refreshing = false
                message = display(it.userMessage())
                reload()
            },
        ) {
            listing = it
            refreshing = false
        }
    }

    fun show(next: AppsPage) {
        page = next
        reorder = false
        scrollTo = null
        savedId = ""
        dismiss()
    }

    fun search(text: String) {
        query = text.take(128)
        scrollTo = 0
    }

    fun expand(@androidx.annotation.StringRes category: Int) {
        expanded = if (category in expanded) expanded - category else expanded + category
    }

    fun scrolled() {
        scrollTo = null
    }

    fun toggleReorder() {
        reorder = !reorder
    }

    private fun save(updated: ShortcutList, done: () -> Unit = {}) {
        if (saving || !loaded) return
        updated.limitError()?.let {
            message = display(it)
            return
        }
        val id = target
        val shown = buttons
        saving = true
        dismiss()
        run(
            RemoteWorker.MUTATION,
            { saveApps(id, shown, updated) },
            {
                saving = false
                message = display(it.userMessage())
                reload()
            },
        ) {
            buttons = it
            saving = false
            if (it.pins.size < 2) reorder = false
            if (
                home.any(Char::isLetter) &&
                    it.custom.none { row -> row.id == home && row.opens == "tv" }
            )
                home = ""
            done()
        }
    }

    fun move(from: Int, to: Int) {
        val updated = buttons.moved(from, to)
        if (updated == buttons) return
        save(updated)
    }

    fun toggle(id: String, name: String) {
        val adding = buttons.pins.none { it.app == id }
        if (adding && shortcutNameError(name) != null) {
            message = uiString(R.string.pin_name_too_long)
            return
        }
        save(buttons.toggled(id, name)) { serverPicker = null }
    }

    fun rename(index: Int) {
        label = buttons.pins.getOrNull(index)?.label ?: return
        labelError = null
        rename = index
        dismiss()
    }

    fun label(value: String) {
        label = value.take(128)
        labelError = null
    }

    fun saveName() {
        val index = rename ?: return
        labelError = shortcutNameError(label)
        if (labelError != null) return
        val pins =
            buttons.pins.mapIndexed { i, pin ->
                if (i == index) pin.copy(label = shortcutName(label)) else pin
            }
        save(buttons.copy(pins = pins)) { closeEditor() }
    }

    fun begin(row: CustomShortcut? = null) {
        if (row?.jellyfin == true) return
        original = (row ?: CustomShortcut("", "", "", "")).editorDraft()
        draft = original
        if (row != null) errors = row.errors()
        pinNew = true
        dismiss()
    }

    fun edit(value: CustomShortcut) {
        val current = draft ?: return
        if (saving) return
        val updated =
            current.copy(
                name = value.name.take(128),
                url = value.url,
                opens = value.opens,
            ).editorDraft()
        draft = updated
        if (errors.first != null) errors = updated.errors()
        dismiss()
    }

    fun pin(value: Boolean) {
        pinNew = value
    }

    fun closeEditor() {
        original = null
        draft = null
        pinNew = true
        errors = ShortcutErrors()
        rename = null
        label = ""
        labelError = null
        removing = null
        dismiss()
    }

    fun submit() {
        val form = draft ?: return
        errors = form.errors()
        if (errors.first != null) return
        val updated = buttons.editShortcut(form, pinNew)
        val index =
            updated.custom.indexOfFirst { it.id == form.id }.takeIf { it >= 0 }
                ?: updated.custom.lastIndex
        save(updated) {
            closeEditor()
            if (page == AppsPage.CATALOG) show(AppsPage.SHORTCUTS)
            scrollTo = index + 1
        }
    }

    fun askRemove(row: CustomShortcut) {
        removing = row
        dismiss()
    }

    fun remove() {
        val row = removing ?: return
        if (row !in buttons.custom) return
        save(buttons.withoutShortcut(row.id)) {
            closeEditor()
            savedId = ""
        }
    }

    fun chooseServer(action: ServerPicker, navigate: (String) -> Unit, web: WebsiteActions) {
        val one = servers.singleOrNull()
        when {
            servers.isEmpty() ->
                navigate(if (action == ServerPicker.PIN) "jellyfin/pin" else "jellyfin")
            one == null -> serverPicker = action
            action == ServerPicker.PIN -> toggle(one.id, one.name)
            else -> open(one.id, one.name, web)
        }
    }

    fun closePicker() {
        serverPicker = null
    }

    fun serverSaved(id: String) {
        savedId = id
        dismiss()
    }

    fun open(id: String, name: String, web: WebsiteActions) {
        closePicker()
        if (!web.open(buttons, id)) launchApp(target, id, name, ::foreground)
    }

    override fun leave() {
        super.leave()
        loaded = false
        saving = false
        refreshing = false
        active = null
        savedId = ""
        removing = null
    }
}
