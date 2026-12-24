/**
 * Draws the remote's lake and sky, including the small preview in Appearance. The scene normally
 * rests on the bottom edge. Above a remote at the bottom of the screen, it is lifted to rest on the
 * remote instead. All geometry and gradient brushes are cached on the UI thread by size, palette and
 * ground level. No clock, bitmap, external assets, I/O or persistent state. Plain backgrounds and
 * empty bounds skip the drawing.
 */
package app.lumoremote

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp

private data class Sky(
    val high: Color,
    val low: Color,
    val glow: Color,
    val light: Color,
    val ridge: Color,
    val shore: Color,
    val forest: Color,
)

private fun HandsetTheme.sky(): Sky? = when (this) {
    HandsetTheme.LUMO_TV -> Sky(
        high = Color(0xFF3A4265), low = Color(0xFFD38088),
        glow = Color(0xFFFFAD64), light = Color(0xFFFFF3BE), ridge = Color(0xFF674766),
        shore = Color(0xFF273555), forest = Color(0xFF081C30),
    )
    HandsetTheme.AURORA -> Sky(
        high = Color(0xFF163757), low = Color(0xFF187577),
        glow = Color(0xFF35CBB3), light = Color(0xFF9FFFD5), ridge = Color(0xFF226072),
        shore = Color(0xFF133850), forest = Color(0xFF041B29),
    )
    HandsetTheme.MOONRISE -> Sky(
        high = Color(0xFF423575), low = Color(0xFFA263AB),
        glow = Color(0xFFF396B6), light = Color(0xFFFFE9EA), ridge = Color(0xFF673E83),
        shore = Color(0xFF352A60), forest = Color(0xFF170F33),
    )
    HandsetTheme.DAYLIGHT -> Sky(
        high = Color(0xFF8DCFF3), low = Color(0xFFFFE8BA),
        glow = Color(0xFFFFBD50), light = Color(0xFFFFF6D6), ridge = Color(0xFF6098B8),
        shore = Color(0xFF316689), forest = Color(0xFF103853),
    )
    HandsetTheme.EVERGREEN -> null
}

/** [ground] is read while drawing, so the scene follows the remote without recomposing the page. */
@Composable
internal fun Modifier.remoteLandscape(appearance: RemoteAppearance, ground: () -> Float? = { null }): Modifier {
    if (!appearance.scenic) return this
    val theme = appearance.theme
    val base = MaterialTheme.colorScheme.surface
    val sky = remember(theme) { theme.sky() } ?: return this
    return drawWithCache {
        if (size.isEmpty()) return@drawWithCache onDrawBehind {}
        val lake = Lake(size, ground() ?: size.height, theme, sky, base)
        onDrawBehind { lake.draw(this) }
    }
}

// The horizon follows the ground. Scale elevations separately from the width so the sun
// stays round and the mountains fit both a tall phone and a wide split-screen window.
private class Lake(
    size: Size,
    private val ground: Float,
    private val theme: HandsetTheme,
    private val sky: Sky,
    base: Color,
) {
    private val width = size.width
    private val scale = minOf(width, size.height * 1.18f)
    private val horizon = ground - scale * .29f
    private val sun = Offset(width * .69f, horizon - scale * if (theme == HandsetTheme.MOONRISE) .21f else .154f)
    private val radius = scale * if (theme == HandsetTheme.MOONRISE) .078f else .094f
    private val skyBrush = Brush.verticalGradient(
        0f to base, .44f to sky.high, .84f to sky.low, 1f to sky.glow,
        startY = horizon - scale, endY = horizon,
    )
    private val halo = Brush.radialGradient(
        0f to sky.light, .28f to sky.glow, 1f to sky.glow.copy(alpha = 0f),
        center = sun, radius = scale * .52f,
    )
    private val water = Brush.verticalGradient(
        0f to sky.glow, .24f to sky.low, .72f to sky.shore, 1f to sky.forest,
        startY = horizon, endY = ground,
    )
    private val reflection = Brush.horizontalGradient(
        0f to sky.shore, .49f to sky.shore.copy(alpha = .55f), .69f to sky.glow.copy(alpha = .08f),
        1f to sky.shore.copy(alpha = .85f),
    )
    private val moon = Path().apply {
        if (theme != HandsetTheme.MOONRISE) return@apply
        moveTo(sun.x + radius * .20f, sun.y - radius)
        cubicTo(
            sun.x - radius * 1.5f, sun.y - radius * .7f,
            sun.x - radius * .66f, sun.y + radius * 1.8f,
            sun.x + radius, sun.y + radius * .45f,
        )
        cubicTo(
            sun.x + radius * .12f, sun.y + radius * .73f,
            sun.x - radius * .42f, sun.y - radius * .44f,
            sun.x + radius * .20f, sun.y - radius,
        )
        close()
    }

    private fun landscape(vararg points: Float) = Path().apply {
        moveTo(0f, ground)
        for (i in points.indices step 2) lineTo(width * points[i], horizon - scale * points[i + 1])
        lineTo(width, ground)
        close()
    }

    private val distant = landscape(
        0f, .17f, .32f, .09f, .43f, .18f, .48f, .15f, .53f, .20f, .63f, .096f, .68f, .075f,
        .74f, .096f, .76f, .087f, .82f, .15f, .88f, .117f, 1f, .19f,
    )
    private val ridge = landscape(
        0f, .225f, .11f, .155f, .235f, .29f, .33f, .18f, .38f, .165f, .48f, .086f,
        .61f, .038f, .73f, .065f, .817f, .116f, .913f, .235f, 1f, .184f,
    )
    private val facets = Path().apply {
        moveTo(width * .235f, horizon - scale * .29f)
        for ((x, y) in listOf(.33f to .18f, .38f to .165f, .48f to .086f, .36f to .143f,
            .29f to .161f, .25f to .235f, .25f to .199f)) {
            lineTo(width * x, horizon - scale * y)
        }
        close()
        moveTo(width * .913f, horizon - scale * .235f)
        lineTo(width * .817f, horizon - scale * .116f)
        lineTo(width * .73f, horizon - scale * .065f)
        lineTo(width * .856f, horizon - scale * .105f)
        close()
    }
    private val near = landscape(
        0f, .24f, .12f, .182f, .21f, .16f, .34f, .085f, .52f, .039f, .6f, .015f,
        .74f, .042f, .87f, .093f, 1f, .196f,
    )
    private val bank = landscape(
        0f, .165f, .17f, .073f, .27f, .05f, .47f, -.006f, .36f, -.024f,
        .13f, -.038f, .49f, -.23f, .78f, -.1f, 1f, -.035f,
    )
    private val foreground = landscape(
        0f, .035f, .14f, -.022f, .32f, -.078f, .49f, -.181f, .56f, -.21f, .785f, -.101f,
        .925f, -.068f, .775f, -.033f, .89f, .013f, 1f, .077f,
    )

    private val trees = Path().apply {
        fun pine(x: Float, base: Float, tall: Float) {
            val center = width * x
            val top = horizon - scale * (tall + base)
            val h = scale * tall
            // Wind each silhouette the same way so overlapping branches stay solid.
            moveTo(center, top)
            for (i in 1..12) {
                val tier = minOf(i, 13 - i)
                val branch = h * (.032f + .022f * tier)
                val y = top + h * (.105f + .134f * tier)
                if (i <= 6) {
                    lineTo(center - branch, y)
                    lineTo(center - branch * .47f, y - h * .035f)
                } else {
                    lineTo(center + branch * .47f, y - h * .035f)
                    lineTo(center + branch, y)
                }
                if (i == 6) {
                    lineTo(center - h * .018f, top + h * .88f)
                    lineTo(center - h * .018f, top + h * 1.08f)
                    lineTo(center + h * .018f, top + h * 1.08f)
                    lineTo(center + h * .018f, top + h * .88f)
                }
            }
            close()
        }
        pine(.012f, .02f, .245f)
        pine(.054f, .01f, .13f)
        pine(.089f, -.009f, .194f)
        pine(.137f, -.025f, .106f)
        pine(.184f, -.038f, .142f)
        pine(.216f, -.048f, .076f)
        pine(.249f, -.059f, .051f)
        pine(.864f, -.004f, .073f)
        pine(.909f, .013f, .116f)
        pine(.946f, .032f, .091f)
        pine(.983f, .052f, .184f)
    }

    private val lights = Path().apply {
        for (i in 0..15) {
            val y = horizon + scale * (.005f + .004f * i + .00036f * i * i)
            val x = sun.x + scale * ((i * 17 % 11 - 5) * .006f)
            val half = scale * (.095f - .0046f * i)
            moveTo(x - half, y)
            lineTo(x + half, y - .002f * scale)
            lineTo(x + half * .55f, y + .003f * scale)
            close()
        }
    }
    private val shimmer = Brush.verticalGradient(
        listOf(sky.light, sky.light.copy(alpha = 0f)),
        startY = horizon, endY = ground - scale * .08f,
    )

    fun draw(canvas: DrawScope) = with(canvas) {
        drawRect(skyBrush)
        drawRect(halo)
        for ((path, brush) in ribbons) drawPath(path, brush)
        if (theme != HandsetTheme.DAYLIGHT) {
            val night = theme == HandsetTheme.MOONRISE || theme == HandsetTheme.AURORA
            for (i in 0 until if (night) 72 else 25) {
                val x = width * ((i * 73 % 103) / 103f)
                val y = horizon - scale * (.19f + .64f * (i * 29 % 79) / 79f)
                drawCircle(sky.light, scale * (.0008f + .00035f * (i % 4)), Offset(x, y), .65f)
            }
        }
        when (theme) {
            HandsetTheme.MOONRISE -> drawPath(moon, sky.light)
            HandsetTheme.AURORA -> Unit
            else -> drawCircle(sky.light, radius, sun)
        }
        drawPath(distant, lerp(sky.ridge, sky.glow, .45f))
        drawPath(ridge, sky.ridge)
        drawPath(facets, lerp(sky.ridge, sky.glow, .52f))
        drawPath(near, sky.shore)
        val lake = Offset(0f, horizon)
        val waterSize = Size(width, ground - horizon)
        drawRect(water, lake, waterSize)
        drawRect(reflection, lake, waterSize)
        drawPath(lights, shimmer)
        drawPath(bank, sky.shore)
        drawPath(foreground, sky.forest)
        drawPath(trees, sky.forest)
        // Lifted ground continues around the remote to the window's edges. Overlap the scene by a
        // pixel, because its last row is blended when the ground falls between two pixels.
        if (ground < size.height) drawRect(sky.forest, Offset(0f, ground - 1f), Size(width, size.height - ground + 1f))
    }

    // Sweep two curtains across the open strip of sky between the keypad and the peaks.
    private val ribbons = if (theme != HandsetTheme.AURORA) emptyList() else
        listOf(Color(0xFFBE9AFF), Color(0xFF71FFD2)).mapIndexed { index, color ->
            val drop = scale * index * .065f
            val path = Path().apply {
                moveTo(0f, horizon - scale * .34f + drop)
                cubicTo(
                    width * .20f, horizon - scale * .52f + drop,
                    width * .34f, horizon - scale * .29f + drop,
                    width * .55f, horizon - scale * .32f + drop,
                )
                cubicTo(
                    width * .76f, horizon - scale * .35f + drop,
                    width * .69f, horizon - scale * .48f + drop,
                    width, horizon - scale * .395f + drop,
                )
                lineTo(width, horizon - scale)
                lineTo(0f, horizon - scale)
                close()
            }
            val brush = Brush.verticalGradient(
                listOf(color.copy(alpha = 0f), color.copy(alpha = .8f)),
                startY = horizon - scale * .55f + drop, endY = horizon - scale * .32f + drop,
            )
            path to brush
        }
}
