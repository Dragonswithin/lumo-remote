/**
 * Shows phone-wide catalog consent, artwork choices and cache removal on the UI thread.
 * Drafts are transient. AppsModel handles worker I/O, persistence and errors. TV app icon
 * addresses come only from the downloaded list, so download settings stay hidden until a list is
 * saved. RemoteBackend turns both icon options off while no list is saved.
 */
package app.lumoremote

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

private enum class CatalogDialog { DOWNLOAD, OPTIONS, CLEAR }

@Composable
internal fun CatalogActions(model: AppsModel, note: String, downloaded: Boolean) {
    var dialog by remember { mutableStateOf<CatalogDialog?>(null) }
    val cancel = { dialog = null }
    Row(verticalAlignment = Alignment.CenterVertically) {
        SettingsNote(note, Modifier.weight(1f))
        TextButton(onClick = { dialog = CatalogDialog.DOWNLOAD }, modifier = Modifier.weight(1f)) {
            Text(stringResource(if (downloaded) R.string.label_update_app_list else R.string.download_full_list))
        }
    }
    if (downloaded)
        TextButton(onClick = { dialog = CatalogDialog.OPTIONS }) {
            Text(stringResource(R.string.app_download_settings))
        }
    val current = dialog ?: return
    val options = current == CatalogDialog.OPTIONS
    val clear = current == CatalogDialog.CLEAR
    var draft by remember { mutableStateOf(model.listing?.artwork ?: ArtworkOptions()) }
    AlertDialog(
        onDismissRequest = cancel,
        title = {
            Text(stringResource(when (current) {
                CatalogDialog.DOWNLOAD -> R.string.download_prompt
                CatalogDialog.OPTIONS -> R.string.app_download_settings
                CatalogDialog.CLEAR -> R.string.clear_app_downloads
            }))
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (options) {
                    val bluetooth = LocalTvBluetooth.current
                    Text(stringResource(R.string.artwork_privacy))
                    if (bluetooth) SettingsNote(stringResource(R.string.bluetooth_needs_wifi))
                    PreferenceSwitch(
                        stringResource(R.string.download_app_icons),
                        stringResource(R.string.download_app_icons_detail),
                        draft.apps,
                        !bluetooth || draft.apps,
                    ) { draft = draft.copy(apps = it) }
                    PreferenceSwitch(
                        stringResource(R.string.download_site_icons),
                        stringResource(R.string.download_site_icons_detail),
                        draft.sites,
                        !bluetooth || draft.sites,
                    ) { draft = draft.copy(sites = it) }
                    TextButton(onClick = { dialog = CatalogDialog.CLEAR }) {
                        Text(stringResource(R.string.clear_app_downloads))
                    }
                } else Text(stringResource(if (clear) R.string.clear_download_warning else R.string.download_notice))
            }
        },
        confirmButton = {
            TextButton(onClick = {
                cancel()
                when (current) {
                    CatalogDialog.DOWNLOAD -> model.downloadList()
                    CatalogDialog.OPTIONS -> model.saveIcons(draft)
                    CatalogDialog.CLEAR -> model.clearDownloads()
                }
            }) {
                Text(stringResource(when (current) {
                    CatalogDialog.DOWNLOAD -> R.string.download_once
                    CatalogDialog.OPTIONS -> R.string.label_save
                    CatalogDialog.CLEAR -> R.string.clear_app_downloads
                }))
            }
        },
        dismissButton = {
            TextButton(onClick = cancel) { Text(stringResource(R.string.label_cancel)) }
        },
    )
}
