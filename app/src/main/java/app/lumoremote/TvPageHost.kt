/**
 * Keeps one website on a separate Android display while the standard remote stays on the handset.
 * The window and browser live on the UI thread and survive switching apps for Quick Connect. A new
 * display, different TV or closed page revokes the session. No URL or page state is saved here.
 */
package app.lumoremote

import android.app.Activity
import android.view.Display
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.viewmodel.compose.viewModel

internal data class TvPageRequest(val tv: String, val shortcut: String)

internal class TvPageControls(
    val shortcut: String,
    val title: String,
    val display: TvPageDisplay,
    val options: () -> Unit,
)

@Composable
internal fun rememberTvPage(
    request: TvPageRequest?,
    tv: RemoteDevice?,
    onRemote: Boolean,
    close: () -> Unit,
): TvPageControls? {
    if (request == null) return null
    if (tv == null || tv.id != request.tv || !tv.appsAllowed) {
        LaunchedEffect(request) { close() }
        return null
    }
    return key(request) { pageSession(request, tv, onRemote, close) }
}

@Composable
private fun pageSession(
    request: TvPageRequest,
    tv: RemoteDevice,
    onRemote: Boolean,
    close: () -> Unit,
): TvPageControls? {
    val activity = checkNotNull(LocalActivity.current)
    val model = viewModel<TvPageModel>()
    val cast = remember(activity) { TvPageRoute(activity) }
    DisposableEffect(cast) {
        // Protect the handset during the gaps before and after Android attaches the TV window.
        val window = activity.window
        val flags = (FLAG_SECURE or FLAG_KEEP_SCREEN_ON) and window.attributes.flags.inv()
        window.addFlags(flags)
        HomePause.casting = tv.id
        cast.start()
        onDispose {
            cast.stop()
            HomePause.casting = null
            window.clearFlags(flags)
        }
    }
    val output = cast.output
    val display = rememberPageDisplay(activity, output)
    var options by remember(output) { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    DisposableEffect(output) {
        if (!closing) model.enter(tv.id, request.shortcut)
        onDispose { model.leave() }
    }
    val page = model.page
    val active = display != null && model.confirmed && page != null
    if (closing && output == null) {
        LaunchedEffect(Unit) { close() }
        return null
    }
    val finish = {
        if (output == null || closing) close()
        else {
            // Android Settings owns the Cast connection. Drop the page immediately and keep the
            // phone protected until the user disconnects from the system panel.
            closing = true
            model.leave()
            display?.reset()
            cast.settings()
        }
    }
    if (onRemote && (!active || options || display?.problem != null)) {
        val dismiss = {
            if (active && display?.problem == null) options = false else finish()
        }
        AlertDialog(
            onDismissRequest = dismiss,
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text(stringResource(R.string.cast_title)) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (closing) SettingsNote(stringResource(R.string.cast_disconnect))
                    else if (active) {
                        Text(checkNotNull(page).name, color = litInk)
                        SettingsNote(stringResource(R.string.cast_connected, cast.name))
                        display?.problem?.let {
                            StatusMessage(stringResource(it))
                            SettingsButton(stringResource(R.string.label_retry), {
                                options = false
                                display.open(page)
                            })
                        }
                    } else {
                        PageSetup(tv, model, cast, display)
                    }
                    if (cast.settingsMissing) SettingsNote(stringResource(R.string.cast_missing))
                    if (output == null || active || closing || display == null)
                        SettingsButton(stringResource(R.string.cast_settings), cast::settings,
                            Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                when {
                    closing -> TextButton(onClick = close) { Text(stringResource(R.string.label_remote)) }
                    active -> TextButton(onClick = finish) { Text(stringResource(R.string.cast_close)) }
                    display != null && page != null -> Button(
                        onClick = {
                            model.check { if (cast.output === output) display.open(it) }
                        },
                        enabled = !model.checking,
                    ) { Text(stringResource(R.string.cast_show)) }
                }
            },
            dismissButton = {
                if (!closing) TextButton(onClick = dismiss) {
                    Text(stringResource(if (active && display?.problem == null) R.string.label_remote
                        else if (active) R.string.cast_close else R.string.label_cancel))
                }
            },
        )
    }
    if (page == null || display == null || !model.confirmed) return null
    return remember(display, page) {
        TvPageControls(request.shortcut, page.name, display) { options = true }
    }
}

@Composable
private fun PageSetup(tv: RemoteDevice, model: TvPageModel, cast: TvPageRoute, display: TvPageDisplay?) {
    val page = model.page
    if (page != null) {
        Text(stringResource(R.string.label_with_detail, page.name, page.site), color = litInk)
        SettingsNote(stringResource(R.string.cast_privacy))
    }
    StatusMessage(model.message)
    if (model.checking) StatusMessage(stringResource(R.string.cast_checking))
    else if (page == null)
        SettingsButton(stringResource(R.string.label_retry), { model.check() })
    when {
        cast.unsupported -> StatusMessage(stringResource(R.string.cast_ambiguous))
        cast.output == null -> {
            Text(stringResource(R.string.cast_pick), color = litInk,
                style = MaterialTheme.typography.titleMedium)
            SettingsNote(stringResource(R.string.cast_instructions, tv.model))
            SettingsNote(stringResource(R.string.cast_return))
        }
        display == null -> StatusMessage(stringResource(R.string.cast_unsupported))
        page != null -> Text(stringResource(R.string.cast_confirm, cast.name))
    }
}

@Composable
private fun rememberPageDisplay(activity: Activity, output: Display?): TvPageDisplay? {
    if (output == null) return null
    var display by remember(output) { mutableStateOf<TvPageDisplay?>(null) }
    DisposableEffect(output) {
        val dialog =
            try {
                TvPageDisplay(activity, output).apply {
                    setOnDismissListener { display = null }
                    show()
                }
            } catch (_: RuntimeException) {
                // Android can revoke a route or refuse a Presentation on a mirror-only display.
                null
            }
        display = dialog
        onDispose {
            dialog?.setOnDismissListener(null)
            dialog?.dismiss()
        }
    }
    return display
}
