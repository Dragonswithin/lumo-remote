/**
 * Presents the optional TV channel keys and a number pad on the UI thread. The pad closes when the
 * handset changes or powers down. A Samsung TV offers its channel list in place of a dash.
 * Presses use the remote model's key queue and error reporting.
 * Only the shell saves the preference through DeviceStore. No input is buffered or persisted here.
 */
package app.lumoremote

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

@Composable
internal fun ChannelControls(model: DeviceRemoteModel, enabled: Boolean) =
    ChannelControls(model.target, model.message, enabled, dash = true, press = { model.key(it) })

@Composable
internal fun ChannelControls(
    target: String,
    message: String,
    enabled: Boolean,
    dash: Boolean,
    press: (String) -> Unit,
    hold: ((String) -> WhileHeld)? = null,
) {
    var open by remember(target, enabled) { mutableStateOf(false) }
    val title = stringResource(R.string.channel_pad)
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val key = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
        RemoteKey(
            stringResource(R.string.channel_down_short),
            key,
            stringResource(R.string.channel_down),
            enabled,
            hold?.invoke("channel-down"),
        ) {
            press("channel-down")
        }
        RemoteKey(title, Modifier.weight(1.5f).fillMaxHeight(), enabled = enabled) { open = true }
        RemoteKey(
            stringResource(R.string.channel_up_short),
            key,
            stringResource(R.string.channel_up),
            enabled,
            hold?.invoke("channel-up"),
        ) {
            press("channel-up")
        }
    }
    if (open && enabled) NumberPad(title, message, dash, press) { open = false }
}

@Composable
private fun NumberPad(title: String, message: String, dash: Boolean, press: (String) -> Unit, close: () -> Unit) {
    Dialog(
        onDismissRequest = close,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            // Short windows keep 7, dash, 2 and OK together without scrolling between presses.
            val wide = maxWidth >= 420.dp && maxHeight < 420.dp
            val panel =
                Modifier.widthIn(max = if (wide) 560.dp else 356.dp)
                    .background(panelFill, RoundedCornerShape(22.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            val spacing = Arrangement.spacedBy(8.dp)
            if (wide) {
                Row(panel, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                        DigitKeys(dash, press, close)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = spacing) {
                        HandsetDialogHeader(title, close)
                        Column(
                            Modifier.verticalScroll(rememberScrollState()),
                            verticalArrangement = spacing,
                        ) {
                            StatusMessage(message)
                            PreviousChannel(dash, press)
                        }
                    }
                }
            } else {
                Column(panel, verticalArrangement = spacing) {
                    HandsetDialogHeader(title, close)
                    Column(
                        Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = spacing,
                    ) {
                        StatusMessage(message)
                        DigitKeys(dash, press, close)
                        PreviousChannel(dash, press)
                    }
                }
            }
        }
    }
}

@Composable
private fun DigitKeys(dash: Boolean, press: (String) -> Unit, close: () -> Unit) {
    // Preserve the physical order of the digits in right-to-left locales.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        val spacing = Arrangement.spacedBy(8.dp)
        Column(verticalArrangement = spacing) {
            repeat(3) { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = spacing) {
                    repeat(3) { column ->
                        val digit = (3 * row + column + 1).toString()
                        RemoteKey(digit, Modifier.weight(1f)) { press(digit) }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = spacing) {
                val key = Modifier.weight(1f).heightIn(min = 48.dp)
                if (dash) RemoteKey("−", key, stringResource(R.string.channel_dash)) { press("dash") }
                else RemoteKey(
                    stringResource(R.string.samsung_channels_short),
                    key,
                    stringResource(R.string.samsung_channels),
                ) {
                    press("channel-list")
                    close()
                }
                RemoteKey("0", key) { press("0") }
                OkKey(key) {
                    press("ok")
                    close()
                }
            }
        }
    }
}

@Composable
private fun PreviousChannel(dash: Boolean, press: (String) -> Unit) {
    RemoteKey(stringResource(R.string.channel_previous), Modifier.fillMaxWidth()) {
        press("prev")
    }
    if (dash) SettingsNote(stringResource(R.string.channel_hint))
}
