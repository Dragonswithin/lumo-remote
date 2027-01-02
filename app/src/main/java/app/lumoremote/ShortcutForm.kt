/**
 * Renders the form for a new website and the shortcut dialogs on the UI thread. AppsModel keeps
 * private drafts in memory, validates before saving and reports field and storage errors. The address
 * field keeps the text as typed and warns about readable exports. The draft holds the cleaned-up
 * address. No I/O runs here.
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun ShortcutDialogs(model: AppsModel, tvApps: Boolean, cast: Boolean, navigate: (String) -> Unit) {
    model.draft?.takeIf { it.id.isNotEmpty() }?.let { ShortcutEditor(model, it, tvApps, cast, navigate) }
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

/** A new website, on its own page because its kind is already chosen. */
@Composable
internal fun NewShortcutForm(model: AppsModel, entry: CustomShortcut, navigate: (String) -> Unit) {
    // The TV may identify itself after the form opens. Keep the draft and block a new TV website.
    if (entry.opens == "tv" && LocalLumoTv.current) {
        SettingsNote(stringResource(R.string.website_not_on_lumo))
        return
    }
    val enabled = !model.saving
    ShortcutFields(model, entry)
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
    StatusMessage(model.message)
    SettingsButton(
        stringResource(R.string.label_save_shortcut),
        { model.submit(navigate) },
        Modifier.fillMaxWidth(),
        enabled,
        active = true,
    )
}

@Composable
private fun ShortcutFields(model: AppsModel, entry: CustomShortcut) {
    val enabled = !model.saving
    val problems = model.errors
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
            Text(problems.name?.text() ?: stringResource(R.string.label_up_to_30_characters))
        },
    )
    ShortcutAddressField(entry, enabled, problems.address != null) { model.edit(entry.copy(url = it)) }
    problems.address?.let { StatusMessage(it.text()) }
    SettingsNote(stringResource(R.string.shortcut_export_notice))
    SettingsNote(
        stringResource(
            when (entry.opens) {
                "cast" -> R.string.cast_hint
                "phone" -> R.string.phone_opener_hint
                else -> if (LocalLumoTv.current) R.string.website_not_on_lumo else R.string.tv_opener_hint
            }
        )
    )
}

@Composable
private fun ShortcutEditor(
    model: AppsModel,
    entry: CustomShortcut,
    tvApps: Boolean,
    cast: Boolean,
    navigate: (String) -> Unit,
) {
    val enabled = !model.saving
    val original = model.buttons.custom.find { it.id == entry.id } ?: return
    val allowTv = original.opens == "tv" || tvApps && !LocalLumoTv.current
    var warn by remember { mutableStateOf(false) }
    val cancel = {
        if (enabled) {
            if (model.dirty) warn = true else model.closeEditor()
        }
    }
    AlertDialog(
        onDismissRequest = cancel,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        // As wide as a standard dialog. Narrower, "Phone browser" needs a second line on a 411 dp screen.
        modifier = Modifier.safeDrawingPadding().padding(horizontal = 16.dp, vertical = 8.dp),
        title = { Text(stringResource(R.string.edit_name, original.name)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                // The saved kind always stays available, so an edit never changes it by accident.
                val modes = buildMap {
                    if (allowTv) put("tv", stringResource(R.string.label_tv_web_page))
                    put("phone", stringResource(R.string.label_phone_browser))
                    if (tvApps && cast || original.opens == "cast") put("cast", stringResource(R.string.cast_mode))
                }
                SettingsChoices(modes.values.toList(), modes[entry.opens], enabled) { label ->
                    model.edit(entry.copy(opens = modes.entries.first { it.value == label }.key))
                }
                model.errors.destination?.let { StatusMessage(it.text()) }
                ShortcutFields(model, entry)
                if (model.home == entry.id && entry.opens != "tv")
                    SettingsNote(stringResource(R.string.shortcut_clears_home))
                TextButton(onClick = { model.askRemove(original) }, enabled = enabled) {
                    Text(stringResource(R.string.label_remove), color = MaterialTheme.colorScheme.error)
                }
                StatusMessage(model.message)
            }
        },
        confirmButton = {
            TextButton(onClick = { model.submit(navigate) }, enabled = enabled && (allowTv || entry.opens != "tv")) {
                Text(stringResource(R.string.label_save))
            }
        },
        dismissButton = {
            TextButton(onClick = cancel, enabled = enabled) {
                Text(stringResource(R.string.label_cancel))
            }
        },
    )
    if (warn) DiscardShortcut({ warn = false }, model::closeEditor)
}

@Composable
internal fun DiscardShortcut(keep: () -> Unit, discard: () -> Unit) =
    ConfirmAction(
        stringResource(R.string.label_discard_shortcut_changes),
        stringResource(R.string.discard_shortcut_detail),
        stringResource(R.string.label_discard),
        keep,
        discard,
        stringResource(R.string.label_keep_editing),
    )

@Composable
private fun ShortcutAddressField(
    entry: CustomShortcut,
    enabled: Boolean,
    invalid: Boolean,
    change: (String) -> Unit,
) {
    val prefix = "https://"
    // Replacing the text during typing drops the letters that follow, so only the draft is cleaned up.
    var typed by remember(entry.id) { mutableStateOf(entry.url.removePrefix(prefix)) }
    OutlinedTextField(
        value = typed,
        onValueChange = {
            // An address that is too long stays too long, so the form reports it.
            typed = it.take(2 * SHORTCUT_URL_LIMIT)
            change(prefix + typed)
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        enabled = enabled,
        label = { Text(stringResource(R.string.label_web_address)) },
        shape = keyShape,
        isError = invalid,
        placeholder = { Text("example.org", maxLines = 1) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        leadingIcon =
            if (bringsWebScheme(typed)) null
            else {
                { Text(prefix, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge) }
            },
    )
}
