/**
 * Presents an adaptive input or preset picker anchored to the handset on the UI thread. The caller
 * owns dismissal and sends the selected value. Input buttons share one measured label size.
 * No I/O, storage or device errors occur here.
 */
package app.lumoremote

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

private val pickerPadding = 10.dp
private val buttonPadding = 6.dp
private val buttonGap = 6.dp

// Fit the whole grid at once. Exceptionally long custom names can wrap at the minimum.
internal fun inputLabelSize(labels: List<String>, fits: (String, Int) -> Boolean): Int =
    (KEY_LABEL_SP downTo 13).firstOrNull { size -> labels.all { fits(it, size) } } ?: 12

@Composable
private fun inputLabelStyle(labels: List<String>, width: Dp) = with(LocalDensity.current) {
    val measurer = rememberTextMeasurer()
    val style = keyLabelStyle()
    val check = selectionCheckStyle()
    remember(labels, width, style, check, measurer, this) {
        // Reserve the check on every button, so switching never resizes the list.
        val column = (width.roundToPx() - 2 * pickerPadding.roundToPx() - buttonGap.roundToPx()) / 2
        val checkWidth = measurer.measure(SELECTION_CHECK, check).size.width
        val space = (column - 2 * buttonPadding.roundToPx() - checkWidth).coerceAtLeast(1)
        val size = inputLabelSize(labels) { label, sp ->
            !measurer.measure(
                label,
                style.copy(fontSize = sp.sp),
                maxLines = 1,
                constraints = Constraints(maxWidth = space),
            ).hasVisualOverflow
        }
        style.copy(fontSize = size.sp)
    }
}

// Start one check after the cached buttons are on screen, never on recomposition.
@Composable
internal fun RefreshOnOpen(refresh: () -> Unit) {
    LaunchedEffect(Unit) {
        withFrameNanos { }
        refresh()
    }
}

// Keep SmartCast beside its optional Chromecast wallpaper shortcut. Pair the remaining
// inputs in order and put the one possible spare button at the end.
internal fun <T> inputRows(options: List<T>, port: (T) -> String): List<List<T>> {
    val rows = mutableListOf<List<T>>()
    var single = emptyList<T>()
    var position = 0
    for (buttons in options.groupBy(port).values.flatMap { it.chunked(2) }) {
        if (buttons.size == 2) rows.add(buttons)
        else if (single.isEmpty()) {
            position = rows.size
            single = buttons
        } else {
            rows.add(position, single + buttons)
            single = emptyList()
        }
    }
    if (single.isNotEmpty()) rows.add(single)
    return rows
}

@Composable
internal fun <T> HandsetPicker(
    title: String,
    options: List<T>?,
    current: T?,
    width: Dp,
    overPad: Boolean,
    dismiss: () -> Unit,
    choose: (T) -> Unit,
    refresh: () -> Unit,
    group: ((T) -> String)? = null,
    disabledReason: (T) -> String? = { null },
    label: @Composable (T) -> String = { it.toString() },
) {
    val gap = with(LocalDensity.current) { 6.dp.roundToPx() }
    val position =
        remember(overPad, gap) {
            object : PopupPositionProvider {
                override fun calculatePosition(
                    anchorBounds: IntRect,
                    windowSize: IntSize,
                    layoutDirection: LayoutDirection,
                    popupContentSize: IntSize,
                ): IntOffset {
                    val y = if (overPad) anchorBounds.top else anchorBounds.bottom + gap
                    return IntOffset(
                        anchorBounds.left.coerceIn(
                            0,
                            (windowSize.width - popupContentSize.width).coerceAtLeast(0),
                        ),
                        y.coerceIn(
                            0,
                            (windowSize.height - popupContentSize.height).coerceAtLeast(0),
                        ),
                    )
                }
            }
        }
    Popup(position, dismiss, PopupProperties(focusable = true)) {
        RefreshOnOpen(refresh)
        Column(
            Modifier.width(width)
                .then(if (overPad) Modifier.heightIn(max = 320.dp) else Modifier)
                .shadow(8.dp, keyShape)
                .clip(keyShape)
                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                .border(3.dp, MaterialTheme.colorScheme.outlineVariant, keyShape)
                .semantics { paneTitle = title }
                .verticalScroll(rememberScrollState())
                .padding(pickerPadding),
            verticalArrangement = Arrangement.spacedBy(buttonGap),
        ) {
            if (options.isNullOrEmpty())
                KeyLabel(
                    stringResource(
                        if (options == null) R.string.label_reading_settings
                        else R.string.label_no_options_available
                    )
                )
            val columns = if (width < 296.dp || LocalDensity.current.fontScale > 1.25f) 1 else 2
            val rows =
                if (group == null) options.orEmpty().chunked(columns)
                else inputRows(options.orEmpty(), group)
            val labels = options.orEmpty().associateWith { label(it) }
            val style = if (group == null) keyLabelStyle() else inputLabelStyle(labels.values.toList(), width)
            for (pair in rows) Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(buttonGap),
            ) {
                for (option in pair) key(option) {
                    val active = option == current
                    val reason = disabledReason(option)
                    val optionLabel = labels.getValue(option)
                    ConsoleButton(
                        {
                            dismiss()
                            choose(option)
                        },
                        Modifier.weight(1f).heightIn(min = 48.dp).semantics { selected = active },
                        enabled = reason == null,
                        fill = if (active) litFill else keyFill,
                    ) {
                        Row(
                            Modifier.padding(buttonPadding),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (active) SelectionCheck()
                            Text(
                                if (reason == null) optionLabel else "$optionLabel\n$reason",
                                Modifier.weight(1f),
                                color = if (active) litInk else keyInk,
                                style = style,
                            )
                        }
                    }
                }
                if (group != null && pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}
