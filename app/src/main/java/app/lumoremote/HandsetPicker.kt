/**
 * Presents an adaptive input or preset picker anchored to the handset on the UI thread. The caller
 * owns dismissal and sends the selected value. No I/O, storage or device errors occur here.
 */
package app.lumoremote

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

// Start one check after the cached buttons are on screen, never on recomposition.
@Composable
internal fun RefreshOnOpen(refresh: () -> Unit) {
    LaunchedEffect(Unit) {
        withFrameNanos { }
        refresh()
    }
}

// A port with two UHD choices keeps its row. Single choices can share a row even
// across such a pair. Put the one possible spare button at the end.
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
    guidance: String? = null,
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
                .background(Color(0xFF14251D))
                .border(3.dp, Color(0xFF1C221E), keyShape)
                .semantics { paneTitle = title }
                .verticalScroll(rememberScrollState())
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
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
            for (pair in rows) Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (option in pair) key(option) {
                    val active = option == current
                    ConsoleButton(
                        {
                            dismiss()
                            choose(option)
                        },
                        Modifier.weight(1f).heightIn(min = 48.dp).semantics { selected = active },
                        fill = if (active) litFill else keyFill,
                    ) {
                        Row(
                            Modifier.padding(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (active) SelectionCheck()
                            KeyLabel(
                                label(option),
                                Modifier.weight(1f),
                                if (active) litInk else keyInk,
                            )
                        }
                    }
                }
                if (group != null && pair.size == 1) Spacer(Modifier.weight(1f))
            }
            if (guidance != null) SettingsNote(guidance)
        }
    }
}
