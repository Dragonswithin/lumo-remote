/**
 * Offers the TV’s setup remote from Cast settings and when the TV blocks app launches. Compose
 * runs on the main thread and saves only whether help is open for this TV. The ViewModels handle
 * key delivery, status checks and errors. This screen has no device or storage access.
 */
package app.lumoremote

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

/** Recheck on entry, when SmartCast opens or when the first eligible input becomes available. */
@Composable
internal fun WatchTvApps(shell: RemoteShellModel, tv: RemoteDevice, page: String, state: TvState?) {
    val selected = state?.selected
    val firstInput = !tv.appsAllowed && tv.homeInput == null && selected?.homeEligible == true
    LaunchedEffect(tv.id, page, tv.appsEnabled, selected?.smartCast == true, firstInput) {
        shell.checkTerms(tv.id)
    }
}

@Composable
internal fun rememberTermsGuide(
    tv: RemoteDevice,
    update: (DeviceRoster) -> Unit,
    refresh: (String) -> Unit,
    cast: Boolean = false,
): () -> Unit {
    // Keep the dialog outside the lazy list so scrolling or rotating cannot discard it.
    var showing by rememberSaveable(tv.id, cast) { mutableStateOf(false) }
    if (showing)
        TermsDialog(
            tv,
            update,
            {
                showing = false
                if (cast || tv.termsPending) refresh(tv.id)
            },
            cast,
        )
    return { showing = true }
}

@Composable
internal fun TvCastSettings(model: MenuSettingsModel, tv: RemoteDevice, update: (DeviceRoster) -> Unit) {
    val review = rememberTermsGuide(tv, update, { model.refresh() }, cast = true)
    val setup = model.castSetup ?: return
    Text(stringResource(setup.label), style = MaterialTheme.typography.titleMedium)
    SettingsNote(stringResource(setup.help))
    SettingsLink(
        stringResource(R.string.cast_review),
        review,
        detail = stringResource(R.string.cast_review_detail),
        enabled = !model.busy,
    )
    SettingsButton(
        stringResource(R.string.cast_check_receiver),
        model::checkCastReceiver,
        enabled = !model.busy,
    )
    SettingsNote(stringResource(R.string.cast_check_detail))
}

@Composable
internal fun TvTermsHelp(
    tv: RemoteDevice,
    review: () -> Unit,
    enabled: Boolean,
    setup: Boolean = false,
) {
    if (tv.kind != "tv") return
    if (tv.termsPending) {
        SettingsLink(
            stringResource(R.string.tv_terms_review),
            review,
            detail =
                stringResource(if (setup) R.string.tv_terms_setup else R.string.tv_terms_required),
            enabled = enabled,
        )
    }
}

@Composable
private fun TermsDialog(
    tv: RemoteDevice,
    update: (DeviceRoster) -> Unit,
    close: () -> Unit,
    cast: Boolean,
    model: TvTermsModel = viewModel(),
) {
    val activity = LocalActivity.current
    DisposableEffect(tv.id) {
        model.open(tv.id)
        onDispose { if (activity?.isChangingConfigurations != true) model.leave() }
    }
    val press = { key: String -> model.key(tv.id, key) }
    val result = remember { BringIntoViewRequester() }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(if (cast) R.string.cast_review_title else R.string.tv_terms_title)) },
        text = {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("${tv.model} · ${tv.host}")
                Text(stringResource(if (cast) R.string.cast_review_steps else R.string.tv_terms_steps))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SettingsButton(
                        stringResource(R.string.tv_terms_show),
                        { press("home") },
                        Modifier.weight(1.6f),
                    )
                    SettingsButton(
                        stringResource(R.string.key_menu),
                        { press("menu") },
                        Modifier.weight(1f),
                    )
                }
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    DirectionDisc(168.dp, true, press)
                }
                SettingsButton(
                    stringResource(R.string.label_back_on_tv),
                    { press("back") },
                    Modifier.fillMaxWidth(),
                )
                if (model.message.isEmpty() && !model.checking)
                    Text(stringResource(R.string.tv_terms_check))
                else {
                    StatusMessage(
                        if (model.checking) stringResource(R.string.tv_terms_checking)
                        else model.message,
                        Modifier.bringIntoViewRequester(result),
                    )
                    LaunchedEffect(model.message) {
                        withFrameNanos {}
                        result.bringIntoView()
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { model.check(tv.id, update, cast) }, enabled = !model.checking) {
                Text(stringResource(R.string.label_check_again))
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.close)) } },
    )
}
