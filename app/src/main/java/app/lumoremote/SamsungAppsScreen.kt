/**
 * Lists, opens and pins a Samsung TV's apps on the UI thread. Saved pins can be removed even if the
 * TV no longer lists an app. [SamsungRemoteModel] loads and saves pins, asks the TV and supplies the
 * messages. A TV that rejects its saved token offers pairing again. No I/O or persistence in the UI.
 */
package app.lumoremote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun SamsungAppsScreen(model: SamsungRemoteModel, lanAllowed: Boolean, navigate: (String) -> Unit) {
    val notice = if (lanAllowed) model.power?.tvControlsNotice else stringResource(R.string.tv_needs_access)
    val ready = lanAllowed && model.controlsEnabled
    LaunchedEffect(model.target, ready) { if (ready) model.loadApps() }
    NativeSettingsPage(stringResource(R.string.shortcut_apps), back = { navigate("remote") }, scroll = false) {
        if (model.removedByTv) {
            SettingsLink(stringResource(R.string.issue_pair_again), { navigate(PAIR_TV) })
            return@NativeSettingsPage
        }
        val list = model.apps
        val pins = model.pins.map { it.id }.toSet()
        // A TV may give a common app a different name. The button and its Unpin action must agree.
        val available = (model.pins + list?.apps.orEmpty()).distinctBy { it.id }
        notice?.let { SettingsNote(it) }
        StatusMessage(model.message)
        if (ready && list == null) {
            if (model.message.isEmpty()) StatusMessage(stringResource(R.string.label_loading_apps))
            else SettingsButton(stringResource(R.string.label_retry), model::loadApps)
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 12.dp),
        ) {
            items(available, key = { "app/" + it.id }) { app ->
                val opening = model.launching == app.id
                val pinned = app.id in pins
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SettingsButton(
                        if (opening) stringResource(R.string.opening_app, app.name) else app.name,
                        { model.open(app) },
                        Modifier.weight(1f),
                        enabled = ready && model.launching == null,
                        description = if (opening) null else stringResource(R.string.launch_on_tv, app.name),
                    )
                    SettingsButton(
                        stringResource(if (pinned) R.string.unpin else R.string.pin_app),
                        { model.pin(app, !pinned) },
                        Modifier.widthIn(min = 72.dp),
                        enabled = !model.savingPins,
                        active = pinned,
                        description = stringResource(
                            if (pinned) R.string.unpin_name else R.string.pin_name_to_remote,
                            app.name,
                        ),
                    )
                }
            }
            if (list?.complete == false) item("more") { SettingsNote(stringResource(R.string.samsung_more_apps)) }
        }
    }
}
