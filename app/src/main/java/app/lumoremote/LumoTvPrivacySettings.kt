/**
 * Draws the TV privacy page of a TV with Lumo TV on the main thread: that there is nothing of
 * SmartCast's to turn off, and the owner's choices for Google Chromecast. Accepting Google's terms
 * needs a box to be ticked first. Taking them back needs no question. The model sends each choice
 * and reads it again. The host opens the two pages of Google in the phone's browser.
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun LumoTvPrivacySettings(
    privacy: LumoTvPrivacy,
    target: String,
    enabled: Boolean,
    open: (String) -> Unit,
    choose: (CastChoice, Boolean) -> Unit,
) {
    SettingsNote(stringResource(R.string.lumo_tv_private))
    HorizontalDivider()
    Text(stringResource(R.string.lumo_tv_cast), style = MaterialTheme.typography.titleMedium)
    val accepted = privacy.accepted
    if (accepted == null) {
        SettingsNote(stringResource(R.string.lumo_tv_cast_missing))
        return
    }
    Text(
        stringResource(if (accepted) R.string.google_terms_accepted else R.string.google_terms_open),
        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
    SettingsNote(stringResource(if (accepted) R.string.google_terms_on else R.string.google_terms_off))
    SettingsLink(stringResource(R.string.google_terms_read), { open(GOOGLE_TERMS_URL) })
    SettingsLink(stringResource(R.string.cast_policy), { open(GOOGLE_POLICY_URL) })
    var asking by remember(target, accepted) { mutableStateOf(false) }
    SettingsButton(
        stringResource(if (accepted) R.string.google_terms_withdraw else R.string.google_terms_start),
        { if (accepted) choose(CastChoice.TERMS, false) else asking = true },
        Modifier.fillMaxWidth(),
        enabled,
    )
    if (asking) AcceptTerms(target, { asking = false }) {
        asking = false
        choose(CastChoice.TERMS, true)
    }
    for ((choice, on) in privacy.reports) {
        val (title, detail) = when (choice) {
            CastChoice.USAGE -> R.string.google_usage to R.string.google_usage_detail
            else -> R.string.google_crashes to R.string.google_crashes_detail
        }
        PreferenceSwitch(stringResource(title), stringResource(detail), on, enabled) { choose(choice, it) }
    }
}

@Composable
private fun AcceptTerms(target: String, cancel: () -> Unit, accept: () -> Unit) {
    var read by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(stringResource(R.string.google_terms_title)) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(target, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.google_terms_meaning))
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(read, role = Role.Checkbox) { read = it },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Checkbox(checked = read, onCheckedChange = null)
                    Text(stringResource(R.string.google_terms_box))
                }
            }
        },
        confirmButton = {
            TextButton(enabled = read, onClick = accept) { Text(stringResource(R.string.google_terms_accept)) }
        },
        dismissButton = { TextButton(onClick = cancel) { Text(stringResource(R.string.google_terms_later)) } },
    )
}
