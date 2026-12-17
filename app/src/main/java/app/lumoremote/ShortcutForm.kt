/**
 * Renders the shortcut and pin dialogs on the UI thread. The Apps ViewModel keeps private drafts in
 * memory, validates before saving and reports field and storage errors. No I/O runs here.
 */
package app.lumoremote

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun ShortcutDialogs(model: AppsModel) {
    model.draft?.let { ShortcutForm(model, it) }
    model.removing?.let { row ->
        RemoveShortcut(
            row.name,
            row.jellyfin,
            row.id == model.home,
            model.buttons.pins.any { it.app == row.id },
            model.saving,
            model.message,
            model::closeEditor,
            model::remove,
        )
    }
    model.rename?.let { index ->
        val pin = model.buttons.pins.getOrNull(index) ?: return@let
        AlertDialog(
            onDismissRequest = { if (!model.saving) model.closeEditor() },
            title = { Text(stringResource(R.string.edit_name, pin.label)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(
                        model.label,
                        model::label,
                        singleLine = true,
                        enabled = !model.saving,
                        label = { Text(stringResource(R.string.label_name_on_remote)) },
                        isError = model.labelError != null,
                    )
                    model.labelError?.let { StatusMessage(it.text()) }
                    StatusMessage(model.message)
                    TextButton(
                        enabled = !model.saving,
                        onClick = {
                            model.closeEditor()
                            model.toggle(pin.app, pin.label)
                        },
                    ) {
                        Text(stringResource(R.string.label_unpin_from_remote))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = model::saveName, enabled = !model.saving) {
                    Text(stringResource(R.string.label_save))
                }
            },
            dismissButton = {
                TextButton(onClick = model::closeEditor, enabled = !model.saving) {
                    Text(stringResource(R.string.label_cancel))
                }
            },
        )
    }
}

@Composable
internal fun RemoveShortcut(
    name: String,
    server: Boolean,
    home: Boolean,
    pinned: Boolean,
    busy: Boolean,
    error: String,
    cancel: () -> Unit,
    remove: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) cancel() },
        title = { Text(stringResource(R.string.remove_shortcut_question, name)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    if (server) stringResource(R.string.remove_jellyfin_effect)
                    else stringResource(R.string.remove_shortcut_effect)
                )
                if (pinned) Text(stringResource(R.string.remove_pin_effect))
                if (home) Text(stringResource(R.string.remove_home_effect))
                StatusMessage(error)
            }
        },
        confirmButton = {
            TextButton(onClick = remove, enabled = !busy) {
                Text(stringResource(R.string.label_remove), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = cancel, enabled = !busy) {
                Text(stringResource(R.string.label_cancel))
            }
        },
    )
}

@Composable
private fun ShortcutForm(model: AppsModel, entry: CustomShortcut) {
    val creating = entry.id.isEmpty()
    val enabled = !model.saving
    val problems = model.errors
    var warn by remember { mutableStateOf(false) }
    val cancel = {
        if (enabled) {
            if (model.dirty) warn = true else model.closeEditor()
        }
    }
    val original = model.buttons.custom.find { it.id == entry.id }
    AlertDialog(
        onDismissRequest = cancel,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        modifier = Modifier.safeDrawingPadding().padding(horizontal = 24.dp, vertical = 8.dp),
        title = {
            Text(
                if (creating) stringResource(R.string.label_add_shortcut)
                else stringResource(R.string.edit_name, original?.name.orEmpty())
            )
        },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                val modes =
                    mapOf(
                        "tv" to stringResource(R.string.label_tv_web_page),
                        "phone" to stringResource(R.string.label_phone_browser),
                        "cast" to stringResource(R.string.cast_mode),
                    )
                Text(stringResource(R.string.label_open_with_required))
                SettingsChoices(modes.values.toList(), modes[entry.opens], enabled) { label ->
                    model.edit(entry.copy(opens = modes.entries.first { it.value == label }.key))
                }
                problems.destination?.let { StatusMessage(it.text()) }
                OutlinedTextField(
                    entry.name,
                    { model.edit(entry.copy(name = it)) },
                    Modifier.fillMaxWidth(),
                    singleLine = true,
                    enabled = enabled,
                    label = { Text(stringResource(R.string.label_name)) },
                    shape = keyShape,
                    isError = problems.name != null,
                    supportingText = {
                        Text(
                            problems.name?.text()
                                ?: stringResource(R.string.label_up_to_30_characters)
                        )
                    },
                )
                ShortcutAddressField(entry, enabled, problems.address != null) { model.edit(entry.copy(url = it)) }
                problems.address?.let { StatusMessage(it.text()) }
                SettingsNote(
                    stringResource(
                        if (entry.opens == "cast") R.string.cast_hint
                        else R.string.shortcut_opener_hint
                    )
                )
                if (creating)
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = model.pinNew,
                                enabled = enabled,
                                role = Role.Checkbox,
                                onValueChange = model::pin,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Checkbox(model.pinNew, null, enabled = enabled)
                        Text(stringResource(R.string.label_pin_to_remote))
                    }
                if (!creating && model.home == entry.id && entry.opens != "tv")
                    SettingsNote(stringResource(R.string.shortcut_clears_home))
                StatusMessage(model.message)
            }
        },
        confirmButton = {
            TextButton(onClick = model::submit, enabled = enabled) {
                Text(
                    if (creating) stringResource(R.string.label_save_shortcut)
                    else stringResource(R.string.label_save)
                )
            }
        },
        dismissButton = {
            TextButton(onClick = cancel, enabled = enabled) {
                Text(stringResource(R.string.label_cancel))
            }
        },
    )
    if (warn)
        ConfirmAction(
            stringResource(R.string.label_discard_shortcut_changes),
            stringResource(R.string.discard_shortcut_detail),
            stringResource(R.string.label_discard),
            { warn = false },
            model::closeEditor,
            stringResource(R.string.label_keep_editing),
        )
}

@Composable
private fun ShortcutAddressField(
    entry: CustomShortcut,
    enabled: Boolean,
    invalid: Boolean,
    change: (String) -> Unit,
) {
    val prefix = entry.scheme.prefix
    val address = entry.url.removePrefix(prefix)
    OutlinedTextField(
        value = address,
        onValueChange = { change(prefix + it) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        enabled = enabled,
        label = { Text(stringResource(R.string.label_web_address)) },
        shape = keyShape,
        isError = invalid,
        placeholder = { Text("example.org", maxLines = 1) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        leadingIcon = {
            if (entry.opens == "cast") {
                Text(prefix, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
            } else {
                var open by remember { mutableStateOf(false) }
                val description = stringResource(R.string.shortcut_protocol, prefix)
                Box {
                    TextButton(
                        onClick = { open = true },
                        enabled = enabled,
                        modifier = Modifier.semantics { contentDescription = description },
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) {
                        Text("$prefix ▾", style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                    }
                    DropdownMenu(open && enabled, { open = false }) {
                        for (choice in ShortcutScheme.entries) {
                            DropdownMenuItem(
                                text = { Text(choice.prefix) },
                                trailingIcon = if (choice == entry.scheme) { { SelectionCheck() } } else null,
                                onClick = {
                                    open = false
                                    change(choice.prefix + address)
                                },
                            )
                        }
                    }
                }
            }
        },
    )
}
