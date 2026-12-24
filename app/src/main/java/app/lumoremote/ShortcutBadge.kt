/**
 * Draws the badge for each kind of shortcut and the list that explains them, on the UI thread. The
 * button or row announces its kind and owns the tap. No I/O, persistence or failure paths.
 */
package app.lumoremote

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp

internal val shortcutBadgeWidth = 24.dp
private val badgeShape = RoundedCornerShape(topStart = 2.dp, topEnd = 11.dp, bottomEnd = 2.dp, bottomStart = 9.dp)

@get:DrawableRes
private val ShortcutKind.symbol: Int
    get() =
        when (this) {
            ShortcutKind.INSTALLED -> R.drawable.shortcut_installed
            ShortcutKind.WEB_APP -> R.drawable.shortcut_web_app
            ShortcutKind.WEBSITE -> R.drawable.shortcut_website
            ShortcutKind.CAST -> R.drawable.shortcut_cast
            ShortcutKind.PHONE -> R.drawable.shortcut_phone
        }

@get:StringRes
internal val ShortcutKind.title: Int
    get() =
        when (this) {
            ShortcutKind.INSTALLED -> R.string.kind_installed
            ShortcutKind.WEB_APP -> R.string.kind_web_app
            ShortcutKind.WEBSITE -> R.string.kind_website
            ShortcutKind.CAST -> R.string.kind_cast
            ShortcutKind.PHONE -> R.string.kind_phone
        }

@get:StringRes
private val ShortcutKind.meaning: Int
    get() =
        when (this) {
            ShortcutKind.INSTALLED -> R.string.kind_installed_detail
            ShortcutKind.WEB_APP -> R.string.kind_web_app_detail
            ShortcutKind.WEBSITE -> R.string.kind_website_detail
            ShortcutKind.CAST -> R.string.kind_cast_detail
            ShortcutKind.PHONE -> R.string.kind_phone_detail
        }

@Composable
private fun Symbol(kind: ShortcutKind, box: DpSize, shape: Shape, icon: Dp, modifier: Modifier = Modifier) {
    val themed = kind == ShortcutKind.WEB_APP || kind == ShortcutKind.WEBSITE
    val fill =
        when (kind) {
            ShortcutKind.INSTALLED -> Color(0xFF85E7C4)
            ShortcutKind.CAST -> Color(0xFFFFD196)
            ShortcutKind.PHONE -> Color(0xFFA8DBFF)
            else -> litInk
        }
    Box(modifier.size(box).background(fill, shape), contentAlignment = Alignment.Center) {
        RemoteIcon(kind.symbol, if (themed) MaterialTheme.colorScheme.onPrimary else Color(0xFF13241E), icon)
    }
}

/** The corner tag of a button. */
@Composable
internal fun ShortcutBadge(kind: ShortcutKind, modifier: Modifier = Modifier) =
    Symbol(kind, DpSize(shortcutBadgeWidth, 20.dp), badgeShape, 17.dp, modifier)

/** The larger symbol that starts a row. */
@Composable
internal fun ShortcutSymbol(kind: ShortcutKind) = Symbol(kind, DpSize(42.dp, 34.dp), RoundedCornerShape(10.dp), 20.dp)

/** Collapsed until opened, at the end of the Shortcuts page. */
@Composable
internal fun ShortcutLegend() {
    var open by rememberSaveable { mutableStateOf(false) }
    SettingsPanel {
        val state = stringResource(if (open) R.string.label_expanded else R.string.label_collapsed)
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = 40.dp)
                .focusRing()
                .clickable(role = Role.Button) { open = !open }
                .semantics { stateDescription = state },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.symbols_title), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            RemoteIcon(R.drawable.remote_chevron, keyInk, 16.dp, if (open) 0f else 180f)
        }
        if (open)
            for (kind in ShortcutKind.entries) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ShortcutSymbol(kind)
                    Column {
                        Text(stringResource(kind.title), fontWeight = FontWeight.SemiBold)
                        SettingsNote(stringResource(kind.meaning))
                    }
                }
            }
    }
}
