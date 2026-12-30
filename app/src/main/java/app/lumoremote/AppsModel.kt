/**
 * Owns the Shortcuts pages, shortcut edits, pins and server selection on the main thread. Drafts
 * stay in memory for this TV. DeviceStore commits validated edits on a worker. A saved edit or pin
 * change shows no confirmation. Failed saves leave the editor open, report why and reload the list, in
 * case a settings file changed it. Catalog, launch and Cast checks run independently of remote commands.
 * RemotePinsModel owns the order and names of the buttons on the remote.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.runtime.*

/** The pages behind the remote's grid button. FORM holds a new website, before it is saved. */
internal enum class AppsPage {
    SHORTCUTS,
    ADD,
    INSTALLED,
    WEB_APPS,
    CATEGORY,
    CAST,
    FORM,
}

/** The three app views share one read. Leaving them or changing TVs ends it. */
internal fun AppsPage.showsInstalledApps(loaded: Boolean, tvReady: Boolean) =
    loaded && tvReady && (this == AppsPage.SHORTCUTS || this == AppsPage.ADD || this == AppsPage.INSTALLED)

/** The page to show: one that needs TV apps or casting falls back to where they are allowed. */
internal fun AppsPage.available(tvApps: Boolean, cast: Boolean, opens: String?): AppsPage {
    val usable =
        when (this) {
            AppsPage.SHORTCUTS, AppsPage.ADD -> true
            AppsPage.INSTALLED, AppsPage.WEB_APPS, AppsPage.CATEGORY -> tvApps
            AppsPage.CAST -> tvApps && cast
            AppsPage.FORM -> opens == "phone" || opens != null && tvApps && (cast || opens != "cast")
        }
    return if (usable) this else AppsPage.ADD
}

internal enum class ServerPicker {
    OPEN,
    PIN,
}

private data class ShortcutPage(
    val saved: ShortcutList,
    val catalog: CatalogListing,
    val home: String,
    val pendingJellyfin: Boolean,
)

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

    var pendingJellyfin by mutableStateOf(false)
        private set

    var page by mutableStateOf(AppsPage.SHORTCUTS)
        private set

    var category by mutableIntStateOf(R.string.category_streaming_services)
        private set

    var serverPicker by mutableStateOf<ServerPicker?>(null)
        private set

    var draft by mutableStateOf<CustomShortcut?>(null)
        private set

    var pinNew by mutableStateOf(true)
        private set

    var errors by mutableStateOf(ShortcutErrors())
        private set

    var removing by mutableStateOf<CustomShortcut?>(null)
        private set

    /** A shortcut the page should scroll to once. */
    var scrollTo by mutableStateOf<String?>(null)
        private set

    var checkingCast by mutableStateOf(false)
        private set

    /** The Cast settings page was opened from here, so leaving it returns here. */
    var reviewingCast = false
        private set

    val servers
        get() = buttons.custom.filter { it.jellyfin }

    fun kind(id: String) =
        buttons.kind(id, listing?.apps.orEmpty().filter { it.installed }.map { it.id }.toSet())

    fun lumoWebsite(id: String) =
        buttons.lumoWebsite(id, listing?.apps?.any { it.id == id && it.webPage } == true)

    private var target = ""
    private var savedId = ""
    private var editId = ""
    private var original: CustomShortcut? = null
    val dirty
        get() = draft != original || draft != null && !pinNew

    fun enter(id: String) {
        if (target == id && loaded) return
        if (target != id) {
            stopReadingApps()
            closeEditor()
            page = AppsPage.SHORTCUTS
            loaded = false
            serverPicker = null
            buttons = ShortcutList(emptyList(), emptyList())
            target = id
        }
        reload()
    }

    fun reload() {
        run(RemoteWorker.CATALOG, {
            ShortcutPage(shortcuts(), catalog.list(), homeId(), jellyfin.settings(null).connection.enabled)
        }) { (saved, cached, selected, pending) ->
            buttons = saved
            loaded = true
            home = selected
            pendingJellyfin = pending
            listing = cached
            val edit = draft?.id
            if (edit != null && edit.isNotBlank() && saved.custom.none { it.id == edit })
                closeEditor()
            saved.custom.find { it.id == editId }?.let(::begin)
            editId = ""
            if (saved.custom.any { it.id == savedId }) {
                page = AppsPage.SHORTCUTS
                scrollTo = savedId
            }
            savedId = ""
        }
        foreground()
    }

    private fun foreground() {
        val id = target
        val valid = operationActive()
        run(RemoteWorker.READ, { tvState(id, active = valid).shortcut }, { active = null }) { active = it }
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
        val id = target
        val probe = installedApps?.lumo != false
        if (!automatic) listIssue = null
        run(
            RemoteWorker.READ,
            { installed(id, probe, visible) },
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
                active = rows.active
                scheduleAppRead()
            }
        }
    }

    fun stopReadingApps() {
        readingApps.end()
        main.removeCallbacks(readAgain)
        installedApps = null
        listIssue = null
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
        scrollTo = null
        dismiss()
    }

    /** Opens the first page, and the editor for [shortcut] when the remote asks for it. */
    fun start(shortcut: String = "") {
        closeEditor()
        show(AppsPage.SHORTCUTS)
        editId = shortcut
    }

    fun browse(@androidx.annotation.StringRes id: Int) {
        category = id
        show(AppsPage.CATEGORY)
    }

    /** The page behind this one, or null for the remote. */
    fun parent(from: AppsPage): AppsPage? =
        when (from) {
            AppsPage.SHORTCUTS -> null
            AppsPage.ADD -> AppsPage.SHORTCUTS
            AppsPage.INSTALLED, AppsPage.WEB_APPS, AppsPage.CAST -> AppsPage.ADD
            AppsPage.CATEGORY -> AppsPage.WEB_APPS
            AppsPage.FORM -> if (draft?.opens == "cast") AppsPage.CAST else AppsPage.ADD
        }

    fun scrolled() {
        scrollTo = null
    }

    fun reviewCast(navigate: (String) -> Unit) {
        reviewingCast = true
        navigate(TV_CAST_MENU)
    }

    fun castReviewed() {
        reviewingCast = false
    }

    fun checkCast() {
        if (checkingCast) return
        val id = target
        val active = operationActive()
        dismiss()
        checkingCast = true
        run(
            RemoteWorker.READ,
            { checkCastReceiver(id, active) },
            {
                checkingCast = false
                message = display(it.userMessage())
            },
        ) { mirroring ->
            checkingCast = false
            message = uiString(if (mirroring) R.string.cast_receiver_busy else R.string.cast_receiver_ready)
        }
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
            if (
                home.any(Char::isLetter) &&
                    it.custom.none { row -> row.id == home && row.opens == "tv" }
            )
                home = ""
            done()
        }
    }

    fun toggle(id: String, name: String) {
        val adding = buttons.pins.none { it.app == id }
        if (adding && shortcutNameError(name) != null) {
            message = uiString(R.string.pin_name_too_long)
            return
        }
        save(buttons.toggled(id, name)) { serverPicker = null }
    }

    fun begin(row: CustomShortcut) {
        if (row.jellyfin) return
        original = row.editorDraft()
        draft = original
        errors = row.errors()
        pinNew = true
        dismiss()
    }

    fun create(row: CustomShortcut) {
        show(AppsPage.FORM)
        begin(row)
        errors = ShortcutErrors()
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
        removing = null
        dismiss()
    }

    fun submit(navigate: (String) -> Unit) {
        val form = draft ?: return
        errors = form.errors()
        if (errors.first != null) return
        val creating = form.id.isEmpty()
        val toRemote = creating && pinNew
        val updated = buttons.editShortcut(form, toRemote)
        save(updated) {
            closeEditor()
            if (creating) show(AppsPage.SHORTCUTS)
            if (toRemote) navigate("remote") else if (creating) scrollTo = updated.custom.last().id
        }
    }

    fun askRemove(row: CustomShortcut) {
        closeEditor()
        removing = row
    }

    fun remove() {
        val row = removing ?: return
        if (row !in buttons.custom) return
        save(buttons.withoutShortcut(row.id)) {
            closeEditor()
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
        show(AppsPage.SHORTCUTS)
    }

    fun open(id: String, name: String, web: WebsiteActions) {
        closePicker()
        if (!web.open(buttons, id)) launchApp(target, id, name, ::foreground)
    }

    override fun leave() {
        super.leave()
        stopReadingApps()
        loaded = false
        saving = false
        refreshing = false
        active = null
        checkingCast = false
        removing = null
    }
}
