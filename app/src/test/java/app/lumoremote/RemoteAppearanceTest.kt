/**
 * Exercises handset appearance, atomic persistence and color contrast on the JVM. Only in-memory
 * state is used. Failed saves must keep the previous choice and leave active device work alone.
 */
package app.lumoremote

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class RemoteAppearanceTest {
    private val file = MemoryFile()
    private var notifications = 0
    private fun open() = DeviceStore(file, { "fixture" }, { null }, {}, updated = { notifications++ })

    @Test
    fun freshAndOlderPhonesDefaultToTheLakeWithoutMigratingAnything() {
        val firstLight = RemoteAppearance(HandsetTheme.LUMO_TV, false)
        assertEquals(firstLight, RemoteAppearance())
        assertEquals(firstLight.theme, RemoteAppearance.DEFAULT_THEME)
        assertEquals(firstLight, publicDevices(open().snapshot()).appearance)
        val saved = """{"devices":[],"full_screen":false,"auto_dim_level":7}""".toByteArray()
        file.replace(saved)
        val roster = publicDevices(open().snapshot())
        assertEquals(firstLight, roster.appearance)
        assertFalse(roster.fullScreen)
        assertEquals(7, roster.autoDimLevel)
        assertArrayEquals(saved, file.read())
    }

    @Test
    fun unknownValuesFallBackIndependentlyWithoutParsingArbitraryColors() {
        for (invalid in listOf(null, 4, true, "", "DAYLIGHT", "#ffffff", json())) {
            val state = json("remote_theme" to invalid, "true_black" to true)
            val choice = publicDevices(state).appearance
            assertEquals(HandsetTheme.LUMO_TV, choice.theme)
            assertTrue(choice.trueBlack)
        }
        for (invalid in listOf(null, 1, "true", json())) {
            val state = json("remote_theme" to "classic", "true_black" to invalid)
            assertEquals(RemoteAppearance(HandsetTheme.EVERGREEN), publicDevices(state).appearance)
        }
    }

    @Test
    fun allCombinationsSurviveReopeningAndNeverInvalidateInFlightControls() {
        val store = open()
        val tv = store.update {
            remember(it, "tv", json("host" to "display", "auth" to "fixture", "pin" to "p"))
        }
        val bar = store.update { remember(it, "soundbar", json("host" to "audio", "pin" to "p")) }
        store.saveGroupVisible(true)
        for (id in listOf(tv, bar, "all")) {
            store.update { selectDevice(it, id) }
            val original = publicDevices(store.snapshot())
            val revision = store.revision
            val before = notifications
            for (theme in HandsetTheme.entries) for (black in listOf(false, true)) {
                val choice = RemoteAppearance(theme, black)
                val expected = original.copy(appearance = choice)
                assertEquals(expected, store.saveAppearance(choice))
                assertEquals(expected, publicDevices(open().snapshot()))
                assertEquals(before, notifications)
                assertEquals(revision, store.revision)
            }
        }
    }

    @Test
    fun writeFailureKeepsBothPreviousValues() {
        val store = open()
        val previous = store.saveAppearance(RemoteAppearance(HandsetTheme.AURORA, true))
        file.fail = true
        assertThrows(IOException::class.java) { store.saveAppearance(RemoteAppearance(HandsetTheme.DAYLIGHT)) }
        assertEquals(previous, publicDevices(store.snapshot()))
        assertEquals(previous, publicDevices(open().snapshot()))
    }

    @Test
    fun blackDisablesTheSceneAndUsesOpaqueZeroForAllIdleSurfaces() {
        for (theme in HandsetTheme.entries) {
            val choice = RemoteAppearance(theme, true)
            assertFalse(choice.scenic)
            assertFalse(choice.light)
            with(choice.colors()) {
                for (color in listOf(
                    background, surface, surfaceDim, surfaceBright, surfaceContainerLowest,
                    surfaceContainerLow, surfaceContainer, surfaceContainerHigh, surfaceContainerHighest,
                    surfaceVariant, secondaryContainer,
                )) assertEquals(theme.name, Color.Black, color)
            }
            val normal = choice.copy(trueBlack = false)
            assertEquals(theme != HandsetTheme.EVERGREEN, normal.scenic)
            assertEquals(theme == HandsetTheme.DAYLIGHT, normal.light)
            assertNotEquals(Color.Black, normal.colors().surface)
        }
    }

    @Test
    fun lumoTvUsesTheTvPaletteAndKeepsItsAmberAndIvoryDistinctFromEvergreen() {
        for (black in listOf(false, true)) {
            val tv = RemoteAppearance(HandsetTheme.LUMO_TV, black).colors()
            val green = RemoteAppearance(HandsetTheme.EVERGREEN, black).colors()
            if (!black) assertEquals(Color(0xFF172F43), tv.surfaceContainerHighest)
            assertEquals(Color(0xFFFFC276), tv.primary)
            assertEquals(Color(0xFFFFF8EB), tv.tertiary)
            assertEquals(Color(0xFF85E7C4), tv.secondary)
            assertNotEquals(tv.primary, green.primary)
            assertNotEquals(tv.tertiary, green.tertiary)
        }
    }

    @Test
    fun labelsSelectionsAndIndicatorsStayReadable() {
        for (theme in HandsetTheme.entries) for (black in listOf(false, true)) {
            val choice = RemoteAppearance(theme, black)
            fun check(ink: Color, fill: Color, minimum: Float = 4.5f) {
                val a = ink.luminance() + .05f
                val b = fill.luminance() + .05f
                val ratio = maxOf(a, b) / minOf(a, b)
                assertTrue("$choice $ink on $fill has contrast $ratio", ratio >= minimum)
            }
            with(choice.colors()) {
                for (fill in listOf(surface, surfaceContainerLow, surfaceContainer, surfaceContainerHighest)) {
                    check(onSurface, fill)
                    check(onSurfaceVariant, fill)
                    check(primary, fill)
                    check(outline, fill, 3f)
                }
                check(onPrimary, primary)
                check(primary, surfaceContainerLowest)
                check(secondary, surfaceContainerHighest)
                check(onSurface, primaryContainer)
                check(onPrimaryContainer, primaryContainer)
                check(onSecondaryContainer, secondaryContainer)
                check(onTertiary, tertiary)
                check(error, surfaceContainerLow)
                check(primary, outlineVariant, 3f)
                check(onSurfaceVariant, outlineVariant, 3f)
            }
        }
        checkStatusColors()
    }

    private fun checkStatusColors() {
        assertEquals(Color(0xFFB32636), offFill)
        for (fill in listOf(offFill, warningFill)) assertTrue(1.05f / (fill.luminance() + .05f) >= 4.5f)
    }
}
