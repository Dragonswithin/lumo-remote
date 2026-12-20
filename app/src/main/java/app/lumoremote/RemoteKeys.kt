/**
 * Draws handset keys, glyphs, menus and dialog headers in Compose. Presses are forwarded on the UI
 * thread. The optional HDMI caption displays the model's current reading. Only a menu's open
 * state is held locally. No I/O or persistence occurs here.
 */
package app.lumoremote

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

internal val keyInk = Color(0xFFFAFBF3)
internal val keyFill = Color(0xFF424A45)
internal val offFill = Color(0xFFB32636)
internal val litInk = Color(0xFFB1E7BE)
internal val litFill = Color(0xFF284535)
internal val keyShape = RoundedCornerShape(12.dp)

/** Draw the focus ring inside the hit area so surrounding clips cannot cut it off. */
@Composable
internal fun Modifier.focusRing(): Modifier {
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged { focused = it.isFocused }
        .drawWithContent {
            drawContent()
            if (focused)
                drawRoundRect(
                    Color(0xFFFFD4A5),
                    cornerRadius = CornerRadius(10.dp.toPx()),
                    style = Stroke(5.dp.toPx()),
                )
        }
}

internal fun Modifier.keyFace(fill: Color = keyFill, shape: Shape = keyShape): Modifier =
    shadow(2.dp, shape)
        .clip(shape)
        .background(fill)
        .border(
            1.dp,
            Brush.verticalGradient(listOf(Color(0xFF9FAFA5), Color(0xFF94A398), Color(0xFF91A096))),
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
    hold: RemoteAction? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    Box(
        modifier
            .alpha(if (enabled) 1f else .35f)
            .keyFace(fill, shape)
            .focusRing()
            .keyPress(enabled, click, hold)
            .then(
                if (description == null) Modifier
                else Modifier.semantics { contentDescription = description }
            ),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

internal const val KEY_LABEL_SP = 14

@Composable
internal fun keyLabelStyle() =
    LocalTextStyle.current.copy(
        fontSize = KEY_LABEL_SP.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center,
    )

@Composable
internal fun KeyLabel(label: String, modifier: Modifier = Modifier, color: Color = keyInk) {
    Text(label, modifier, color = color, style = keyLabelStyle())
}

/** Share the keyboard field's single-line space across the four larger labels. */
@Composable
internal fun LargeKeyLabel(label: String, modifier: Modifier = Modifier) {
    val style = keyLabelStyle()
    // At large accessibility scales the regular label already fills the space. Let it grow freely.
    if (with(LocalDensity.current) { style.fontSize.toDp() >= 20.dp }) {
        KeyLabel(label, modifier)
        return
    }
    Text(
        label,
        modifier.heightIn(max = 24.dp),
        color = keyInk,
        autoSize = TextAutoSize.StepBased(style.fontSize, 20.sp, 1.sp),
        maxLines = 1,
        style = style.copy(lineHeight = 1.15.em),
    )
}

@Composable
internal fun RemoteKey(
    label: String,
    modifier: Modifier = Modifier,
    description: String = label,
    enabled: Boolean = true,
    hold: RemoteAction? = null,
    largeLabel: Boolean = false,
    click: () -> Unit,
) {
    ConsoleButton(
        click,
        modifier.heightIn(min = 48.dp),
        enabled,
        description.takeIf { it != label },
        hold = hold,
    ) {
        val semantics = if (description == label) Modifier else Modifier.clearAndSetSemantics {}
        val inset = semantics.padding(horizontal = 7.dp, vertical = 4.dp)
        if (largeLabel) LargeKeyLabel(label, inset)
        else KeyLabel(label, inset)
    }
}

@Composable
internal fun OkKey(
    modifier: Modifier,
    enabled: Boolean = true,
    shape: Shape = keyShape,
    click: () -> Unit,
) {
    ConsoleButton(
        click,
        modifier,
        enabled,
        stringResource(R.string.label_ok),
        shape,
        Color(0xFFFFB366),
    ) {
        KeyLabel(
            stringResource(R.string.printed_ok),
            Modifier.clearAndSetSemantics {},
            color = Color(0xFF392616),
        )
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
    diameter: Dp,
    modifier: Modifier = Modifier,
    fill: Color = keyFill,
    hold: RemoteAction? = null,
    checked: Boolean? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    // Keep the hit area independent of the two visually smaller auxiliary keys.
    val press =
        if (checked == null) Modifier.keyPress(enabled, click, hold)
        else Modifier.toggleable(checked, enabled = enabled, role = Role.Switch) { click() }
    Box(
        modifier.size(diameter.coerceAtLeast(48.dp))
            .focusRing()
            .then(press)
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
                modifier = Modifier.semantics { this.selected = option == selected },
                trailingIcon =
                    if (option == selected) {
                        { SelectionCheck() }
                    } else null,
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
internal fun HandsetDialogHeader(title: String, close: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title,
            Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
        )
        TextButton(onClick = close) { Text(stringResource(R.string.close)) }
    }
}

internal const val SELECTION_CHECK = "✓"

@Composable
internal fun selectionCheckStyle() = LocalTextStyle.current.copy(fontWeight = FontWeight.Bold)

@Composable
internal fun SelectionCheck() {
    Text(SELECTION_CHECK, Modifier.clearAndSetSemantics {}, style = selectionCheckStyle(), color = litInk)
}

@Composable
internal fun InputDisplay(
    value: String?,
    enabled: Boolean,
    hold: RemoteAction,
    signal: HdmiSignal? = null,
    click: () -> Unit,
) {
    val source = value ?: "—"
    BoxWithConstraints(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(keyShape)
            .background(Color(0xFF14251D))
            .border(1.dp, Color(0xFF879E90), keyShape)
            .focusRing()
            .keyPress(enabled, click, hold)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        val compact =
            LocalDensity.current.fontScale > 1.15f || maxWidth < 210.dp || source.length > 10
        val label =
            if (compact) stringResource(R.string.label_input)
            else stringResource(R.string.current_input)
        val caption =
            @Composable {
                Text(label, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = litInk)
            }
        val current =
            @Composable {
                Text(
                    source,
                    fontSize = 17.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = litInk,
                )
            }
        Column {
            if (compact) {
                caption()
                current()
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    caption()
                    current()
                }
            }
            if (signal != null) {
                val rate = signal.hz?.let { stringResource(R.string.signal_hz, it) }
                Text(
                    listOfNotNull(signal.resolution, rate, signal.range).joinToString(" · "),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = litInk,
                )
            }
        }
    }
}
