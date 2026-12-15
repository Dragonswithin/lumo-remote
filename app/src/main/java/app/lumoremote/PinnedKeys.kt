/**
 * Lays out every available pin in the remote's scrolling content on the UI thread. Filtering
 * leaves saved pins untouched. The remote model handles launches and failures on its workers.
 */
package app.lumoremote

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

private val pinPadding = 5.dp
private val pinGap = 6.dp
private val iconGap = 4.dp
private val minIcon = 18.dp
private val maxIcon = 36.dp

@Composable
private fun pinColumns(pins: List<PinnedShortcut>, width: Dp): Int {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = keyLabelStyle()
    return remember(pins, width, style, density, measurer) {
        with(density) {
            // Reserve space for icon and padding. Long labels can wrap at word boundaries.
            (minOf(3, pins.size) downTo 2).firstOrNull { count ->
                val keyWidth = (width - pinGap * (count - 1)) / count
                val available = (keyWidth - pinPadding * 2 - iconGap - minIcon).roundToPx()
                available > 0 &&
                    pins.all { pin ->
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
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = pinColumns(pins, maxWidth)
        val rows = remember(pins, columns) { pins.chunked(columns) }
        Column(verticalArrangement = Arrangement.spacedBy(pinGap)) {
            for (row in rows) {
                Row(
                    Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(pinGap),
                ) {
                    for (pin in row) {
                        val casting = website?.shortcut == pin.app
                        PinKey(
                            pin,
                            model,
                            casting || website == null && state?.app == pin.app,
                            artworkVersion,
                            Modifier.weight(1f).fillMaxHeight(),
                        ) {
                            if (casting) website.options() else model.openApp(pin.app, web)
                        }
                    }
                }
            }
        }
    }
}

/** Grow into the label's unused width without changing the grid or wrapping another line. */
@Composable
private fun Modifier.pinIcon(label: String, onPhone: Boolean, opening: Boolean): Modifier {
    val measurer = rememberTextMeasurer()
    val style = keyLabelStyle()
    val arrowWidth = if (onPhone) measurer.measure("↗", LocalTextStyle.current).size.width else 0
    return padding(end = iconGap)
        .layout { image, constraints ->
            val minimum = minIcon.roundToPx()
            val available = constraints.maxWidth - arrowWidth - minimum
            // Intrinsic row sizing and the transient opening message keep the original reservation.
            val extra =
                if (!constraints.hasBoundedWidth || available <= 0 || opening) 0
                else {
                    val text = measurer.measure(label, style, constraints = Constraints(maxWidth = available))
                    val widest = (0 until text.lineCount).maxOf { text.getLineRight(it) - text.getLineLeft(it) }
                    (available - ceil(widest).toInt()).coerceAtLeast(0)
                }
            val size = minOf(minimum + extra, maxIcon.roundToPx(), constraints.maxWidth, constraints.maxHeight)
            val icon = image.measure(Constraints.fixed(size, size))
            layout(size, size) { icon.placeRelative(0, 0) }
        }
        .clip(RoundedCornerShape(4.dp))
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
    val opening = model.launching == pin.app
    ConsoleButton(
        click,
        modifier.heightIn(min = 48.dp).semantics { if (!onPhone) selected = active },
        onPhone || model.launching == null,
        description = model.buttons.openLabel(pin.app, pin.label).text(),
        fill = if (active) litFill else keyFill,
        hold = RemoteAction.PINS,
    ) {
        Row(Modifier.padding(pinPadding), verticalAlignment = Alignment.CenterVertically) {
            if (active) SelectionCheck()
            else
                AppIcon(
                    pin.app,
                    custom?.url ?: artworkVersion,
                    Modifier.pinIcon(pin.label, onPhone, opening),
                )
            if (opening)
                StatusMessage(stringResource(R.string.label_opening), Modifier.weight(1f))
            else {
                // Center artwork and text together, keeping edge markers in place when present.
                KeyLabel(
                    pin.label,
                    Modifier.weight(1f, fill = active || onPhone).clearAndSetSemantics {},
                )
                if (onPhone) Text("↗", Modifier.clearAndSetSemantics {}, color = keyInk)
            }
        }
    }
}
