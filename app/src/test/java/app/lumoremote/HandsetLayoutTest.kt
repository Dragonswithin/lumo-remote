/**
 * Checks the handset's width breakpoints and pixel budget on the JVM. Synthetic window sizes
 * require no display or saved data. Tests run synchronously and JUnit reports failures.
 */
package app.lumoremote

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class HandsetLayoutTest {
    @Test
    fun portraitAndOtherRemotesKeepTheirNormalSpacing() {
        val density = Density(2f)
        for (layout in
            listOf(
                HandsetLayout(360.dp, 780.dp, density, tv = true, channels = true),
                HandsetLayout(780.dp, 360.dp, density, tv = false, channels = false),
            )) {
            assertFalse(layout.split)
            assertNull(layout.padHeight)
            assertEquals(6.dp, layout.margin)
            assertEquals(8.dp, layout.inset)
            assertEquals(6.dp, layout.gap)
        }
    }

    @Test
    fun splitOnlyWhenBothColumnsFit() {
        fun handset(width: Int) =
            HandsetLayout(width.dp, 320.dp, Density(2f), tv = true, channels = false)
        assertFalse(handset(543).split)
        for (width in 544..940) {
            val layout = handset(width)
            assertTrue(layout.split)
            val usable = width.dp - layout.horizontalPadding * 4 - layout.columnGap
            assertTrue(layout.navigationWidth >= 272.dp)
            assertTrue(usable - layout.navigationWidth >= 224.dp)
            if (width >= 600) assertEquals(usable / 2, layout.navigationWidth)
        }
    }

    @Test
    fun roundedGapsAndRowsLeaveExactlyTheAvailablePixelsForThePad() {
        for (dpi in listOf(240, 300, 320, 375, 400, 420, 440, 480, 560)) {
            with(Density(dpi / 160f)) {
                for (height in listOf(318, 320, 347, 360, 392, 400, 480)) {
                    val screen = height.dp.roundToPx()
                    val remote =
                        HandsetLayout(780.dp, screen.toDp(), this, tv = true, channels = false)
                    val tuner =
                        HandsetLayout(780.dp, screen.toDp(), this, tv = true, channels = true)
                    val pad = requireNotNull(remote.padHeight).roundToPx()
                    val key = 48.dp.roundToPx()
                    val gap = remote.gap.roundToPx()
                    val padding = (remote.margin.roundToPx() + remote.inset.roundToPx()) * 2
                    assertEquals(screen, padding + 3 * key + 2 * gap + pad)
                    assertEquals(pad - key - gap, requireNotNull(tuner.padHeight).roundToPx())
                }
                val typing = HandsetLayout(780.dp, 80.dp, this, tv = true, channels = true)
                assertEquals(0.dp, typing.padHeight)
            }
        }
    }
}
