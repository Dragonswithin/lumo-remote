/**
 * Shows paired devices, TV app requirements and setup results. Composes on the main thread without
 * device access. Confirmation choices are transient. The wizard persists selections and reports
 * removal failures.
 */
package app.lumoremote

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource

@Composable
internal fun SavedRemotes(
    model: SetupModel,
    roster: DeviceRoster?,
    active: RemoteDevice?,
    enabled: Boolean,
    access: Boolean,
) {
    val devices = roster?.devices.orEmpty()
    val multiple = devices.size > 1
    val complete = model.step == SetupStep.CONNECTED && active != null
    if (complete) {
        Text("${active.model} · ${active.host}")
        TvTermsHelp(
            active,
            rememberTermsGuide(active, model::updateTerms, model::checkTerms),
            enabled && access,
            setup = true,
        )
        SetupButton(
            if (active.kind == "tv") stringResource(R.string.label_open_tv_remote)
            else stringResource(R.string.label_open_soundbar_remote),
            enabled,
        ) {
            model.finish(active.id)
        }
        SetupButton(stringResource(R.string.label_add_another_device), enabled) {
            model.move(SetupStep.DEVICES)
        }
        if (multiple) SwitchingHelp()
        SetupPrivacy(model, active, enabled)
        return
    }
    if (devices.isEmpty()) {
        Text(
            stringResource(R.string.label_first_device),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(stringResource(R.string.first_device_hint))
    } else {
        var details by rememberSaveable { mutableStateOf<String?>(null) }
        var removing by remember { mutableStateOf<RemoteDevice?>(null) }
        for (row in devices) {
            key(row.id) {
                val kind =
                    if (row.kind == "tv") stringResource(R.string.device_tv)
                    else stringResource(R.string.device_soundbar)
                val current =
                    if (active?.id == row.id) stringResource(R.string.active_device_mark) else ""
                SettingsLink(
                    row.model,
                    { model.finish(row.id) },
                    detail = stringResource(R.string.open_saved_remote, kind, row.host, current),
                    enabled = enabled,
                )
                val expanded = details == row.id
                TextButton(onClick = { details = if (expanded) null else row.id }) {
                    Text(
                        if (expanded) stringResource(R.string.label_hide_details)
                        else stringResource(R.string.label_device_details)
                    )
                }
                if (expanded) {
                    TvTermsHelp(
                        row,
                        rememberTermsGuide(row, model::updateTerms, model::checkTerms),
                        enabled && access,
                        details = true,
                    )
                    SetupPrivacy(model, row, enabled)
                    TextButton(onClick = { removing = row }, enabled = enabled) {
                        Text(stringResource(R.string.label_remove_from_this_phone))
                    }
                }
            }
        }
        removing?.let { row ->
            val affected =
                devices.filter { it.volume?.barId == row.id && it.volume.output != VolumeOutput.TV }
            val effect =
                if (affected.isNotEmpty())
                    stringResource(R.string.removal_bar_effect, affected.joinToString { it.model })
                else if (row.volume?.sync == true) stringResource(R.string.removal_tv_effect)
                else ""
            val pairing = if (row.kind == "tv") stringResource(R.string.removal_pairing) else ""
            ConfirmAction(
                stringResource(R.string.confirm_remove_device),
                stringResource(
                    R.string.device_removal_message,
                    row.model,
                    row.host,
                    effect,
                    pairing,
                ),
                stringResource(R.string.label_remove),
                { removing = null },
                {
                    removing = null
                    model.remove(row.id)
                },
            )
        }
        if (multiple) SwitchingHelp()
    }
    SetupButton(stringResource(R.string.label_add_a_tv), enabled) { model.move(SetupStep.TV) }
    SetupButton(stringResource(R.string.label_add_a_soundbar), enabled) {
        model.move(SetupStep.BAR)
    }
    if (devices.isEmpty() && roster?.complete != true)
        TextButton(
            onClick = { model.finish() },
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.label_set_up_later))
        }
    AboutLink(compact = true)
}

@Composable
private fun SwitchingHelp() {
    SettingsNote(stringResource(R.string.device_swipe_help))
}

@Composable
private fun SetupPrivacy(model: SetupModel, row: RemoteDevice, enabled: Boolean) {
    if (row.kind != "tv") return
    row.privacy?.let { report ->
        val resources = androidx.compose.ui.platform.LocalResources.current
        if (report.checked > 0)
            SettingsNote(
                stringResource(
                    R.string.private_defaults_confirmed,
                    report.confirmed,
                    report.checked,
                )
            )
        for ((state, label) in
            listOf(
                PrivacyState.SHARED to R.string.privacy_review,
                PrivacyState.UNVERIFIED to R.string.privacy_unverified,
                PrivacyState.UNAVAILABLE to R.string.privacy_unsupported,
            )) {
            val controls = report.states.filterValues { it == state }.keys
            if (controls.isNotEmpty())
                SettingsNote(
                    stringResource(label, controls.joinToString { resources.getString(it.title) })
                )
        }
    }
    TextButton(onClick = { model.finish(row.id, privacy = true) }, enabled = enabled) {
        Text(stringResource(R.string.label_check_tv_privacy))
    }
}
