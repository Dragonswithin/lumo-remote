/**
 * Shows paired devices, TV app requirements and setup results. Composes on the main thread without
 * device access. Confirmation choices are transient. The wizard persists selections and reports
 * removal failures.
 */
package app.lumoremote

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
        Text("${active.model} · ${active.place}")
        if (!active.hasAddress) StatusMessage(stringResource(R.string.code_ready))
        if (active.samsungWake != null && !active.wakeAllowed)
            SettingsNote(stringResource(R.string.samsung_wake_setup_hint))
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
        SetupPrivacy(active, model, enabled && access)
        return
    }
    if (roster == null || devices.isEmpty()) {
        Text(
            stringResource(R.string.label_first_device),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(stringResource(R.string.first_device_hint))
    } else {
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
                    detail = stringResource(R.string.open_saved_remote, kind, row.place, current),
                    enabled = enabled,
                )
                if (active?.id == row.id && row.privacy?.deferred == true)
                    SetupPrivacy(row, model, enabled && access)
                TextButton(onClick = { removing = row }, enabled = enabled) {
                    Text(stringResource(R.string.label_remove_from_this_phone))
                }
            }
        }
        removing?.let { row ->
            val affected =
                devices.filter { it.volume?.barId == row.id && it.volume.output != VolumeOutput.TV }
            val effect =
                if (affected.isNotEmpty())
                    stringResource(R.string.removal_bar_effect, affected.joinToString { roster.label(it) })
                else if (row.volume?.sync == true) stringResource(R.string.removal_tv_effect)
                else ""
            val pairing = when {
                row.maker == DeviceMaker.SAMSUNG -> stringResource(R.string.removal_samsung)
                row.kind == "tv" -> stringResource(R.string.removal_pairing)
                else -> stringResource(R.string.removal_soundbar)
            }
            val groups = if (roster.groups.any { row.id in it.members }) stringResource(R.string.removal_groups) else ""
            ConfirmAction(
                stringResource(R.string.confirm_remove_device),
                if (row.hasAddress)
                    stringResource(R.string.device_removal_message, row.model, row.host, effect, groups, pairing)
                else stringResource(R.string.device_removal_unplaced, row.model, effect, groups, pairing),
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
    if (roster?.complete != true) {
        FeedbackLink()
        AboutLink(compact = true)
    }
}

@Composable
private fun SwitchingHelp() {
    SettingsNote(stringResource(R.string.device_swipe_help))
}

@Composable
private fun SetupPrivacy(row: RemoteDevice, model: SetupModel, enabled: Boolean) {
    // Only a SmartCast TV has the privacy settings this block reports on.
    if (row.kind != "tv" || !row.smartCast) return
    // A TV set up by its code made no privacy choices here, so there is nothing to review.
    if (!row.hasAddress && row.privacy == null) return
    row.privacy?.let { report ->
        val resources = androidx.compose.ui.platform.LocalResources.current
        if (report.deferred) {
            SettingsNote(stringResource(R.string.setup_defaults_deferred))
            SetupButton(stringResource(R.string.setup_retry_defaults), enabled) { model.retryDefaults(row.id) }
        }
        report.quickStart?.let {
            val label = when (it) {
                QuickStartState.VERIFIED -> R.string.setup_quick_verified
                QuickStartState.UNAVAILABLE -> R.string.setup_quick_unavailable
                QuickStartState.UNVERIFIED -> R.string.setup_quick_unverified
            }
            SettingsNote(stringResource(label))
        }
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
    SettingsNote(stringResource(R.string.check_tv_privacy_location))
}
