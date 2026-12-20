/**
 * Maps the phone's appearance to Material surfaces, handset keys and indicators. Pure in-memory
 * calculations. Compose remembers the scheme on the UI thread until the choice changes.
 * No I/O or persistence. Every theme has a readable dark variant for True black.
 */
package app.lumoremote

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

private data class Palette(
    val base: Color,
    val panel: Color,
    val key: Color,
    val edge: Color,
    val text: Color,
    val muted: Color,
    val accent: Color,
    val selected: Color,
    val ok: Color,
    val onOk: Color,
    val power: Color? = null,
)

// Lumo TV's navy tiles, warm paper, amber sun and mint connection light.
private val firstLight = Palette(
    base = Color(0xFF071929), panel = Color(0xFF0C2233), key = Color(0xFF172F43),
    edge = Color(0xFF7397AE), text = Color(0xFFF8F7F2), muted = Color(0xFFC2D4E2),
    accent = Color(0xFFFFC276), selected = Color(0xFF223F58),
    ok = Color(0xFFFFF8EB), onOk = Color(0xFF0C2233), power = Color(0xFF85E7C4),
)

private val aurora = Palette(
    base = Color(0xFF051B23), panel = Color(0xFF0A2832), key = Color(0xFF133D47),
    edge = Color(0xFF75ABA9), text = Color(0xFFEAFBFF), muted = Color(0xFFB0D1D6),
    accent = Color(0xFFD2C2FF), selected = Color(0xFF35335B),
    ok = Color(0xFF65F2C1), onOk = Color(0xFF072F2A),
)

private val moonrise = Palette(
    base = Color(0xFF160F2D), panel = Color(0xFF231B40), key = Color(0xFF3B2D56),
    edge = Color(0xFFAC93C8), text = Color(0xFFFFF6FF), muted = Color(0xFFD6C3E9),
    accent = Color(0xFFFFB5CE), selected = Color(0xFF592F4C),
    ok = Color(0xFFCFBEFF), onOk = Color(0xFF26173B),
)

private val daylight = Palette(
    base = Color(0xFFFFF9EE), panel = Color(0xFFF5EFE3), key = Color(0xFFFFFCF6),
    edge = Color(0xFF61788B), text = Color(0xFF0C2233), muted = Color(0xFF405367),
    accent = Color(0xFF075983), selected = Color(0xFFC2E7FA),
    ok = Color(0xFFFFB249), onOk = Color(0xFF352008),
)

private val evergreen = Palette(
    base = Color(0xFF101413), panel = Color(0xFF1B221E), key = Color(0xFF424A45),
    edge = Color(0xFF94A398), text = Color(0xFFFAFBF3), muted = Color(0xFFBFCFC4),
    accent = Color(0xFFB1E7BE), selected = Color(0xFF284535),
    ok = Color(0xFFFFB366), onOk = Color(0xFF392616),
)

internal fun RemoteAppearance.colors(): ColorScheme {
    val palette = when (theme) {
        HandsetTheme.LUMO_TV -> firstLight
        HandsetTheme.AURORA -> aurora
        HandsetTheme.MOONRISE -> moonrise
        HandsetTheme.DAYLIGHT -> if (trueBlack) daylight.copy(
            text = Color(0xFFFFF8EB), muted = Color(0xFFC2D4E2), accent = Color(0xFF8DD3FF),
            selected = Color(0xFF153E55), edge = Color(0xFF7E9EB4),
        ) else daylight
        HandsetTheme.EVERGREEN -> evergreen
    }
    fun surface(color: Color) = if (trueBlack) Color.Black else color
    val base = surface(palette.base)
    val panel = surface(palette.panel)
    val key = surface(palette.key)
    val control = surface(lerp(palette.panel, palette.key, .45f))
    val scheme = if (light) lightColorScheme() else darkColorScheme()
    return scheme.copy(
        primary = palette.accent,
        onPrimary = if (light) Color.White else Color(0xFF071929),
        primaryContainer = palette.selected,
        onPrimaryContainer = palette.accent,
        secondary = palette.power ?: palette.accent,
        onSecondary = base,
        secondaryContainer = surface(lerp(palette.key, palette.selected, .5f)),
        onSecondaryContainer = palette.text,
        tertiary = palette.ok,
        onTertiary = palette.onOk,
        background = base,
        onBackground = palette.text,
        surface = base,
        onSurface = palette.text,
        surfaceVariant = control,
        onSurfaceVariant = palette.muted,
        surfaceTint = palette.accent,
        outline = palette.edge,
        outlineVariant = lerp(palette.edge, base, .53f),
        surfaceContainerLowest = surface(lerp(palette.base, palette.selected, .25f)),
        surfaceContainerLow = panel,
        surfaceContainer = control,
        surfaceContainerHigh = surface(lerp(palette.panel, palette.key, .72f)),
        surfaceContainerHighest = key,
        surfaceDim = base,
        surfaceBright = key,
    )
}

internal val panelFill: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainerLow
internal val controlFill: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainer
internal val keyInk: Color @Composable get() = MaterialTheme.colorScheme.onSurface
internal val keyFill: Color @Composable get() = MaterialTheme.colorScheme.surfaceContainerHighest
internal val litInk: Color @Composable get() = MaterialTheme.colorScheme.primary
internal val litFill: Color @Composable get() = MaterialTheme.colorScheme.primaryContainer

// Keep off and unconfirmed controls recognizable even when the theme uses dark lettering.
internal val offFill = Color(0xFFB32636)
internal val warningFill = Color(0xFF965000)
