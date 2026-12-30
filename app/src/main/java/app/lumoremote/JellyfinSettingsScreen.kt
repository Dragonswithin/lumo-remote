/**
 * Shows the optional Jellyfin shortcut and API setup on the UI thread. The ViewModel retains the
 * draft in memory and reports errors from worker requests. Address examples never enter the draft
 * or storage. The key field only accepts a replacement and never exposes the saved key.
 * Lumo TV can manage existing connections but cannot add a new TV web shortcut.
 */
package app.lumoremote

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun JellyfinSettingsScreen(
    model: JellyfinSettingsModel,
    navigate: (String) -> Unit,
    editingServer: Boolean,
    saved: (String) -> Unit,
    openHelperGuide: () -> Unit,
) {
    val lumo = LocalLumoTv.current
    val apiOnly = lumo && !editingServer
    val enabled = !model.busy
    val problem = model.problems
    val leave = { route: String -> model.leaveFor(route, navigate) }
    LaunchedEffect(model.result) { model.result?.let(saved) }
    BackHandler { leave("apps") }
    NativeSettingsPage(
        if (editingServer || lumo) stringResource(R.string.label_edit_jellyfin_server)
        else stringResource(R.string.label_add_jellyfin_server),
        back = { leave("apps") },
        backLabel = stringResource(R.string.label_shortcuts),
        card = true,
    ) {
        if (!model.ready) {
            StatusMessage(if (model.busy) model.progress else model.status)
            if (!model.busy) SettingsButton(stringResource(R.string.label_reload), model::reload)
            return@NativeSettingsPage
        }
        SettingsNote(stringResource(if (lumo) R.string.website_not_on_lumo else R.string.jellyfin_summary))
        // An old connection can have a key without a shortcut. Saving it would add a TV website.
        if (apiOnly && !model.enabled) return@NativeSettingsPage
        if (!apiOnly) {
            ServerField(
                stringResource(R.string.label_shortcut_name),
                model.name,
                model::editName,
                enabled,
                problem.name,
            )
            ServerField(
                stringResource(R.string.label_web_address_the_tv_opens),
                model.player,
                model::editPlayer,
                enabled,
                problem.player,
                example = stringResource(R.string.example_tv_address),
            )
            SettingsNote(stringResource(R.string.player_address_help))
        }
        Text(
            stringResource(R.string.label_create_an_api_key),
            style = MaterialTheme.typography.titleMedium,
        )
        SettingsNote(stringResource(R.string.api_key_steps))
        SettingsNote(stringResource(R.string.api_key_access))
        ServerField(
            stringResource(R.string.label_api_address),
            model.url,
            model::editUrl,
            enabled,
            problem.url,
            example = stringResource(R.string.example_api_address),
        )
        SettingsNote(stringResource(R.string.api_address_note))
        playerOrigin(model.player)?.let { origin ->
            if (model.url.isBlank())
                TextButton(onClick = { model.editUrl(origin) }, enabled = enabled) {
                    Text(stringResource(R.string.api_address_help))
                }
        }
        Text(stringResource(R.string.api_https_required))
        var observingKey by remember { mutableStateOf(false) }
        LaunchedEffect(model.key.text) {
            if (observingKey) model.changed() else observingKey = true
        }
        OutlinedSecureTextField(
            state = model.key,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().maskCredential(model.key),
            inputTransformation = InputTransformation.maxLengthReject(64),
            label = { Text(stringResource(R.string.label_api_key)) },
            placeholder = {
                Text(
                    if (model.enabled && !model.needsKey) stringResource(R.string.label_enter_a_replacement)
                    else stringResource(R.string.label_server_api_key)
                )
            },
            isError = problem.key != null,
            textObfuscationMode = TextObfuscationMode.Hidden,
        )
        problem.key?.let { StatusMessage(it.text()) }
        SettingsNote(
            stringResource(
                when {
                    model.needsKey -> R.string.api_key_not_in_backup
                    model.enabled -> R.string.api_key_replacement
                    else -> R.string.api_key_memory
                }
            )
        )
        if (!editingServer && !lumo)
            Row(
                Modifier.fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = model.pin,
                        enabled = enabled,
                        role = Role.Checkbox,
                        onValueChange = model::pinToRemote,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Checkbox(model.pin, null, enabled = enabled)
                Text(stringResource(R.string.label_pin_to_remote))
            }
        SettingsButton(
            if (model.advanced) stringResource(R.string.label_hide_advanced_options)
            else stringResource(R.string.label_advanced_options),
            model::advanced,
            Modifier.fillMaxWidth(),
            enabled,
        )
        if (model.advanced) {
            val tv = model.tvLabel
            SettingsNote(
                if (tv != null) stringResource(R.string.extra_address_help, tv)
                else stringResource(R.string.addresses_need_tv)
            )
            ServerField(
                stringResource(R.string.label_additional_tv_addresses),
                model.addresses,
                model::editAddresses,
                enabled && tv != null,
                problem.addresses,
                example = stringResource(R.string.example_tv_ip),
            )
            if (!lumo) {
                SettingsNote(stringResource(R.string.helper_page_hint))
                TextButton(onClick = openHelperGuide) {
                    Text(stringResource(R.string.label_helper_guide))
                }
            }
        }
        if (!model.confirmRemoval)
            Box(Modifier.heightIn(min = 56.dp)) {
                StatusMessage(if (model.busy) model.progress else model.status)
            }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            SettingsButton(
                stringResource(R.string.label_test_api_connection),
                { model.test(lumo) },
                Modifier.weight(2f),
                enabled,
            )
            if (!apiOnly)
                SettingsButton(
                    stringResource(R.string.label_save),
                    model::save,
                    Modifier.weight(1f),
                    enabled,
                    active = true,
                )
        }
        if (editingServer && !lumo)
            SettingsButton(
                stringResource(R.string.label_add_jellyfin_server),
                { leave("jellyfin") },
                Modifier.fillMaxWidth(),
                enabled,
            )
        if (model.enabled)
            TextButton(onClick = { model.removal(true) }, enabled = enabled) {
                Text(
                    stringResource(R.string.label_remove_server),
                    color = MaterialTheme.colorScheme.error,
                )
            }
    }
    model.leaving?.let { target ->
        ConfirmAction(
            stringResource(R.string.label_discard_server_changes),
            stringResource(R.string.discard_server_detail),
            stringResource(R.string.label_discard),
            model::stay,
            { navigate(target) },
            stringResource(R.string.label_keep_editing),
        )
    }
    if (model.confirmRemoval)
        RemoveShortcut(
            model.currentName,
            true,
            model.home,
            model.pinned,
            model.busy,
            if (model.busy) model.progress else model.status,
            { model.removal(false) },
            model::disconnect,
        )
}

@Composable
private fun ServerField(
    label: String,
    value: String,
    change: (String) -> Unit,
    enabled: Boolean,
    error: Guidance?,
    example: String? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        // Keep the label visible above an empty field so its example is visible before focus.
        Text(label, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.labelLarge)
        OutlinedTextField(
            value,
            change,
            Modifier.fillMaxWidth().semantics { contentDescription = label },
            enabled = enabled,
            singleLine = true,
            isError = error != null,
            placeholder = { if (example != null) Text(example) },
            keyboardOptions =
                if (example == null) KeyboardOptions.Default
                else KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        )
    }
    error?.let { StatusMessage(it.text()) }
}
