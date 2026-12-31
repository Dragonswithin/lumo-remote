/**
 * Presents the current desktop's touchpad, private editor and shortcut row on the UI thread.
 * The editor stays mounted as Android changes the keyboard insets. Only the touchpad yields
 * space. Dismissing the keyboard drops the draft. Errors use fixed messages from the model.
 * No scrolling, saved state, blocking work or device I/O.
 */
package app.lumoremote

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DesktopPanel(model: DesktopKeyboard, pad: PointerModel, title: String) {
    val controller = LocalSoftwareKeyboardController.current
    val openedHere = remember(pad) { !pad.open }
    LaunchedEffect(pad, pad.supported, pad.closing) {
        if (pad.open) pad.refresh()
        else if (pad.supported && !pad.closing && model.showing) pad.toggle()
    }
    var shown by remember { mutableStateOf(false) }
    val visible = WindowInsets.isImeVisible
    LaunchedEffect(visible) {
        // A switch from the ordinary editor can briefly hide its previous input method.
        if (visible) withFrameNanos { }
        if (visible) shown = true
        else if (shown) model.focus(false)
    }
    BackHandler { model.focus(false) }
    DisposableEffect(model) {
        onDispose {
            model.focus(false)
            if (openedHere) pad.close()
            controller?.hide()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 6.dp)) {
        // Choose by width only. Changing the editor's parent when the IME arrives would
        // tear down its input connection during the very first keystroke.
        val wide = maxWidth >= 540.dp
        val short = maxHeight < 190.dp
        val header = @Composable { DesktopHeader(model, title) }
        val surface = @Composable {
            Touchpad(pad, stringResource(R.string.desktop_waiting), Modifier.fillMaxSize(), desktop = true, oneLine = true)
        }
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(if (short) 2.dp else 6.dp)) {
            if (wide) {
                Row(Modifier.weight(1f).padding(top = 3.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.weight(1.3f)) { surface() }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                        Box(Modifier.weight(1f)) { header() }
                        DesktopField(model, Modifier.fillMaxWidth().weight(1f).heightIn(max = 54.dp))
                    }
                }
            } else {
                Box(Modifier.fillMaxWidth().height(if (short) 36.dp else 54.dp)) { header() }
                Box(Modifier.fillMaxWidth().weight(1f)) { surface() }
                DesktopField(model, Modifier.fillMaxWidth().height(if (short) 36.dp else 48.dp))
            }
            DesktopKeyRow(model, Modifier.height(if (short) 38.dp else 48.dp))
        }
    }
}

@Composable
private fun DesktopHeader(model: DesktopKeyboard, title: String) {
    val notice = model.notice
    val close = stringResource(R.string.desktop_close)
    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        if (notice != null) {
            Text(
                stringResource(notice),
                Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
                maxLines = 2,
                lineHeight = 1.15.em,
                autoSize = TextAutoSize.StepBased(8.sp, 16.sp, .5.sp),
            )
        } else {
            Column(Modifier.weight(1f).padding(start = 8.dp)) {
                Text(
                    stringResource(R.string.desktop_title),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    autoSize = TextAutoSize.StepBased(10.sp, 19.sp, .5.sp),
                    lineHeight = 1.1.em,
                )
                Text(
                    title,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = { model.focus(false) }, modifier = Modifier.focusProperties { canFocus = false }) {
            Box(Modifier.semantics { contentDescription = close }) {
                RemoteIcon(R.drawable.remote_close, tint = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun DesktopField(model: DesktopKeyboard, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.weight(1f).fillMaxHeight().keyFace(litFill, RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                Modifier.clearAndSetSemantics {}.padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RemoteIcon(R.drawable.remote_keyboard, litInk, 20.dp)
                Text(
                    if (model.maskedCount == 0) stringResource(R.string.desktop_type)
                    else "•".repeat(model.maskedCount.coerceAtMost(24)),
                    maxLines = 1,
                    color = litInk,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            AndroidView(
                factory = { DesktopEditor(it, model) },
                modifier = Modifier.matchParentSize(),
            )
        }
        if (model.needsSend) {
            TextButton(
                onClick = model::sendRemaining,
                enabled = model.draftSize > 0,
                modifier = Modifier.focusProperties { canFocus = false },
            ) { Text(stringResource(R.string.typing_send)) }
        }
    }
}
