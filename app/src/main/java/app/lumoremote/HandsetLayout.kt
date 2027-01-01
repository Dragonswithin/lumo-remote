/**
 * Sizes the handset from the safe window before scrolling removes its height constraint. Pure UI
 * arithmetic with no I/O or saved state. Short windows keep full touch targets and can scroll.
 */
package app.lumoremote

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Budget 48 dp per control. With the guide next to Settings, the selector can use two lines.
internal fun fitsHeaderArrows(width: Dp, fontScale: Float, guide: Boolean): Boolean =
    if (guide) width >= 240.dp + 80.dp * fontScale
    else width >= 192.dp + 116.dp * fontScale

internal class HandsetLayout(
    width: Dp,
    height: Dp,
    density: Density,
    tv: Boolean,
    val channels: Boolean,
) {
    val horizontalPadding = 10.dp
    val columnGap = if (width < 600.dp) 8.dp else 16.dp
    private val columns = width - horizontalPadding * 4 - columnGap

    // Leave space for the input and four transport keys. Give the wheel a wider column on
    // small phones where an equal split would stack the side buttons below the disc.
    private val minimumNavigationWidth = 272.dp
    val split = tv && columns >= 224.dp + minimumNavigationWidth
    val navigationWidth = maxOf(minimumNavigationWidth, columns / 2)
    private val compact = split && height < 400.dp
    val margin =
        when {
            split && height < 320.dp -> 2.dp
            compact -> 4.dp
            else -> 6.dp
        }
    val inset = if (compact) 4.dp else 8.dp
    val gap = if (compact) 4.dp else 6.dp

    // Reserve the header, menu and optional channel row. Compose rounds every padding,
    // gap and key independently. Rounding the sum instead can leave a few pixels of scroll.
    val padHeight: Dp? =
        if (!split) null
        else
            with(density) {
                val rows = if (channels) 3 else 2
                val edges = 2 * (margin.roundToPx() + inset.roundToPx())
                val fixed = rows * (48.dp.roundToPx() + gap.roundToPx())
                (height.roundToPx() - edges - fixed).coerceAtLeast(0).toDp()
            }
}
