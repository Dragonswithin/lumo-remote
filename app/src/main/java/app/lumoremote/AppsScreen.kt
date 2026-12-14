/**
 * Displays the TV app switch, catalog, pins and shortcuts on the main thread. Direct pin management
 * returns to the remote. Lists retain scroll positions. The ViewModel handles I/O, saves and launch
 * errors.
 */
package app.lumoremote

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

@Composable
internal fun AppsScreen(
    model: AppsModel,
    tvNotice: String?,
    tv: RemoteDevice,
    shell: RemoteShellModel,
    target: String,
    directPins: Boolean,
    navigate: (String) -> Unit,
    web: WebsiteActions,
) {
    val catalog = rememberLazyListState()
    val pins = rememberLazyListState()
    val shortcuts = rememberLazyListState()
    val page = if (directPins) AppsPage.PINNED else model.page
    val list =
        when (page) {
            AppsPage.CATALOG -> catalog
            AppsPage.PINNED -> pins
            AppsPage.SHORTCUTS -> shortcuts
        }
    val dragging by list.interactionSource.collectIsDraggedAsState()
    val focus = LocalFocusManager.current
    LaunchedEffect(dragging) { if (dragging) focus.clearFocus() }
    val tvReady = tvNotice == null && shell.appsAvailable(tv)
    val backToRemote = directPins || page == AppsPage.CATALOG
    val back: () -> Unit = {
        if (backToRemote) navigate("remote") else model.show(AppsPage.CATALOG)
    }
    BackHandler(onBack = back)
    val title =
        when (page) {
            AppsPage.CATALOG -> stringResource(R.string.shortcut_apps)
            AppsPage.PINNED -> stringResource(R.string.label_on_the_remote)
            AppsPage.SHORTCUTS -> stringResource(R.string.label_custom_shortcuts)
        }
    NativeSettingsPage(
        title,
        back = back,
        backLabel =
            stringResource(if (backToRemote) R.string.label_remote else R.string.shortcut_apps),
        scroll = false,
    ) {
        if (!model.loaded) {
            StatusMessage(model.message.ifEmpty { stringResource(R.string.label_loading_apps) })
            if (model.message.isNotEmpty())
                SettingsButton(stringResource(R.string.label_retry), model::reload)
            return@NativeSettingsPage
        }
        val review = rememberTermsGuide(tv, shell::updateTerms, shell::checkTerms)
        val requirement =
            @Composable {
                if (tv.appsEnabled) TvTermsHelp(tv, review, tvNotice == null)
                else if (page != AppsPage.CATALOG)
                    SettingsNote(stringResource(R.string.tv_apps_paused))
            }
        LaunchedEffect(model.scrollTo, list) {
            val position = model.scrollTo ?: return@LaunchedEffect
            list.scrollToItem(position)
            model.scrolled()
        }
        if (
            model.message.isNotEmpty() &&
                model.removing == null &&
                model.draft == null &&
                model.rename == null
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusMessage(model.message, Modifier.weight(1f))
                if (model.undo != null)
                    TextButton(onClick = model::undoPins, enabled = !model.saving) {
                        Text(stringResource(R.string.label_undo))
                    }
                TextButton(onClick = model::dismiss) {
                    Text(stringResource(R.string.label_dismiss))
                }
            }
        }
        var destination by remember { mutableStateOf<Int?>(null) }
        LazyColumn(
            Modifier.fillMaxSize(),
            state = list,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 12.dp),
        ) {
            when (page) {
                AppsPage.CATALOG -> {
                    item("search") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (model.query.isBlank()) {
                                PreferenceSwitch(
                                    stringResource(R.string.tv_apps_switch),
                                    target,
                                    tv.appsEnabled,
                                    !shell.switching,
                                ) {
                                    shell.setTvApps(tv.id, it)
                                }
                                StatusMessage(shell.message)
                                if (!tv.appsEnabled && !tv.termsPending)
                                    SettingsNote(stringResource(R.string.tv_terms_reset))
                            }
                            requirement()
                            AppsSearch(model, tvNotice)
                            if (model.query.isBlank())
                                SettingsLink(
                                    stringResource(
                                        if (tv.appsAllowed) R.string.label_home_app
                                        else R.string.home_input
                                    ),
                                    { navigate("monitor/apps") },
                                    detail =
                                        stringResource(
                                            if (tv.appsAllowed) R.string.home_app_summary
                                            else R.string.home_input_summary
                                        ),
                                    enabled = !shell.switching,
                                )
                        }
                    }
                    catalogRows(model, tvReady, navigate, web)
                }
                AppsPage.PINNED -> {
                    item("order") {
                        Column {
                            requirement()
                            if (model.buttons.pins.isEmpty()) {
                                SettingsNote(stringResource(R.string.no_pinned_apps))
                                SettingsButton(
                                    stringResource(R.string.label_browse_tv_apps),
                                    {
                                        model.show(AppsPage.CATALOG)
                                        if (directPins) navigate("apps")
                                    },
                                )
                            } else if (model.buttons.pins.size > 1) {
                                SettingsButton(
                                    if (model.reorder) stringResource(R.string.label_done)
                                    else stringResource(R.string.label_reorder_pins),
                                    model::toggleReorder,
                                    enabled = !model.saving,
                                )
                                if (model.reorder)
                                    SettingsNote(stringResource(R.string.reorder_guide))
                            }
                            tvNotice?.let { SettingsNote(it) }
                        }
                    }
                    val keys = pinKeys(model.buttons.pins)
                    itemsIndexed(model.buttons.pins, key = { i, _ -> keys[i] }) { index, _ ->
                        PinRow(
                            model,
                            index,
                            list,
                            tvReady,
                            destination,
                            { destination = it },
                            web,
                        )
                    }
                }
                AppsPage.SHORTCUTS -> {
                    item("create") {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            requirement()
                            SettingsButton(
                                stringResource(R.string.label_add_shortcut),
                                { model.begin() },
                                Modifier.fillMaxWidth(),
                                enabled = !model.saving,
                                active = true,
                            )
                            tvNotice?.let { SettingsNote(it) }
                            if (model.buttons.custom.isEmpty()) {
                                SettingsNote(stringResource(R.string.shortcut_summary))
                            }
                        }
                    }
                    items(model.buttons.custom, key = { "shortcut:" + it.id }) {
                        ShortcutRow(it, model, tvReady, navigate, web)
                    }
                }
            }
        }
    }
    ShortcutDialogs(model)
    model.serverPicker?.let { ServerDialog(it, model, tvReady, web) }
}

@Composable
private fun AppsSearch(model: AppsModel, tvNotice: String?) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            model.query,
            model::search,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(stringResource(R.string.label_search_tv_apps)) },
            shape = keyShape,
        )
        if (model.query.isNotEmpty()) {
            TextButton(onClick = { model.search("") }) {
                Text(stringResource(R.string.label_clear_search))
            }
        } else {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.height(IntrinsicSize.Min),
            ) {
                SettingsLink(
                    stringResource(R.string.label_on_the_remote),
                    { model.show(AppsPage.PINNED) },
                    Modifier.weight(1f).fillMaxHeight(),
                    detail = stringResource(R.string.pin_count, model.buttons.pins.size),
                )
                SettingsLink(
                    stringResource(R.string.label_shortcuts),
                    { model.show(AppsPage.SHORTCUTS) },
                    Modifier.weight(1f).fillMaxHeight(),
                    detail = stringResource(R.string.saved_count, model.buttons.custom.size),
                )
            }
        }
        tvNotice?.let { SettingsNote(it) }
        val listing = model.listing
        val failed = listing?.updateFailed == true
        val updated =
            remember(listing?.fetched) {
                listing?.fetched?.let {
                    DateFormat.getDateInstance().format(Date((it * 1000L).toLong()))
                }
            }
        if (model.refreshing) StatusMessage(stringResource(R.string.label_updating_app_list))
        else {
            val note =
                when {
                    failed && updated == null -> stringResource(R.string.catalog_download_failed)
                    failed -> stringResource(R.string.catalog_offline, updated.orEmpty())
                    updated != null -> stringResource(R.string.last_updated, updated)
                    else -> stringResource(R.string.label_empty_catalog)
                }
            Row(verticalAlignment = Alignment.CenterVertically) {
                SettingsNote(note, Modifier.weight(1f))
                TextButton(onClick = { model.refresh(true) }) {
                    Text(
                        if (failed) stringResource(R.string.label_retry)
                        else stringResource(R.string.label_update_app_list)
                    )
                }
            }
        }
    }
}

private fun LazyListScope.catalogRows(
    model: AppsModel,
    tvReady: Boolean,
    navigate: (String) -> Unit,
    web: WebsiteActions,
) {
    val apps = tvAppDirectory(model.listing?.apps.orEmpty())
    val words = model.query.lowercase().split(" ").filter(String::isNotBlank)
    val groups =
        if (words.isEmpty()) apps.groupBy { it.category }
        else mapOf(0 to apps.filter { app -> words.all(app.name.lowercase()::contains) })
    for (category in
        if (words.isEmpty()) categoryIds.keys.toList() + R.string.category_other else listOf(0)) {
        val group = groups[category] ?: continue
        if (group.isEmpty()) {
            item("none") {
                SettingsNote(
                    if (model.listing?.apps.isNullOrEmpty()) stringResource(R.string.no_catalog)
                    else stringResource(R.string.no_matching_apps)
                )
            }
            continue
        }
        val expanded = words.isNotEmpty() || category in model.expanded
        if (words.isEmpty())
            item("category:$category") {
                val resources = LocalResources.current
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 54.dp)
                        .background(panelFill, keyShape)
                        .border(1.dp, MaterialTheme.colorScheme.outline, keyShape)
                        .focusRing()
                        .clickable(role = Role.Button) { model.expand(category) }
                        .semantics {
                            stateDescription =
                                if (expanded) resources.getString(R.string.label_expanded)
                                else resources.getString(R.string.label_collapsed)
                        }
                        .padding(12.dp, 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                    RemoteIcon(
                        R.drawable.remote_chevron,
                        keyInk,
                        16.dp,
                        if (expanded) 180f else if (rtl) -90f else 90f,
                    )
                    Text(
                        stringResource(category),
                        Modifier.weight(1f),
                        fontWeight = FontWeight.SemiBold,
                    )
                    SettingsNote(group.size.toString())
                }
            }
        if (expanded)
            items(group, key = { "app:" + it.id }) { app ->
                val jellyfin = app == jellyfinListing
                val id = if (jellyfin) model.servers.singleOrNull()?.id ?: app.id else app.id
                LaunchAndPin(
                    model,
                    id,
                    app.name,
                    tvReady,
                    {
                        if (jellyfin) model.chooseServer(ServerPicker.OPEN, navigate, web)
                        else model.open(app.id, app.name, web)
                    },
                    {
                        if (jellyfin) model.chooseServer(ServerPicker.PIN, navigate, web)
                        else model.toggle(app.id, app.name)
                    },
                    jellyfin,
                )
            }
    }
    item("end") {
        SettingsButton(
            stringResource(R.string.label_back_to_search),
            { model.search(model.query) },
            Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ShortcutRow(
    shortcut: CustomShortcut,
    model: AppsModel,
    tvReady: Boolean,
    navigate: (String) -> Unit,
    web: WebsiteActions,
) {
    SettingsPanel {
        val id = shortcut.id
        val name = shortcut.name
        val site = safeWebsite(shortcut.url)
        if (model.savedId == id && tvReady)
            SettingsButton(
                stringResource(R.string.label_open_on_tv),
                { model.open(id, name, web) },
            )
        LaunchAndPin(
            model,
            id,
            name,
            tvReady,
            { model.open(id, name, web) },
            { model.toggle(id, name) },
        )
        val destination =
            when (shortcut.opens) {
                "phone" -> stringResource(R.string.label_on_phone)
                "cast" -> stringResource(R.string.cast_mode)
                else -> stringResource(R.string.label_on_tv)
            }
        SettingsNote(
            if (site.isEmpty()) stringResource(R.string.label_edit_to_fix_this_address)
            else stringResource(R.string.label_with_detail, destination, site)
        )
        if (shortcut.jellyfin && shortcut.serverHost.isNotEmpty())
            SettingsNote(stringResource(R.string.server_host, shortcut.serverHost))
        if (id == model.home) SettingsNote(stringResource(R.string.label_home_app))
        if (shortcut.opens == "tv" && shortcut.canCast)
            SettingsButton(
                stringResource(R.string.cast_page),
                { web.cast(id) },
                enabled = tvReady && !model.saving && model.launching == null,
                description = stringResource(R.string.cast_name, name),
            )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsButton(
                stringResource(R.string.label_edit),
                { if (shortcut.jellyfin) navigate("jellyfin/edit/$id") else model.begin(shortcut) },
                enabled = !model.saving,
                description = stringResource(R.string.edit_name, name),
            )
            SettingsButton(
                stringResource(R.string.label_remove),
                { model.askRemove(shortcut) },
                enabled = !model.saving,
                description = stringResource(R.string.remove_name, name),
            )
        }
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
                    else
                        SettingsButton(
                            stringResource(R.string.label_open_on_tv),
                            { model.open(server.id, server.name, web) },
                            enabled = tvReady,
                            description = stringResource(R.string.launch_on_tv, server.name),
                        )
                }
                StatusMessage(model.message)
            }
        },
        confirmButton = {
            TextButton(onClick = model::closePicker) { Text(stringResource(R.string.label_cancel)) }
        },
    )
}
