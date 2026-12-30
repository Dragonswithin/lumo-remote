/**
 * Presents Cast status, the browser link and explicit consent for one TV. Compose runs on
 * the main thread and keeps the unchecked prompt in memory. The ViewModel performs all device
 * work and reports errors. Neither opening the policy nor closing the dialog sends a choice.
 */
package app.lumoremote

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun TvCastSettings(
    model: MenuSettingsModel,
    tv: RemoteDevice,
    update: (DeviceRoster) -> Unit,
    openPolicy: () -> Boolean,
) {
    val review = rememberTermsGuide(tv, update, { model.refresh() }, cast = true)
    val setup = model.castSetup ?: return
    val available = setup.offer?.matches(tv) == true
    val reviewed = model.canConfirm(tv)
    var confirming by remember(tv.id, tv.host, reviewed) { mutableStateOf(false) }
    Text(stringResource(setup.label), style = MaterialTheme.typography.titleMedium)
    SettingsNote(stringResource(setup.help))
    SettingsLink(
        stringResource(R.string.cast_policy),
        { model.reviewPolicy(tv, openPolicy) },
        detail = stringResource(R.string.cast_policy_browser),
        enabled = !model.busy,
    )
    if (available) {
        SettingsNote(stringResource(R.string.cast_choice_warning))
        if (reviewed)
            SettingsButton(
                stringResource(R.string.cast_choice_start),
                { confirming = true },
                Modifier.fillMaxWidth(),
            )
        else SettingsNote(stringResource(R.string.cast_policy_first))
    } else if (setup.terms == TvTerms.ACCEPTED && setup.googleOptIn == false) {
        SettingsNote(stringResource(R.string.cast_choice_unavailable))
    }
    if (confirming && reviewed) {
        GoogleOptInDialog(tv, model::cancelOptIn) { acknowledged -> model.optIn(tv, acknowledged) }
    }
    HorizontalDivider()
    SettingsLink(
        stringResource(R.string.cast_review),
        review,
        detail = stringResource(R.string.cast_review_detail),
        enabled = !model.busy,
    )
    val bluetooth = LocalTvBluetooth.current
    SettingsButton(
        stringResource(R.string.cast_check_receiver),
        model::checkCastReceiver,
        enabled = !bluetooth && !model.busy,
    )
    SettingsNote(stringResource(if (bluetooth) R.string.bluetooth_needs_wifi else R.string.cast_check_detail))
}

@Composable
private fun GoogleOptInDialog(tv: RemoteDevice, cancel: () -> Unit, submit: (Boolean) -> Unit) {
    var acknowledged by remember(tv.id, tv.host) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(stringResource(R.string.cast_choice_title)) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("${tv.model} · ${tv.place}", style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.cast_choice_warning))
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(acknowledged, role = Role.Checkbox) { acknowledged = it },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Checkbox(checked = acknowledged, onCheckedChange = null)
                    Text(stringResource(R.string.cast_choice_read))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = acknowledged, onClick = { submit(acknowledged) }) {
                Text(stringResource(R.string.cast_choice_confirm))
            }
        },
        dismissButton = { TextButton(onClick = cancel) { Text(stringResource(R.string.label_cancel)) } },
    )
}
