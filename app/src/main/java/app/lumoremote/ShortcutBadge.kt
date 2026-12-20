/**
 * Draws the same destination tags on shortcut buttons and in the key guide on the UI thread.
 * The button announces the destination and owns the tap. No I/O, persistence or failure paths.
 */
package app.lumoremote

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal val shortcutBadgeWidth = 24.dp
private val badgeShape = RoundedCornerShape(topStart = 2.dp, topEnd = 11.dp, bottomEnd = 2.dp, bottomStart = 9.dp)

@Composable
internal fun ShortcutBadge(destination: ShortcutDestination, modifier: Modifier = Modifier) {
    val (symbol, fill) =
        when (destination) {
            ShortcutDestination.TV -> R.drawable.remote_screen to litInk
            ShortcutDestination.CAST -> R.drawable.shortcut_cast to Color(0xFFFFD196)
            ShortcutDestination.PHONE -> R.drawable.shortcut_phone to Color(0xFFA8DBFF)
        }
    Box(
        modifier.size(shortcutBadgeWidth, 20.dp).background(fill, badgeShape),
        contentAlignment = Alignment.Center,
    ) {
        val ink =
            if (destination == ShortcutDestination.TV) MaterialTheme.colorScheme.onPrimary else Color(0xFF13241E)
        RemoteIcon(symbol, tint = ink, size = 18.dp)
    }
}
