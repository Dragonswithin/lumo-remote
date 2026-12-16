/**
 * Keeps the remote on the handset and one site on a separate display. UI-thread windows for a
 * native session close when Lumo stops. A manually chosen Android presentation may survive app
 * switching. Changing TVs or losing a display revokes the page. No page state or URL is saved.
 */
package app.lumoremote

import android.app.Activity
import android.os.Handler
import android.os.Looper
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
    return key(request) {
        val activity = checkNotNull(LocalActivity.current)
        DisposableEffect(activity) {
            val window = activity.window
            val flags = (FLAG_SECURE or FLAG_KEEP_SCREEN_ON) and window.attributes.flags.inv()
            window.addFlags(flags)
            HomePause.casting = tv.id
            onDispose {
                HomePause.casting = null
                window.clearFlags(flags)
            }
        }
        var manual by remember { mutableStateOf(false) }
        if (manual) manualSession(request, tv, onRemote, close)
        else directSession(request, tv, onRemote, close) { manual = true }
    }
}

@Composable
private fun directSession(
    request: TvPageRequest,
    tv: RemoteDevice,
    onRemote: Boolean,
    close: () -> Unit,
    manual: () -> Unit,
): TvPageControls? {
    val model = viewModel<TvPageModel>()
    val owner = LocalLifecycleOwner.current
    val activity = checkNotNull(LocalActivity.current)
    var options by remember { mutableStateOf(false) }
    DisposableEffect(owner, request) {
        val main = Handler(Looper.getMainLooper())
        val stop = Runnable {
            model.leave()
            close()
        }
        val observer = LifecycleEventObserver { _, event ->
            // Android may put its consent picker in a separate full-screen activity.
            if (event == Lifecycle.Event.ON_START) main.removeCallbacks(stop)
            else if (event == Lifecycle.Event.ON_STOP) {
                if (model.sound?.state == SoundState.REQUESTING) main.postDelayed(stop, 60_000)
                else stop.run()
            }
        }
        owner.lifecycle.addObserver(observer)
        model.cast(request)
        onDispose {
            main.removeCallbacks(stop)
            owner.lifecycle.removeObserver(observer)
            model.leave()
        }
    }
    val output = model.output
    val display = rememberPageDisplay(activity, output, model::lostDisplay)
    val page = model.page
    val active = display != null && page != null && model.confirmed
    LaunchedEffect(display, page) {
        if (display != null && page != null && model.confirmed) display.open(page)
    }
    val error = display?.problem
    val failed = model.message.isNotEmpty()
    if (onRemote && (!active || options || error != null)) {
        val dismiss = {
            if (active && error == null) options = false else close()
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
                    when {
                        failed -> {
                            StatusMessage(model.message)
                            SettingsNote(stringResource(R.string.cast_tv_menu_hint))
                            SettingsButton(stringResource(R.string.cast_manual), manual)
                        }
                        active -> {
                            Text(checkNotNull(page).name, color = litInk)
                            SettingsNote(stringResource(R.string.cast_direct, tv.model))
                            if (error != null) StatusMessage(stringResource(error))
                            else PageSoundControl(model.sound)
                        }
                        else -> {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text(
                                if (output == null) stringResource(R.string.cast_connecting, tv.model)
                                else stringResource(R.string.cast_starting)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                if (failed || error != null) {
                    Button(onClick = {
                        options = false
                        if (active) checkNotNull(display).open(checkNotNull(page)) else model.cast(request)
                    }) { Text(stringResource(R.string.label_retry)) }
                } else if (active) {
                    TextButton(onClick = close) { Text(stringResource(R.string.cast_close)) }
                }
            },
            dismissButton = {
                TextButton(onClick = dismiss) {
                    Text(stringResource(when {
                        !active -> R.string.label_cancel
                        error != null -> R.string.cast_close
                        else -> R.string.label_remote
                    }))
                }
            },
        )
    }
    if (display == null || page == null || !model.confirmed) return null
    return remember(display, page) {
        TvPageControls(request.shortcut, page.name, display) { options = true }
    }
}

@Composable
private fun manualSession(
    request: TvPageRequest,
    tv: RemoteDevice,
    onRemote: Boolean,
    close: () -> Unit,
): TvPageControls? {
    val activity = checkNotNull(LocalActivity.current)
    val model = viewModel<TvPageModel>()
    val cast = remember(activity) { TvPageRoute(activity) }
    DisposableEffect(cast) {
        cast.start()
        onDispose { cast.stop() }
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
private fun rememberPageDisplay(
    activity: Activity,
    output: Display?,
    lost: () -> Unit = {},
): TvPageDisplay? {
    if (output == null) return null
    var display by remember(output) { mutableStateOf<TvPageDisplay?>(null) }
    DisposableEffect(output) {
        val dialog =
            try {
                TvPageDisplay(activity, output).apply {
                    setOnDismissListener {
                        display = null
                        lost()
                    }
                    show()
                }
            } catch (_: RuntimeException) {
                // Android can revoke a route or refuse a Presentation on a mirror-only display.
                null
            }
        display = dialog
        if (dialog == null) lost()
        onDispose {
            dialog?.setOnDismissListener(null)
            dialog?.dismiss()
        }
    }
    return display
}
