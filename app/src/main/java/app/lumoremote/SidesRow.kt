/**
 * Swaps the two ends of a remote's rows for Flip controls. MainActivity provides the saved choice
 * and the rows only read it during composition on the UI thread. Rows whose order has a meaning,
 * such as volume down to up or rewind to fast forward, use a plain Row. No I/O or saved state.
 */
package app.lumoremote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

internal val LocalControlsFlipped = staticCompositionLocalOf { false }

/**
 * A Row that runs the other way while controls are flipped. Only the row itself is mirrored: its
 * children keep the surrounding direction, so text, icons and paddings inside them stay as they were.
 */
@Composable
internal fun SidesRow(
    modifier: Modifier = Modifier,
    horizontalArrangement: Arrangement.Horizontal = Arrangement.Start,
    verticalAlignment: Alignment.Vertical = Alignment.Top,
    content: @Composable RowScope.() -> Unit,
) {
    val direction = LocalLayoutDirection.current
    CompositionLocalProvider(LocalLayoutDirection provides direction.flipped(LocalControlsFlipped.current)) {
        Row(modifier, horizontalArrangement, verticalAlignment) {
            CompositionLocalProvider(LocalLayoutDirection provides direction) { content() }
        }
    }
}

internal fun LayoutDirection.flipped(flip: Boolean): LayoutDirection =
    when {
        !flip -> this
        this == LayoutDirection.Ltr -> LayoutDirection.Rtl
        else -> LayoutDirection.Ltr
    }
