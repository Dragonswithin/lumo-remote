/**
 * Displays downloaded apps and edits local shortcuts. The ViewModel uses dedicated workers for
 * launches, catalog refresh and persistence. A failed edit keeps the draft available on screen.
 */
package app.lumoremote

import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
internal fun AppsScreen(model: AppsModel, navigate: (String) -> Unit, openPhone: (String) -> Unit) {
    if (model.standby) {
        NativeSettingsPage("Apps", true, navigate, showBack = false) {
            Text("The TV is off. Turn it on from the Remote tab first.")
        }
        return
    }
    var query by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    var editing by remember { mutableStateOf<CustomShortcut?>(null) }
    var rename by remember { mutableStateOf<Int?>(null) }
    val (pins, custom) = model.buttons
    val apps = model.listing?.apps.orEmpty()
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
    NativeSettingsPage("Apps", true, navigate, showBack = false, scroll = false) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item { Text("On the Remote", style = MaterialTheme.typography.titleLarge) }
            if (pins.isEmpty()) item { Text("Nothing pinned yet. Pin apps below.") }
            itemsIndexed(pins) { index, pin ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "≡",
                        Modifier.pointerInput(index, pins) {
                                var distance = 0f
                                detectVerticalDragGestures(
                                    onDragStart = { distance = 0f },
                                    onDragEnd = {
                                        move(
                                            index,
                                            (index +
                                                    (distance / size.height.coerceAtLeast(1))
                                                        .roundToInt())
                                                .coerceIn(pins.indices),
                                        )
                                    },
                                ) { event, dy ->
                                    event.consume()
                                    distance += dy
                                }
                            }
                            .padding(12.dp),
                    )
                    TextButton(onClick = { rename = index }, modifier = Modifier.weight(1f)) {
                        Text(pin.label)
                    }
                    TextButton(
                        onClick = { move(index, index - 1) },
                        enabled = !model.saving && index > 0,
                    ) {
                        Text("▲")
                    }
                    TextButton(
                        onClick = { move(index, index + 1) },
                        enabled = !model.saving && index < pins.lastIndex,
                    ) {
                        Text("▼")
                    }
                    TextButton(
                        onClick = { model.save(pins.filterIndexed { i, _ -> i != index }) },
                        enabled = !model.saving,
                    ) {
                        Text("Unpin")
                    }
                }
            }
            item { Text("Custom shortcuts", style = MaterialTheme.typography.titleLarge) }
            if (custom.isEmpty()) item { Text("No custom shortcuts yet.") }
            items(custom, key = { "custom:" + it.id }) { shortcut ->
                AppRow(shortcut.id, shortcut.name, shortcut.url, model, openPhone) {
                    toggle(shortcut.id, shortcut.name)
                }
                Text(
                    (if (shortcut.opens == "phone") "On phone" else "On TV") + " · " + shortcut.url
                )
                Row {
                    TextButton(onClick = { editing = shortcut }) { Text("Edit") }
                    TextButton(
                        onClick = {
                            model.save(pins.filterNot { it.app == shortcut.id }, custom - shortcut)
                        },
                        enabled = !model.saving,
                    ) {
                        Text("Delete")
                    }
                }
            }
            item {
                OutlinedButton(onClick = { editing = CustomShortcut("", "", "https://", "tv") }) {
                    Text("Add a custom shortcut")
                }
            }
            item {
                HorizontalDivider()
                Text("TV apps", style = MaterialTheme.typography.titleLarge)
            }
            item {
                OutlinedTextField(
                    query,
                    { query = it },
                    label = { Text("Search apps") },
                    singleLine = true,
                )
            }
            item {
                OutlinedButton(onClick = { model.refresh(true) }, enabled = !model.refreshing) {
                    Text("Update app list")
                }
            }
            if (model.refreshing) item { Text("Updating app list…") }
            if (model.listing?.updateFailed == true)
                item {
                    Text(
                        if (apps.isEmpty())
                            "Connect your phone to the internet to download the app list. " +
                                "Your remote controls work over home Wi-Fi."
                        else "Using your saved app list. Connect to the internet to get updates."
                    )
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
                    if (words.isNotEmpty()) item { Text("No matches") }
                    continue
                }
                if (words.isEmpty())
                    item {
                        TextButton(
                            onClick = {
                                expanded =
                                    if (category in expanded) expanded - category
                                    else expanded + category
                            }
                        ) {
                            Text("$category (${group.size})")
                        }
                    }
                if (words.isNotEmpty() || category in expanded)
                    items(group, key = { "app:" + it.id }) {
                        AppRow(it.id, it.name, model.listing?.fetched, model, openPhone) {
                            toggle(it.id, it.name)
                        }
                    }
            }
        }
    }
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
    editing?.let { entry ->
        key(entry) {
            var name by remember { mutableStateOf(entry.name) }
            var url by remember { mutableStateOf(entry.url) }
            var opens by remember { mutableStateOf(entry.opens) }
            var pin by remember { mutableStateOf(true) }
            AlertDialog(
                onDismissRequest = { editing = null },
                title = { Text(if (entry.id.isEmpty()) "Add shortcut" else "Edit shortcut") },
                text = {
                    Column {
                        OutlinedTextField(
                            name,
                            { name = it },
                            label = { Text("Name") },
                            singleLine = true,
                        )
                        OutlinedTextField(
                            url,
                            { url = it },
                            label = { Text("Web address") },
                            singleLine = true,
                        )
                        Row {
                            for ((id, text) in
                                listOf("tv" to "On the TV", "phone" to "On this phone")) FilterChip(
                                selected = opens == id,
                                onClick = { opens = id },
                                label = { Text(text) },
                            )
                        }
                        if (entry.id.isEmpty())
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(pin, { pin = it })
                                Text("Pin to the Remote tab")
                            }
                        if (model.message.isNotEmpty()) Text(model.message)
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = !model.saving,
                        onClick = {
                            val edited =
                                CustomShortcut(
                                    entry.id.ifEmpty { "custom-" + uid().take(8) },
                                    name.trim(),
                                    url.trim(),
                                    opens,
                                )
                            val newEntry = entry.id.isEmpty()
                            model.save(
                                if (newEntry && pin) pins + PinnedShortcut(edited.id, edited.name)
                                else
                                    pins.map {
                                        if (it.app == entry.id && it.label == entry.name)
                                            it.copy(label = edited.name)
                                        else it
                                    },
                                if (newEntry) custom + edited
                                else custom.map { if (it.id == entry.id) edited else it },
                            ) {
                                editing = null
                            }
                        },
                    ) {
                        Text("Save")
                    }
                },
                dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancel") } },
            )
        }
    }
    if (model.message.isNotEmpty() && editing == null)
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
    phone: (String) -> Unit,
    pin: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        AppIcon(id, version)
        FilterChip(
            selected = model.active == id,
            onClick = { model.open(id, phone) },
            label = { Text(name) },
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = pin, enabled = !model.saving) {
            Text(if (model.buttons.pins.any { it.app == id }) "Pinned" else "Pin")
        }
    }
}
