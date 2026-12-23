/**
 * Lists a Samsung TV's apps on the UI thread and opens the one the user taps. The buttons work only
 * while the TV is on. [SamsungRemoteModel] loads the list, asks the TV and supplies the messages.
 * No I/O or persistence.
 */
package app.lumoremote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun SamsungAppsScreen(model: SamsungRemoteModel, lanAllowed: Boolean, back: () -> Unit) {
    val notice = if (lanAllowed) model.power.tvControlsNotice else stringResource(R.string.tv_needs_access)
    val ready = notice == null
    LaunchedEffect(model.target, ready) { if (ready) model.loadApps() }
    NativeSettingsPage(stringResource(R.string.shortcut_apps), back = back, scroll = false) {
        val list = model.apps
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
            items(list?.apps.orEmpty(), key = { it.id }) { app ->
                val opening = model.launching == app.id
                SettingsButton(
                    if (opening) stringResource(R.string.opening_app, app.name) else app.name,
                    { model.open(app) },
                    Modifier.fillMaxWidth(),
                    enabled = ready && model.launching == null,
                    // A description would hide the progress text from a screen reader.
                    description = if (opening) null else stringResource(R.string.launch_on_tv, app.name),
                )
            }
            if (list?.complete == false) item("more") { SettingsNote(stringResource(R.string.samsung_more_apps)) }
        }
    }
}
