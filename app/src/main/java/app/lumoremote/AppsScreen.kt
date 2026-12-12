/**
 * Displays downloaded apps and edits local shortcuts. The ViewModel uses dedicated workers for
 * launches, catalog refresh and persistence. A failed edit keeps the draft available on screen.
 */
package app.lumoremote

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun AppsScreen(
    model: AppsModel,
    tvNotice: String?,
    navigate: (String) -> Unit,
    openPhone: (String) -> Unit,
) {
    if (!model.loaded) {
        NativeSettingsPage("Apps", true, navigate, tab = "apps", showBack = false) {
            SettingsNote(model.message.ifEmpty { "Loading apps…" })
            if (model.message.isNotEmpty()) SettingsButton("Retry", model::reload)
        }
        return
    }
    var query by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    var editing by remember { mutableStateOf<CustomShortcut?>(null) }
    var formRevision by remember { mutableIntStateOf(0) }
    var rename by remember { mutableStateOf<Int?>(null) }
    val scroll = rememberLazyListState()
    val dragging by scroll.interactionSource.collectIsDraggedAsState()
    val focus = LocalFocusManager.current
    LaunchedEffect(dragging) { if (dragging) focus.clearFocus() }
    val (pins, custom) = model.buttons
    var pickingServer by remember { mutableStateOf(false) }
    var pickingPin by remember { mutableStateOf(false) }
    val servers = custom.filter { it.jellyfin }
    val apps = remember(model.listing) { tvAppDirectory(model.listing?.apps.orEmpty()) }
    fun move(from: Int, to: Int) {
        if (from != to && to in pins.indices)
            model.save(pins.toMutableList().apply { add(to, removeAt(from)) })
    }
    fun toggle(id: String, name: String) {
        model.save(
            if (pins.any { it.app == id }) pins.filterNot { it.app == id }
            else pins + PinnedShortcut(id, name)
        )
    }
    fun chooseServer(pin: Boolean) {
        val one = servers.singleOrNull()
        when {
            servers.isEmpty() -> navigate(if (pin) "jellyfin/pin" else "jellyfin")
            one == null -> {
                pickingPin = pin
                pickingServer = true
            }
            pin -> toggle(one.id, one.name)
            else -> model.open(one.id, openPhone)
        }
    }
    NativeSettingsPage("Apps", true, navigate, tab = "apps", showBack = false, scroll = false) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = scroll,
            contentPadding = PaddingValues(bottom = 12.dp),
        ) {
            if (tvNotice != null) item(key = "standby") { SettingsNote(tvNotice) }
            item(key = "pins") {
                SettingsPanel {
                    Text(
                        "On the Remote",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    SettingsNote("Tap a name to open it. Use ✎ to rename it, or drag ≡ to reorder.")
                    if (pins.isEmpty()) SettingsNote("Nothing pinned yet. Pin apps below.")
                    for ((index, pin) in pins.withIndex()) key(pin.app) {
                        HorizontalDivider()
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "≡",
                                Modifier.pointerInput(index, pins) {
                                        var distance = 0f
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = { distance = 0f },
                                            onDragEnd = {
                                                move(
                                                    index,
                                                    (index +
                                                            (distance /
                                                                    size.height.coerceAtLeast(1))
                                                                .roundToInt())
                                                        .coerceIn(pins.indices),
                                                )
                                            },
                                        ) { event, drag ->
                                            distance += drag.y
                                            event.consume()
                                        }
                                    }
                                    .padding(horizontal = 4.dp, vertical = 12.dp),
                            )
                            SettingsButton(
                                model.buttons.buttonLabel(pin.app, pin.label),
                                { model.open(pin.app, openPhone) },
                                Modifier.weight(1f),
                                enabled = tvNotice == null || model.buttons.phoneUrl(pin.app) != null,
                            )
                            SettingsButton(
                                "✎",
                                { rename = index },
                                Modifier.width(44.dp).semantics {
                                    contentDescription = "Rename ${pin.label}"
                                },
                                enabled = !model.saving,
                            )
                            for ((label, to) in
                                listOf("▲" to index - 1, "▼" to index + 1)) SettingsButton(
                                label,
                                { move(index, to) },
                                Modifier.width(44.dp).semantics {
                                    contentDescription =
                                        if (to < index) "Move ${pin.label} up"
                                        else "Move ${pin.label} down"
                                },
                                enabled = !model.saving && to in pins.indices,
                            )
                            SettingsButton(
                                "×",
                                { model.save(pins.filterIndexed { i, _ -> i != index }) },
                                Modifier.width(44.dp).semantics {
                                    contentDescription = "Unpin ${pin.label}"
                                },
                                !model.saving,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            item(key = "custom") {
                SettingsPanel {
                    Text(
                        "Custom shortcuts",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    SettingsNote("Open a web page or an app from the Remote tab.")
                    for (shortcut in custom) key(shortcut.id) {
                        HorizontalDivider()
                        AppRow(
                            shortcut.id,
                            shortcut.name,
                            shortcut.url,
                            model,
                            tvNotice == null || model.buttons.phoneUrl(shortcut.id) != null,
                            { model.open(shortcut.id, openPhone) },
                        ) {
                            toggle(shortcut.id, shortcut.name)
                        }
                        SettingsNote(
                            (if (shortcut.opens == "phone") "On phone" else "On TV") +
                                " · " +
                                shortcut.url
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            SettingsButton(
                                "Edit",
                                {
                                    if (shortcut.jellyfin) navigate("jellyfin/edit/" + shortcut.id)
                                    else editing = shortcut
                                },
                                Modifier.semantics { contentDescription = "Edit " + shortcut.name },
                            )
                            SettingsButton(
                                "Delete",
                                {
                                    model.save(
                                        pins.filterNot { it.app == shortcut.id },
                                        custom - shortcut,
                                    )
                                },
                                enabled = !model.saving,
                            )
                        }
                    }
                    HorizontalDivider()
                    val entry = editing ?: CustomShortcut("", "", "https://", "")
                    key(entry.id, formRevision) {
                        ShortcutForm(entry, !model.saving, { editing = null }) { edited, pin ->
                            val isNew = entry.id.isEmpty()
                            val updatedPins =
                                if (isNew && pin) pins + PinnedShortcut(edited.id, edited.name)
                                else
                                    pins.map {
                                        if (it.app == entry.id && it.label == entry.name)
                                            it.copy(label = edited.name)
                                        else it
                                    }
                            model.save(
                                updatedPins,
                                if (isNew) custom + edited
                                else custom.map { if (it.id == entry.id) edited else it },
                            ) {
                                editing = null
                                formRevision++
                            }
                        }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            item(key = "apps-title") {
                CatalogBand(first = true) {
                    Text(
                        "TV apps",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    SettingsNote(
                        "Tap a group to see its apps, or search. Pin an app to add it to the Remote tab."
                    )
                    OutlinedTextField(
                        query,
                        { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Search apps") },
                        shape = keyShape,
                    )
                    if (model.listing?.updateFailed == true)
                        SettingsNote(
                            if (model.listing?.apps.isNullOrEmpty())
                                "Connect to the internet to download the TV app list."
                            else "Showing your saved app list."
                        )
                }
            }
            val words = query.trim().lowercase().split(Regex("\\s+")).filter(String::isNotBlank)
            for (category in
                if (words.isEmpty()) categoryIds.keys.toList() + "Other" else listOf("")) {
                val group =
                    apps.filter {
                        if (words.isEmpty()) it.category == category
                        else words.all(it.name.lowercase()::contains)
                    }
                if (group.isEmpty()) {
                    if (words.isNotEmpty()) item { CatalogBand { SettingsNote("No matches") } }
                    continue
                }
                if (words.isEmpty())
                    item(key = "group:$category") {
                        CatalogBand {
                            HorizontalDivider()
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable(role = Role.Button) {
                                        expanded =
                                            if (category in expanded) expanded - category
                                            else expanded + category
                                    }
                                    .heightIn(min = 46.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Text(
                                    if (category in expanded) "▾" else "▸",
                                    Modifier.clearAndSetSemantics {},
                                )
                                Text(category, fontWeight = FontWeight.SemiBold)
                                SettingsNote("(${group.size})")
                            }
                        }
                    }
                if (words.isNotEmpty() || category in expanded)
                    items(group, key = { "app:" + it.id }) { app ->
                        CatalogBand {
                            val jellyfin = app == jellyfinListing
                            val destination =
                                if (jellyfin) servers.singleOrNull()?.id ?: app.id else app.id
                            AppRow(
                                destination,
                                app.name,
                                model.listing?.fetched,
                                model,
                                tvNotice == null,
                                {
                                    if (jellyfin) chooseServer(false)
                                    else model.open(app.id, openPhone)
                                },
                            ) {
                                if (jellyfin) chooseServer(true) else toggle(app.id, app.name)
                            }
                        }
                    }
            }
            item(key = "refresh") {
                CatalogBand(last = true) {
                    SettingsButton(
                        if (model.refreshing) "Updating app list…" else "Update app list",
                        { model.refresh(true) },
                        enabled = !model.refreshing,
                    )
                }
            }
        }
    }
    if (pickingServer)
        AlertDialog(
            onDismissRequest = { pickingServer = false },
            title = { Text("Choose a Jellyfin server") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (server in servers) SettingsLink(
                        server.name,
                        {
                            pickingServer = false
                            if (pickingPin) toggle(server.id, server.name)
                            else model.open(server.id, openPhone)
                        },
                        detail = server.url,
                        enabled = pickingPin || tvNotice == null,
                    )
                }
            },
            confirmButton = { TextButton(onClick = { pickingServer = false }) { Text("Cancel") } },
        )
    val index = rename
    if (index != null && index in pins.indices) {
        var name by remember(index) { mutableStateOf(pins[index].label) }
        AlertDialog(
            onDismissRequest = { rename = null },
            title = { Text("Pinned button name") },
            text = { OutlinedTextField(name, { name = it }, label = { Text("Name") }) },
            confirmButton = {
                TextButton(
                    onClick = {
                        model.save(
                            pins.mapIndexed { i, p -> if (i == index) p.copy(label = name) else p }
                        ) {
                            rename = null
                        }
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = { TextButton(onClick = { rename = null }) { Text("Cancel") } },
        )
    }
    if (model.message.isNotEmpty())
        AlertDialog(
            onDismissRequest = model::dismiss,
            text = { Text(model.message) },
            confirmButton = { TextButton(onClick = model::dismiss) { Text("OK") } },
        )
}

@Composable
private fun AppRow(
    id: String,
    name: String,
    version: Any?,
    model: AppsModel,
    enabled: Boolean,
    open: () -> Unit,
    pin: () -> Unit,
) {
    val pinned = model.buttons.pins.any { it.app == id }
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            onClick = open,
            enabled = enabled,
            modifier = Modifier.weight(1f).alpha(if (enabled) 1f else .35f),
            shape = keyShape,
            color = if (model.active == id) litFill else controlFill,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Row(
                Modifier.heightIn(min = 44.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (id != jellyfinListing.id) AppIcon(id, version)
                Text(model.buttons.buttonLabel(id, name), fontWeight = FontWeight.SemiBold)
            }
        }
        SettingsButton(
            if (pinned) "Pinned" else "Pin",
            pin,
            Modifier.width(76.dp),
            !model.saving,
            pinned,
        )
    }
}

/** Each visible catalog row draws its slice of the same card, keeping offscreen artwork lazy. */
@Composable
private fun CatalogBand(
    first: Boolean = false,
    last: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val border = MaterialTheme.colorScheme.outlineVariant
    Column(
        Modifier.fillMaxWidth()
            .drawBehind {
                val radius = 16.dp.toPx()
                val top = if (first) 0f else -radius
                val h = size.height - top + if (last) 0f else radius
                clipRect {
                    drawRoundRect(
                        panelFill,
                        Offset(0f, top),
                        Size(size.width, h),
                        CornerRadius(radius),
                    )
                    val line = 1.dp.toPx()
                    drawRoundRect(
                        border,
                        Offset(line / 2, top + line / 2),
                        Size(size.width - line, h - line),
                        CornerRadius(radius),
                        style = Stroke(line),
                    )
                }
            }
            .padding(
                start = 13.dp,
                end = 13.dp,
                top = if (first) 12.dp else 3.dp,
                bottom = if (last) 12.dp else 3.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(5.dp),
        content = content,
    )
}
