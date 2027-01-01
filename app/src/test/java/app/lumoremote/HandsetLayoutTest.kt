/**
 * Checks handset breakpoints and the pixel budget for navigation and playback on the JVM.
 * Synthetic windows require no display or saved data. JUnit reports failures synchronously.
 */
package app.lumoremote

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class HandsetLayoutTest {
    @Test
    fun volumeMeterShowsTheSelectedOutput() {
        assertEquals(R.drawable.remote_screen, VolumeOutput.TV.meterIcon)
        assertEquals(R.drawable.remote_soundbar, VolumeOutput.SOUNDBAR.meterIcon)
        assertEquals(R.drawable.remote_link, VolumeOutput.BOTH.meterIcon)
    }

    @Test
    fun inputLabelsChooseOneSizeThatFitsEvenTheLongestSelectedButton() {
        val names = listOf("HDMI-2", "Long input label", "SMARTCAST", "CHROMECAST")
        fun size(labels: List<String>, width: Int) = inputLabelSize(labels) { text, sp -> text.length * sp <= width }
        val longest = names.maxOf { it.length }
        assertEquals(14, size(names, longest * 14))
        assertEquals(13, size(names, longest * 14 - 1))
        assertEquals(13, size(names.reversed(), longest * 13))
        assertEquals(12, size(names, longest * 13 - 1))
        assertEquals(12, size(names + "A very long custom device name", 200))
    }

    @Test
    fun inputRowsKeepTheWallpaperBesideSmartCast() {
        val buttons = listOf("1", "2", "3", "cast home", "4", "5", "component", "cast wallpaper")
        val rows = inputRows(buttons) { it.substringBefore(" ") }
        assertEquals(
            listOf(
                listOf("1", "2"),
                listOf("3", "4"),
                listOf("cast home", "cast wallpaper"),
                listOf("5", "component"),
            ),
            rows,
        )
        for (size in buttons.indices) {
            val subset = buttons.take(size)
            val packed = inputRows(subset) { it.substringBefore(" ") }
            assertEquals(subset.sorted(), packed.flatten().sorted())
            assertEquals((size + 1) / 2, packed.size)
            assertTrue(packed.dropLast(1).all { it.size == 2 })
        }
        assertEquals(listOf(listOf("a", "b"), listOf("c", "d")), inputRows(listOf("a", "b", "c", "d")) { it })
    }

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
    fun playbackReservesTitleSpaceAndStacksForNarrowColumnsOrLargeText() {
        assertNull(PlaybackLayout.statusWidth(279.dp, 1f))
        assertEquals(136.dp, PlaybackLayout.statusWidth(280.dp, 1f))
        assertEquals(168.dp, PlaybackLayout.statusWidth(344.dp, 1f))
        assertNull(PlaybackLayout.statusWidth(344.dp, 1.3f))
        assertEquals(204.dp, PlaybackLayout.statusWidth(416.dp, 1.5f))
    }

    @Test
    fun remoteHeaderFitsTheGuideBesideSettingsBeforeOfferingArrows() {
        assertTrue(fitsHeaderArrows(344.dp, 1f, guide = true))
        assertTrue(fitsHeaderArrows(320.dp, 1f, guide = true))
        assertFalse(fitsHeaderArrows(319.dp, 1f, guide = true))
        assertFalse(fitsHeaderArrows(344.dp, 1.5f, guide = true))
        assertTrue(fitsHeaderArrows(308.dp, 1f, guide = false))
        assertFalse(fitsHeaderArrows(307.dp, 1f, guide = false))
    }

    @Test
    fun portraitFitsThreeAppRowsChannelsAndAnEpisodeWithSeeking() {
        for (dpi in listOf(320, 420, 440, 450, 480, 560)) {
            with(Density(dpi / 160f)) {
                val width = 384.dp
                val height = 800.dp
                val layout = HandsetLayout(width, height, this, tv = true, channels = true)
                val contentWidth = width - layout.horizontalPadding * 4
                assertNotNull(PlaybackLayout.statusWidth(contentWidth, fontScale))
                val edges = 2 * (layout.margin.roundToPx() + layout.inset.roundToPx())
                // Header, input, three pin rows, menu, channels and transport.
                val keys = 8 * 48.dp.roundToPx()
                val pad = NavigationPadLayout(contentWidth, layout.padHeight, this)
                assertFalse(pad.narrow)
                assertFalse(pad.separateAux)
                assertEquals(36.dp, pad.inset)
                val wheel = pad.rowHeight.roundToPx()
                val keyboard = 56.dp.roundToPx() + 2 * 1.dp.roundToPx()
                val gaps = 12 * layout.gap.roundToPx()
                val timeline =
                    PlaybackLayout.titleHeight.roundToPx() + PlaybackLayout.detailHeight.roundToPx() +
                        PlaybackLayout.seekHeight.roundToPx()
                val used = edges + keys + wheel + keyboard + gaps + timeline
                assertTrue("Overflow at $dpi dpi by ${used - height.roundToPx()} px", used <= height.roundToPx())
            }
        }
    }

    @Test
    fun meterSpaceEndsAtTheDiscAndSmallWindowsKeepTheAuxiliaryKeys() {
        for (dpi in listOf(240, 320, 375, 420, 450, 480)) {
            with(Density(dpi / 160f)) {
                val side = 48.dp.roundToPx()
                for (width in 256..376) {
                    val pad = NavigationPadLayout(width.dp, 210.dp, this)
                    if (pad.narrow) {
                        assertTrue(pad.separateAux)
                        continue
                    }
                    val gap = (width.dp.roundToPx() - 2 * side - pad.diameter.roundToPx()) / 2
                    assertTrue(pad.inset.roundToPx() <= gap + 1)
                    assertTrue(pad.inset >= 12.dp)
                    val auxiliary = if (pad.headerAux) side else 0
                    assertTrue(pad.rowHeight.roundToPx() + auxiliary <= 210.dp.roundToPx())
                }
                assertTrue(NavigationPadLayout(256.dp, null, this).narrow)
                assertTrue(NavigationPadLayout(290.dp, 210.dp, this).headerAux)
                val noAux = NavigationPadLayout(290.dp, 210.dp, this, hasAux = false)
                assertFalse(noAux.headerAux)
                assertTrue(noAux.diameter >= NavigationPadLayout(290.dp, 210.dp, this).diameter)
                assertTrue(noAux.rowHeight <= 210.dp)
                assertFalse(NavigationPadLayout(344.dp, 210.dp, this).headerAux)
            }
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
    fun samsungKeepsFiveTransportKeysAndThreeFullHeightDirectionsInLandscape() {
        for (dpi in listOf(240, 300, 320, 375, 400, 420, 440, 480, 560)) {
            with(Density(dpi / 160f)) {
                val key = 48.dp.roundToPx()
                for (height in listOf(296.dp, 320.dp, 360.dp, 412.dp)) {
                    for (width in listOf(384.dp, 544.dp, 560.dp, 680.dp, 840.dp)) {
                        val layout = HandsetLayout(width, height, this, tv = true, channels = true)
                        val content = width.roundToPx() - layout.horizontalPadding.roundToPx() * 4
                        val controls = SamsungPadLayout(content.toDp(), layout, this)
                        val left = content - layout.columnGap.roundToPx() - layout.navigationWidth.roundToPx()
                        assertEquals(layout.split && left >= 5 * key, controls.split)
                        assertEquals(controls.split && height == 296.dp, controls.channelsUnderSource)
                        if (!controls.split) continue
                        val rim = 3.dp.roundToPx() * 2
                        assertTrue(controls.pad.diameter.roundToPx() >= 3 * key + rim)
                        assertFalse(controls.pad.narrow)
                        val edges = (layout.margin.roundToPx() + layout.inset.roundToPx()) * 2
                        val rows = if (controls.channelsUnderSource) 2 else 3
                        val fixed = edges + key * rows + layout.gap.roundToPx() + controls.gap.roundToPx() * (rows - 1)
                        assertTrue(fixed + controls.pad.rowHeight.roundToPx() <= height.roundToPx())
                        if (controls.channelsUnderSource) {
                            val keyboard = 56.dp.roundToPx()
                            val leftHeight = 4 * key + 2 * 1.dp.roundToPx() + keyboard + layout.gap.roundToPx() * 6
                            assertTrue(edges + leftHeight <= height.roundToPx())
                        }
                    }
                }
            }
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
                    assertEquals(screen, padding + 2 * key + 2 * gap + pad)
                    assertEquals(pad - key - gap, requireNotNull(tuner.padHeight).roundToPx())
                }
                val typing = HandsetLayout(780.dp, 80.dp, this, tv = true, channels = true)
                assertEquals(0.dp, typing.padHeight)
            }
        }
    }
}
