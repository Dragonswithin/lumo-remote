/**
 * Displays app identity, offline help and the policy compiled from PRIVACY.md. Main-thread Compose
 * only. Closing returns to the original screen. No device, storage or network access is required.
 */
package app.lumoremote

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun AboutLink(compact: Boolean = false) {
    var open by rememberSaveable { mutableStateOf(false) }
    val label = stringResource(R.string.about_lumo)
    if (compact)
        TextButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.app_privacy_title))
        }
    else SettingsLink(label, { open = true }, detail = stringResource(R.string.about_detail))
    if (open) {
        var policy by rememberSaveable { mutableStateOf(compact) }
        val close = { if (policy && !compact) policy = false else open = false }
        Dialog(
            onDismissRequest = close,
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            NativeSettingsPage(
                if (policy) stringResource(R.string.app_privacy_title) else label,
                back = close,
                backLabel =
                    stringResource(if (policy && !compact) R.string.back else R.string.close),
            ) {
                if (policy) PolicyText()
                else {
                    SettingsPanel {
                        Text(
                            stringResource(
                                R.string.app_version,
                                BuildConfig.VERSION_NAME,
                                BuildConfig.VERSION_CODE,
                            )
                        )
                        Text(stringResource(R.string.about_publisher, BuildConfig.APPLICATION_ID))
                        Text(stringResource(R.string.about_compatibility))
                    }
                    SettingsLink(stringResource(R.string.app_privacy_title), { policy = true })
                    SettingsPanel {
                        Text(stringResource(R.string.help_title), Modifier.semantics { heading() })
                        SettingsNote(stringResource(R.string.local_help))
                    }
                }
            }
        }
    }
}

@Composable
private fun PolicyText() {
    val rows = stringArrayResource(R.array.app_privacy)
    Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleMedium)
    SelectionContainer {
        Column {
            for (line in rows) {
                if (line.startsWith("## "))
                    Text(
                        line.removePrefix("## "),
                        Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                    )
                else Text(line, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}
