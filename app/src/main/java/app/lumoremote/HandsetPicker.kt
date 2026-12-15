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

@Composable
internal fun <T> HandsetPicker(
    title: String,
    options: List<T>?,
    current: T?,
    width: Dp,
    overPad: Boolean,
    dismiss: () -> Unit,
    choose: (T) -> Unit,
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
        Column(
            Modifier.width(width)
                .heightIn(max = 320.dp)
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
                    when {
                        options != null -> stringResource(R.string.label_no_options_available)
                        overPad -> stringResource(R.string.label_reading_settings)
                        else -> stringResource(R.string.label_reading_inputs)
                    }
                )
            val columns = if (width < 296.dp || LocalDensity.current.fontScale > 1.25f) 1 else 2
            val groups =
                if (group == null) listOf(options.orEmpty())
                else options.orEmpty().groupBy(group).values
            for (pair in groups.flatMap { it.chunked(columns) }) Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (option in pair) {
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
            }
            if (guidance != null) SettingsNote(guidance)
        }
    }
}
