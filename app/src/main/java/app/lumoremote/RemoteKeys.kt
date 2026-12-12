/**
 * Draws the handset shell, raised keys, glyphs and menu anchors in Compose. Presses are forwarded
 * on the UI thread. Only a menu's open state is held locally. No I/O or persistence occurs here.
 */
package app.lumoremote

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val keyInk = Color(0xFFFAFBF3)
internal val keyFill = Color(0xFF424A45)
internal val litInk = Color(0xFFB1E7BE)
internal val litFill = Color(0xFF284535)
internal val keyShape = RoundedCornerShape(12.dp)

internal fun Modifier.keyFace(fill: Color = keyFill, shape: Shape = keyShape): Modifier =
    shadow(2.dp, shape)
        .clip(shape)
        .background(fill)
        .border(
            1.dp,
            Brush.verticalGradient(
                listOf(Color.White.copy(alpha = .16f), Color(0xFF313B34), Color(0xFF1C241F))
            ),
            shape,
        )

@Composable
internal fun ConsoleButton(
    click: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    description: String? = null,
    shape: Shape = keyShape,
    fill: Color = keyFill,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier
            .alpha(if (enabled) 1f else .35f)
            .keyFace(fill, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = click)
            .then(
                if (description == null) Modifier
                else Modifier.semantics { contentDescription = description }
            ),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

@Composable
internal fun KeyLabel(label: String, modifier: Modifier = Modifier, color: Color = keyInk) {
    Text(
        label,
        modifier,
        color = color,
        fontSize = 14.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun RemoteKey(
    label: String,
    modifier: Modifier = Modifier,
    description: String = label,
    enabled: Boolean = true,
    click: () -> Unit,
) {
    ConsoleButton(click, modifier.heightIn(min = 46.dp), enabled, description) {
        KeyLabel(label, Modifier.padding(horizontal = 7.dp, vertical = 4.dp))
    }
}

@Composable
internal fun RemoteIcon(
    @DrawableRes icon: Int,
    tint: Color = keyInk,
    size: Dp = 23.dp,
    rotate: Float = 0f,
) {
    Icon(painterResource(icon), null, Modifier.size(size).rotate(rotate), tint = tint)
}

@Composable
internal fun RoundKey(
    description: String,
    enabled: Boolean,
    click: () -> Unit,
    diameter: Dp = 50.dp,
    fill: Color = keyFill,
    content: @Composable BoxScope.() -> Unit,
) {
    // Keep the hit area independent of the two visually smaller auxiliary keys.
    Box(
        Modifier.size(diameter.coerceAtLeast(48.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = click)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(diameter).alpha(if (enabled) 1f else .35f).keyFace(fill, CircleShape),
            contentAlignment = Alignment.Center,
            content = content,
        )
    }
}

@Composable
internal fun <T> RemoteMenu(
    options: List<T>,
    selected: T?,
    choose: (T) -> Unit,
    label: (T) -> String = { it.toString() },
    anchor: @Composable (() -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        anchor { if (options.isNotEmpty()) open = true }
        DropdownMenu(open, { open = false }) {
            for (option in options) DropdownMenuItem(
                text = { Text(label(option), color = if (option == selected) litInk else keyInk) },
                onClick = {
                    open = false
                    choose(option)
                },
            )
        }
    }
}

@Composable
internal fun InputDisplay(value: String?, enabled: Boolean, click: () -> Unit) {
    Row(
        Modifier.widthIn(max = 250.dp)
            .alpha(if (enabled) 1f else .35f)
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(keyShape)
            .background(Color(0xFF14251D))
            .border(3.dp, Color(0xFF202A23), keyShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = click)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            "CURRENT INPUT:",
            fontSize = 10.sp,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 1.sp,
            fontWeight = FontWeight.SemiBold,
            color = litInk,
        )
        Text(
            value ?: "—",
            fontSize = 17.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            color = litInk,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
