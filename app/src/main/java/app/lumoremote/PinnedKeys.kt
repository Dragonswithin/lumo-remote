/**
 * Lays out available favorites and a lazy overflow picker on the UI thread. Filtering never changes
 * saved pins. The picker keeps only scroll and visibility state. The remote model handles launches
 * and failures on its workers.
 */
package app.lumoremote

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
private fun pinColumns(pins: List<PinnedShortcut>, width: Dp): Int {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style =
        LocalTextStyle.current.copy(
            fontSize = 14.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
    return remember(pins, width, style, density, measurer) {
        with(density) {
            // Reserve space for icon and padding. Long labels can wrap at word boundaries.
            (minOf(3, pins.size) downTo 2).firstOrNull { count ->
                val available = ((width - 6.dp * (count - 1)) / count - 32.dp).roundToPx()
                available > 0 &&
                    pins.take(count * 2).all { pin ->
                        val result =
                            measurer.measure(
                                pin.label,
                                style,
                                maxLines = 2,
                                constraints = Constraints(maxWidth = available),
                            )
                        !result.hasVisualOverflow &&
                            (result.lineCount == 1 ||
                                pin.label.getOrNull(result.getLineEnd(0) - 1)?.isWhitespace() ==
                                    true)
                    }
            } ?: 1
        }
    }
}

@Composable
internal fun PinnedKeys(
    model: DeviceRemoteModel,
    state: TvState?,
    tvReady: Boolean,
    artworkVersion: Double?,
    web: WebsiteActions,
    website: TvPageControls?,
) {
    val pins = remember(model.buttons, tvReady) { model.buttons.remotePins(tvReady) }
    if (pins.isEmpty()) {
        if (!tvReady || model.buttons.pins.isNotEmpty()) return
        val navigate = LocalRemoteNavigation.current
        TextButton(onClick = { navigate("apps") }) { Text(stringResource(R.string.label_pin_apps)) }
        return
    }
    var show by rememberSaveable(model.target, tvReady) { mutableStateOf(false) }
    val launch: @Composable (PinnedShortcut, Modifier) -> Unit = { pin, modifier ->
        val casting = website?.shortcut == pin.app
        PinKey(pin, model, casting || website == null && state?.app == pin.app, artworkVersion, modifier) {
            show = false
            if (casting) website.options() else model.openApp(pin.app, web)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = pinColumns(pins, maxWidth)
        val count = columns * 2
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (row in pins.take(count).chunked(columns)) {
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (pin in row) launch(pin, Modifier.weight(1f).fillMaxHeight())
                }
            }
            if (pins.size > count)
                TextButton(onClick = { show = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.all_pinned_apps, pins.size))
                }
        }
    }
    if (show)
        AlertDialog(
            onDismissRequest = { show = false },
            title = { Text(stringResource(R.string.label_pinned_apps)) },
            text = {
                val keys = remember(pins) { pinKeys(pins) }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(pins, key = { index, _ -> keys[index] }) { _, pin ->
                        launch(pin, Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { show = false }) { Text(stringResource(R.string.close)) }
            },
        )
}

@Composable
private fun PinKey(
    pin: PinnedShortcut,
    model: DeviceRemoteModel,
    active: Boolean,
    artworkVersion: Double?,
    modifier: Modifier,
    click: () -> Unit,
) {
    val custom = model.buttons.custom.find { it.id == pin.app }
    val onPhone = custom?.opens == "phone"
    ConsoleButton(
        click,
        modifier.heightIn(min = 48.dp).semantics { if (!onPhone) selected = active },
        onPhone || model.launching == null,
        description = model.buttons.openLabel(pin.app, pin.label).text(),
        fill = if (active) litFill else keyFill,
        hold = RemoteAction.PINS,
    ) {
        Row(Modifier.padding(5.dp), verticalAlignment = Alignment.CenterVertically) {
            if (active) SelectionCheck()
            else
                AppIcon(
                    pin.app,
                    custom?.url ?: artworkVersion,
                    Modifier.padding(end = 4.dp).size(18.dp).clip(RoundedCornerShape(4.dp)),
                )
            if (model.launching == pin.app)
                StatusMessage(stringResource(R.string.label_opening), Modifier.weight(1f))
            else {
                KeyLabel(pin.label, Modifier.weight(1f).clearAndSetSemantics {})
                if (onPhone) Text("↗", Modifier.clearAndSetSemantics {}, color = keyInk)
            }
        }
    }
}
