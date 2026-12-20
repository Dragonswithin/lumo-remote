/**
 * Owns the shared screen widths and settings layout. Main-thread presentation
 * only. Navigation is delegated to the shell. There is no I/O, persistence or device failure here.
 */
package app.lumoremote

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
internal fun PageFrame(remote: Boolean = false, content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = if (remote) Color.Transparent else MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Box(contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = if (remote) 940.dp else 600.dp).fillMaxSize()) { content() }
        }
    }
}

@Composable
internal fun UnavailableTvSettings(
    @StringRes title: Int,
    notice: String,
    parent: String,
    navigate: (String) -> Unit,
) {
    val backLabel =
        when (parent) {
            "privacy" -> R.string.label_tv_privacy
            "settings" -> R.string.label_settings
            else -> R.string.label_remote
        }
    NativeSettingsPage(
        stringResource(title),
        back = { navigate(parent) },
        backLabel = stringResource(backLabel),
        card = true,
    ) {
        SettingsNote(notice)
        SettingsButton(stringResource(R.string.label_go_to_remote), { navigate("remote") })
    }
}

@Composable
internal fun NativeSettingsPage(
    title: String,
    back: (() -> Unit)?,
    backLabel: String = stringResource(R.string.label_remote),
    scroll: Boolean = true,
    card: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    PageFrame {
        Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
            Box(
                Modifier.fillMaxWidth().padding(vertical = 5.dp).heightIn(min = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                val side = if (back != null) 54.dp else 0.dp
                if (back != null) {
                    val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
                    val rtl = direction == androidx.compose.ui.unit.LayoutDirection.Rtl
                    IconButton(onClick = back, modifier = Modifier.align(Alignment.CenterStart)) {
                        Icon(
                            androidx.compose.ui.res.painterResource(R.drawable.remote_chevron),
                            if (
                                backLabel == stringResource(R.string.back) ||
                                    backLabel == stringResource(R.string.close)
                            )
                                backLabel
                            else stringResource(R.string.navigate_back_to, backLabel),
                            Modifier.size(24.dp).rotate(if (rtl) 90f else -90f),
                        )
                    }
                }
                Text(
                    title,
                    Modifier.padding(horizontal = side).semantics { heading() },
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
            }
            val state = key(title) { rememberScrollState() }
            Column(
                Modifier.fillMaxWidth()
                    .then(if (scroll) Modifier.verticalScroll(state) else Modifier)
                    .padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                if (card) SettingsPanel(content) else content()
            }
        }
    }
}
