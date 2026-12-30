/**
 * Hosts Shortcuts on the main thread and lists saved buttons followed by apps from this TV.
 * Each page keeps its scroll position. AddShortcutPages and AppDirectory present what can be added.
 * LibraryModel checks availability on a paired Lumo TV. A pending Play survives power-read gaps.
 * The ViewModels handle I/O, saves and launch errors.
 */
package app.lumoremote

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect

@Composable
internal fun AppsScreen(
    model: AppsModel,
    library: LibraryModel,
    tvNotice: String?,
    tv: RemoteDevice,
    shell: RemoteShellModel,
    target: String,
    navigate: (String) -> Unit,
    web: WebsiteActions,
) {
    val reading = shell.castReading(tv)
    val draft = model.draft
    val knownLumo = LocalLumoTv.current
    val lumo = knownLumo || model.installedApps?.lumo == true
    // An unread opt-in keeps an open page. Only a TV that says no closes it.
    val page = model.page.available(tv.appsAllowed, reading?.allowed != false, draft?.opens, lumo)
    val tvReady = tvNotice == null && shell.appsAvailable(tv)
    val browse = page == AppsPage.SHORTCUTS && (library.keepTitle(tv.id) ||
        tvReady && model.loaded && (lumo || library.forTv(tv.id)))
    val activity = LocalActivity.current
    LifecycleStartEffect(library, tv.id, browse) {
        if (browse) library.enter(tv.id)
        onStopOrDispose { if (browse && activity?.isChangingConfigurations != true) library.detach() }
    }
    if (browse && library.forTv(tv.id) && library.opened) {
        LibraryScreen(library, target) { navigate("remote") }
        return
    }
    val visible = page.showsInstalledApps(model.loaded, tvReady)
    LifecycleStartEffect(model, tv.id, visible, knownLumo) {
        if (visible) model.watchDirectory(tv.id, knownLumo)
        onStopOrDispose { if (visible) model.stopReadingApps() }
    }
    var discarding by remember { mutableStateOf(false) }
    val parent = model.parent(page)
    val leave = {
        val next = parent
        if (page == AppsPage.FORM) model.closeEditor()
        if (next == null) navigate("remote") else model.show(next)
    }
    val back = { if (page == AppsPage.FORM && model.dirty) discarding = true else leave() }
    BackHandler(onBack = back)
    val shown = model.buttons.remotePins(tv.appsAllowed, appCastAvailable(Build.VERSION.SDK_INT), lumo)
        .map { it.index }.toSet()
    val listed = model.buttons.listed(shown)
    val categories = remember(model.listing, lumo) {
        if (lumo) emptyMap() else webAppCategories(model.listing?.apps.orEmpty())
    }
    val positions = rememberSaveableStateHolder()
    NativeSettingsPage(
        pageTitle(page, model.category, draft),
        back = back,
        backLabel = stringResource(if (parent == null) R.string.label_remote else R.string.back),
        scroll = page == AppsPage.FORM,
    ) {
        if (!model.loaded) {
            StatusMessage(model.message.ifEmpty { stringResource(R.string.label_loading_apps) })
            if (model.message.isNotEmpty())
                SettingsButton(stringResource(R.string.label_retry), model::reload)
            return@NativeSettingsPage
        }
        if (page == AppsPage.FORM && draft != null) {
            NewShortcutForm(model, draft, navigate)
            return@NativeSettingsPage
        }
        val review = rememberTermsGuide(tv, shell::updateTerms, shell::checkTerms)
        if (model.message.isNotEmpty() && model.removing == null && draft == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusMessage(model.message, Modifier.weight(1f))
                TextButton(onClick = model::dismiss) {
                    Text(stringResource(R.string.label_dismiss))
                }
            }
        }
        positions.SaveableStateProvider("$page:${if (page == AppsPage.CATEGORY) model.category else 0}") {
            val list = rememberLazyListState()
            LaunchedEffect(model.scrollTo) {
                val id = model.scrollTo ?: return@LaunchedEffect
                // The Add shortcut button is the first item.
                list.scrollToItem(listed.indexOfFirst { it.app == id } + 1)
                model.scrolled()
            }
            LazyColumn(
                Modifier.fillMaxSize(),
                state = list,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 12.dp),
            ) {
                if (tvNotice != null && page != AppsPage.SHORTCUTS) item("notice") { SettingsNote(tvNotice) }
                when (page) {
                    AppsPage.SHORTCUTS ->
                        savedShortcuts(model, listed, tv, tvNotice, tvReady, navigate, web, library)
                    AppsPage.ADD ->
                        addShortcutPage(
                            model, tv, target, shell, lumo, tvNotice == null, review, navigate,
                            if (visible) model.installedApps?.preview() else null,
                        )
                    AppsPage.INSTALLED -> installedPage(model, tvReady, lumo, navigate, web)
                    AppsPage.WEB_APPS -> webAppPage(model, categories)
                    AppsPage.CATEGORY ->
                        appRows(categories[model.category].orEmpty(), model, tvReady, navigate, web)
                    AppsPage.CAST -> castPage(model, reading, tvReady, web)
                    AppsPage.FORM -> Unit
                }
            }
        }
    }
    ShortcutDialogs(model, tv.appsAllowed, reading?.allowed == true, navigate)
    if (discarding)
        DiscardShortcut({ discarding = false }) {
            discarding = false
            leave()
        }
    model.serverPicker?.let { ServerDialog(it, model, tvReady, web) }
}

@Composable
private fun pageTitle(page: AppsPage, category: Int, draft: CustomShortcut?): String =
    stringResource(
        when (page) {
            AppsPage.SHORTCUTS -> R.string.label_shortcuts
            AppsPage.ADD -> R.string.label_add_shortcut
            AppsPage.INSTALLED -> R.string.installed_apps
            AppsPage.WEB_APPS -> R.string.web_apps
            AppsPage.CATEGORY -> category
            AppsPage.CAST -> R.string.cast_mode
            AppsPage.FORM ->
                when (draft?.opens) {
                    "phone" -> R.string.label_phone_browser
                    "cast" -> R.string.cast_own_site
                    else -> R.string.label_tv_web_page
                }
        }
    )

private fun LazyListScope.savedShortcuts(
    model: AppsModel,
    listed: List<PinnedShortcut>,
    tv: RemoteDevice,
    tvNotice: String?,
    tvReady: Boolean,
    navigate: (String) -> Unit,
    web: WebsiteActions,
    library: LibraryModel,
) {
    // Apps the remote can't show now. Your own shortcuts stay in the main list.
    val hidden = model.buttons.pins.filter { pin -> listed.none { it.app == pin.app } }.distinctBy { it.app }
    item("create") {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsButton(
                stringResource(R.string.label_add_shortcut),
                { model.show(AppsPage.ADD) },
                Modifier.fillMaxWidth(),
                enabled = !model.saving,
                active = true,
            )
            if (library.forTv(tv.id) && tvReady) {
                SettingsButton(
                    stringResource(R.string.library_title), library::open, Modifier.fillMaxWidth(),
                    enabled = !library.playing,
                )
            }
            tvNotice?.let { SettingsNote(it) }
            if (LocalLumoTv.current && model.pendingJellyfin)
                SettingsLink(stringResource(R.string.label_edit_jellyfin_server), { navigate("jellyfin") })
            if (listed.isNotEmpty()) SectionTitle(R.string.your_shortcuts)
            else if (hidden.isEmpty() && !tvReady) SettingsNote(stringResource(R.string.shortcut_summary))
        }
    }
    items(listed, key = { "shortcut:" + it.app }) { ShortcutRow(it, model, tv, tvReady, navigate, web) }
    if (hidden.isNotEmpty()) {
        item("hidden") {
            Column {
                SectionTitle(R.string.hidden_pins)
                val lumo = LocalLumoTv.current || model.installedApps?.lumo == true
                SettingsNote(stringResource(if (lumo) R.string.hidden_stock_pins else R.string.hidden_pins_note))
            }
        }
        items(hidden, key = { "hidden:" + it.app }) { pin ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(pin.label, Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                PinButton(model, pin.app, pin.label) { model.toggle(pin.app, pin.label) }
            }
        }
    }
    reportedApps(model, tvReady, web, listed.map { it.app }.toSet())
    item("legend") { ShortcutLegend() }
}

@Composable
internal fun SectionTitle(title: Int) {
    Text(
        stringResource(title),
        Modifier.padding(top = 6.dp).semantics { heading() },
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun ShortcutRow(
    row: PinnedShortcut,
    model: AppsModel,
    tv: RemoteDevice,
    tvReady: Boolean,
    navigate: (String) -> Unit,
    web: WebsiteActions,
) {
    val (id, name) = row
    // Null for an app, which has no address to show or edit.
    val shortcut = model.buttons.custom.find { it.id == id }
    val broken = shortcut?.addressError() != null
    val destination = model.buttons.destination(id)
    val needsTv = destination != ShortcutDestination.PHONE
    val notice = destination.launchNotice(id, model)
    // While TV apps aren't allowed, a tap leads to the page that explains and allows them.
    val blocked = needsTv && !tv.appsAllowed
    val problem = if (tvReady) model.installedApps?.pinProblem(id) else null
    val enabled = !model.saving && !broken && problem == null && notice == null &&
        (!needsTv || blocked || tvReady && model.launching == null)
    val pin = @Composable { PinButton(model, id, name) { model.toggle(id, name) } }
    val stacked = LocalDensity.current.fontScale > 1.4f
    SettingsPanel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            val label = model.buttons.openLabel(id, name).text()
            Row(
                Modifier.weight(1f)
                    .clip(keyShape)
                    .alpha(if (enabled || broken) 1f else .6f)
                    .focusRing()
                    .clickable(enabled, role = Role.Button, onClickLabel = label) {
                        if (blocked) model.show(AppsPage.ADD) else model.open(id, name, web)
                    }
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ShortcutSymbol(model.kind(id))
                Column {
                    if (model.launching == id) StatusMessage(stringResource(R.string.opening_app, name))
                    else Text(name, fontWeight = FontWeight.SemiBold)
                    SettingsNote(
                        if (notice != null) notice
                        else if (problem != null) problem.text()
                        else if (broken) stringResource(R.string.label_edit_to_fix_this_address)
                        else if (shortcut == null) stringResource(model.kind(id).title)
                        else
                            stringResource(
                                R.string.label_with_detail,
                                stringResource(model.kind(id).title),
                                safeWebsite(shortcut.url),
                            )
                    )
                    if (shortcut?.jellyfin == true)
                        SettingsNote(
                            if (shortcut.serverHost.isEmpty()) stringResource(R.string.api_https_required)
                            else stringResource(R.string.server_host, shortcut.serverHost)
                        )
                    if (model.active == id) SettingsNote(stringResource(R.string.running_on_tv))
                    if (id == model.home) SettingsNote(stringResource(R.string.label_home_app))
                }
            }
            if (shortcut != null)
                IconButton(
                    onClick = {
                        if (shortcut.jellyfin) navigate("jellyfin/edit/$id") else model.begin(shortcut)
                    },
                    enabled = !model.saving,
                ) {
                    Icon(
                        painterResource(R.drawable.shortcut_edit),
                        stringResource(R.string.edit_name, name),
                        Modifier.size(20.dp),
                    )
                }
            if (!stacked) pin()
        }
        if (stacked) pin()
    }
}

@Composable
private fun ServerDialog(
    picker: ServerPicker,
    model: AppsModel,
    tvReady: Boolean,
    web: WebsiteActions,
) {
    val pin = picker == ServerPicker.PIN
    AlertDialog(
        onDismissRequest = model::closePicker,
        title = {
            Text(
                if (pin) stringResource(R.string.manage_servers)
                else stringResource(R.string.label_choose_server_to_open)
            )
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                for (server in model.servers) {
                    val host = server.serverHost.ifEmpty { safeWebsite(server.url) }
                    Text(server.name, fontWeight = FontWeight.Bold)
                    SettingsNote(host)
                    if (pin)
                        PinButton(model, server.id, server.name) {
                            model.toggle(server.id, server.name)
                        }
                    else {
                        val notice = model.buttons.destination(server.id).launchNotice(server.id, model)
                        SettingsButton(
                            notice ?: stringResource(R.string.label_open_on_tv),
                            { model.open(server.id, server.name, web) },
                            enabled = tvReady && notice == null,
                            description = notice ?: stringResource(R.string.launch_on_tv, server.name),
                        )
                    }
                }
                StatusMessage(model.message)
            }
        },
        confirmButton = {
            TextButton(onClick = model::closePicker) { Text(stringResource(R.string.label_cancel)) }
        },
    )
}
