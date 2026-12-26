/**
 * Displays privacy choices and the current terms status for one TV. A worker verifies writes and
 * checks terms through TvAppAccess, which maintains the saved app restriction. Reset guidance
 * points to the single control under System. For a TV with Lumo TV, LumoTvPrivacySettings draws the
 * page's own part and SmartCast's terms are left out. Missing settings are omitted and failed reads stay
 * visible as unconfirmed. No UI state is persisted here.
 */
package app.lumoremote

import android.app.Application
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal class PrivacySettingsModel(app: Application) : ScreenWorkerModel(app) {
    var snapshot by mutableStateOf<PrivacySnapshot?>(null)
        private set

    var results by mutableStateOf(emptyMap<String, String>())
        private set

    private var deviceId = ""

    fun enter(id: String) =
        enterPage(id) {
            deviceId = id
            refresh()
        }

    fun refresh() = change(emptyMap())

    fun resetAdvertisingId() {
        if (busy || snapshot?.resetAdvertisingId != true) return
        val target = deviceId
        val active = operationActive()
        work({
            RemoteBackend.get(getApplication()).settings.action(
                target, "tv", TV_ADS, RESET_AD_ID, "", "", active = active,
            )
        }) {
            status = uiString(if (it) R.string.ad_reset_sent else R.string.action_disconnected)
        }
    }

    fun change(changes: Map<PrivacyControl, String>) {
        val target = deviceId
        work(
            {
                val backend = RemoteBackend.get(getApplication())
                val menu = backend.privacyMenu(target)
                val messages =
                    changes
                        .mapValues { (control, value) ->
                            try {
                                menu.device.requirePower()
                                menu.change(control.folder, control.name, value)
                                uiString(R.string.privacy_applied, value)
                            } catch (e: Exception) {
                                uiString(R.string.privacy_unchanged, display(e.userMessage()))
                            }
                        }
                        .mapKeys { it.key.name }
                if (changes.isNotEmpty()) backend.tvBackups.changed(target)
                val terms =
                    runCatching { backend.tvApps.check(target) }.getOrDefault(TvTerms.UNKNOWN)
                menu.privacy(terms = terms).copy(lumoTv = menu.device.lumoTvPrivacy()) to messages
            },
            failed = {
                snapshot = snapshot?.copy(terms = TvTerms.UNKNOWN)
                status = display(it.userMessage())
            },
        ) { (updated, messages) ->
            snapshot = updated
            results = messages
        }
    }

    fun choose(choice: CastChoice, on: Boolean) {
        val target = deviceId
        work(
            {
                val menu = RemoteBackend.get(getApplication()).privacyMenu(target)
                menu.device.choose(choice, on)
                menu.device.lumoTvPrivacy()
            },
            failed = { status = display(it.userMessage()) },
        ) { updated -> snapshot = snapshot?.copy(lumoTv = updated) }
    }

    override fun clearDraft() {
        snapshot = null
        results = emptyMap()
    }
}

@Composable
internal fun PrivacySettingsScreen(
    model: PrivacySettingsModel,
    target: String,
    open: (String) -> Unit,
    navigate: (String) -> Unit,
) {
    NativeSettingsPage(
        stringResource(R.string.label_tv_privacy),
        back = { navigate("settings") },
        backLabel = stringResource(R.string.label_settings),
        card = true,
    ) {
        SettingsNote(target)
        val snapshot = model.snapshot
        val readings = snapshot?.readings.orEmpty()
        val fixable = readings.filter { it.canMakePrivate }
        val lumoTv = snapshot?.lumoTv
        if (lumoTv == null && readings.isNotEmpty()) {
            val report = PrivacyReport(readings.associate { it.control to it.state })
            StatusMessage(
                when {
                    report.checked > 0 ->
                        stringResource(R.string.privacy_confirmed, report.confirmed, report.checked)
                    report.hasUnknown -> stringResource(R.string.privacy_not_confirmed)
                    else -> stringResource(R.string.privacy_unavailable)
                }
            )
            SettingsNote(stringResource(R.string.privacy_scope))
        }
        if (fixable.isNotEmpty())
            SettingsButton(
                stringResource(R.string.label_apply_private_settings),
                { model.change(fixable.associate { it.control to it.control.privateValue }) },
                Modifier.fillMaxWidth(),
                !model.busy,
            )
        if (model.busy) StatusMessage(stringResource(R.string.label_reading_privacy))
        StatusMessage(model.status)
        if (lumoTv != null) LumoTvPrivacySettings(lumoTv, target, !model.busy, open, model::choose)
        for (reading in readings) {
            val stateLabel = when (reading.state) {
                PrivacyState.UNAVAILABLE -> continue
                PrivacyState.PRIVATE -> R.string.label_private
                PrivacyState.SHARED -> R.string.label_not_private
                PrivacyState.UNVERIFIED -> R.string.label_unconfirmed
            }
            val control = reading.control
            HorizontalDivider()
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    stringResource(control.title),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    stringResource(stateLabel),
                    color =
                        when (reading.state) {
                            PrivacyState.PRIVATE ->
                                if (keyInk.luminance() < .5f) Color(0xFF116434) else Color(0xFF9EE0AE)
                            PrivacyState.SHARED -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            SettingsNote(
                when (control.name) {
                    "smart_interactivity" -> stringResource(R.string.viewing_data_help)
                    "limit_ad_tracking" -> stringResource(R.string.ad_tracking_help)
                    else -> stringResource(R.string.ad_replacement_help)
                }
            )
            SettingsNote(stringResource(R.string.privacy_recommended, control.privateValue))
            SettingsChoices(reading.choices, reading.value, !model.busy && reading.enabled) {
                model.change(mapOf(control to it))
            }
            if (!reading.enabled && reading.choices.isNotEmpty()) {
                SettingsNote(stringResource(R.string.setting_locked_now))
            }
            model.results[control.name]?.let {
                Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        if (snapshot?.resetAdvertisingId == true) {
            val label = stringResource(R.string.ad_reset_label)
            var confirm by remember(snapshot, target) { mutableStateOf(false) }
            SettingsButton(label, { confirm = true }, enabled = !model.busy)
            if (confirm) ConfirmAction(
                stringResource(R.string.label_with_detail, label, target),
                stringResource(R.string.confirm_ad_reset),
                label,
                { confirm = false },
                {
                    confirm = false
                    model.resetAdvertisingId()
                },
            )
        }
        if (snapshot != null && lumoTv == null && !model.busy) PrivacyTerms(snapshot)
        // Keep the result in view when a refresh adds or removes the reset link.
        val refresh = remember { BringIntoViewRequester() }
        var rechecking by remember { mutableStateOf(false) }
        LaunchedEffect(model.busy, rechecking) {
            if (rechecking && !model.busy) {
                withFrameNanos {}
                refresh.bringIntoView()
                rechecking = false
            }
        }
        SettingsButton(
            stringResource(R.string.label_refresh),
            {
                rechecking = true
                model.refresh()
            },
            Modifier.bringIntoViewRequester(refresh),
            enabled = !model.busy,
        )
    }
}

@Composable
private fun PrivacyTerms(snapshot: PrivacySnapshot) {
    HorizontalDivider()
    Text(
        stringResource(snapshot.terms.label),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.titleMedium,
    )
    SettingsNote(
        stringResource(
            when (snapshot.terms) {
                TvTerms.ACCEPTED -> R.string.privacy_terms_reset
                TvTerms.PENDING -> R.string.privacy_terms_review
                TvTerms.UNKNOWN -> R.string.privacy_terms_retry
            }
        )
    )
    if (snapshot.canClearTerms) SettingsNote(stringResource(R.string.privacy_reset_location))
}
