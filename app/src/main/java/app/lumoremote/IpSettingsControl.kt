/**
 * Shows the firmware's IP form and confirmation on main. No persistence or device calls here.
 * Errors remain in the editor or the network page. The ViewModel owns the validated draft.
 */
package app.lumoremote

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
internal fun IpSettingsControl(model: MenuSettingsModel, current: IpSettings, target: String) {
    val editor = model.ipEditor
    val automatic = stringResource(R.string.ip_automatic)
    val manual = stringResource(R.string.ip_manual)
    val title = stringResource(R.string.ip_settings)
    SettingsLink(
        title,
        { editor.open(current) },
        detail = stringResource(
            R.string.label_with_detail,
            if (current.automatic) automatic else manual,
            current.address,
        ),
        enabled = !model.busy,
    )
    val draft = editor.draft ?: return
    val value = draft.value
    if (draft.reviewing) {
        val summary = if (value.automatic) automatic else stringResource(
            R.string.ip_summary,
            value.address,
            value.mask,
            value.gateway,
            value.primary.ifEmpty { "—" },
            value.secondary.ifEmpty { "—" },
        )
        ConfirmAction(
            stringResource(R.string.apply_ip_title, target),
            stringResource(R.string.apply_ip_warning, summary),
            stringResource(R.string.label_apply),
            editor::revise,
            model::applyIp,
            stringResource(R.string.label_edit),
        )
        return
    }
    AlertDialog(
        onDismissRequest = editor::close,
        title = { Text(title) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SettingsNote(target)
                SettingsChoices(listOf(automatic, manual), if (value.automatic) automatic else manual, true) {
                    editor.edit(value.copy(automatic = it == automatic))
                }
                if (value.automatic) SettingsNote(stringResource(R.string.ip_automatic_detail))
                else SettingsNote(stringResource(R.string.ip_manual_detail))
                val editable = !value.automatic
                IpField(R.string.ip_address_label, value.address, editable) { editor.edit(value.copy(address = it)) }
                IpField(R.string.subnet_mask, value.mask, editable) { editor.edit(value.copy(mask = it)) }
                IpField(R.string.default_gateway, value.gateway, editable) { editor.edit(value.copy(gateway = it)) }
                IpField(R.string.primary_dns, value.primary, editable) { editor.edit(value.copy(primary = it)) }
                IpField(R.string.secondary_dns, value.secondary, editable) { editor.edit(value.copy(secondary = it)) }
                editor.error?.let { StatusMessage(it.text()) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = editor::review,
                enabled = !model.busy && value != current && !(value.automatic && current.automatic),
            ) {
                Text(stringResource(R.string.ip_review))
            }
        },
        dismissButton = {
            TextButton(onClick = editor::close) { Text(stringResource(R.string.label_cancel)) }
        },
    )
}

@Composable
private fun IpField(
    @androidx.annotation.StringRes label: Int,
    value: String,
    editable: Boolean,
    edit: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { if (editable && it.length <= 15) edit(it) },
        label = { Text(stringResource(label)) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        readOnly = !editable,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
    )
}
