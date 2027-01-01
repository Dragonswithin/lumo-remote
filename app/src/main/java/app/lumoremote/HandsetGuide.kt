/**
 * Opens the individual remote's header guide and explains long presses and icons on the main thread.
 * Only the open dialog is remembered. TV instructions follow the current handset's available
 * controls. The guide performs no I/O, sends no device commands and has no device failure paths.
 */
package app.lumoremote

import androidx.annotation.StringRes
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun HandsetGuide(features: TvHandsetFeatures?, samsung: Boolean = false) {
    val feedback = LocalFeedback.current
    var show by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.label_remote_key_guide)
    IconButton(
        onClick = { show = true },
        modifier = Modifier.size(48.dp).semantics { contentDescription = title },
    ) {
        RemoteIcon(R.drawable.remote_help, litInk)
    }
    if (!show) return
    val close = { show = false }
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 560.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 6.dp)) {
                HandsetDialogHeader(title, close)
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SettingsLink(stringResource(R.string.feedback_short), {
                        close()
                        feedback()
                    })
                    if (samsung) SettingsNote(stringResource(R.string.guide_samsung))
                    else if (features != null) {
                        SettingsNote(stringResource(R.string.guide_intro))
                        SettingsNote(stringResource(R.string.guide_home))
                        if (features.picture) SettingsNote(stringResource(R.string.guide_picture))
                        GuideItem(R.string.guide_volume) {
                            Column {
                                for (output in VolumeOutput.entries) RemoteIcon(output.meterIcon, litInk)
                            }
                        }
                        if (features.sleep)
                            GuideItem(R.string.guide_sleep) { RemoteIcon(R.drawable.remote_sleep) }
                        if (features.screen)
                            GuideItem(R.string.guide_screen) { RemoteIcon(R.drawable.remote_screen) }
                        GuideItem(R.string.guide_cast_shortcut) { RemoteIcon(R.drawable.shortcut_cast) }
                        GuideItem(R.string.guide_cast_app) { RemoteIcon(R.drawable.shortcut_cast) }
                    } else SettingsNote(stringResource(R.string.guide_soundbar))
                    GuideItem(R.string.guide_power) { RemoteIcon(R.drawable.remote_power) }
                    val apps = when {
                        samsung -> R.string.guide_samsung_apps
                        features != null -> R.string.guide_shortcuts
                        else -> R.string.guide_apps
                    }
                    GuideItem(apps) {
                        RemoteIcon(R.drawable.remote_apps)
                    }
                    GuideItem(R.string.guide_settings) { RemoteIcon(R.drawable.remote_settings) }
                }
            }
        }
    }
}

@Composable
private fun GuideItem(@StringRes explanation: Int, symbol: @Composable () -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.widthIn(min = 40.dp).clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) {
            symbol()
        }
        Text(stringResource(explanation))
    }
}
