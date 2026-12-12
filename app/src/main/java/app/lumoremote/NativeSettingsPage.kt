/**
 * Owns the shared controller palette, settings layout and bottom tabs. Main-thread presentation
 * only. Navigation is delegated to the shell. There is no I/O, persistence or device failure here.
 */
package app.lumoremote

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val remoteColors =
    darkColorScheme(
        primary = Color(0xFFA5D8B5),
        onPrimary = Color(0xFF16291D),
        primaryContainer = Color(0xFF284535),
        onPrimaryContainer = Color(0xFFC5F0D0),
        secondary = Color(0xFFB1C6B7),
        secondaryContainer = Color(0xFF34463C),
        onSecondaryContainer = Color(0xFFE0F5E4),
        tertiary = Color(0xFFFFB366),
        background = Color(0xFF101413),
        onBackground = Color(0xFFE6EEE8),
        surface = Color(0xFF101413),
        onSurface = Color(0xFFE6EEE8),
        onSurfaceVariant = Color(0xFFADBAB1),
        outline = Color(0xFF59655D),
        outlineVariant = Color(0xFF39433D),
        surfaceContainer = Color(0xFF222C26),
        surfaceContainerHigh = Color(0xFF29332D),
        surfaceContainerHighest = Color(0xFF344039),
    )

@Composable
internal fun PageFrame(
    tab: String,
    showApps: Boolean,
    showTabs: Boolean,
    navigate: (String) -> Unit,
    content: @Composable () -> Unit,
) {
    MaterialTheme(colorScheme = remoteColors) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.weight(1f).widthIn(max = 600.dp).fillMaxWidth()) { content() }
                if (showTabs) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        Modifier.fillMaxWidth().background(Color(0xFF18201B)),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Row(Modifier.widthIn(max = 600.dp).fillMaxWidth().selectableGroup()) {
                            for ((route, label) in
                                listOf(
                                    "remote" to "Remote",
                                    "apps" to "Apps",
                                    "settings" to "Settings",
                                )) {
                                if (route == "apps" && !showApps) continue
                                val active = route == tab
                                Box(
                                    Modifier.weight(1f)
                                        .heightIn(min = 46.dp)
                                        .background(
                                            if (active) Color(0xFF24382B) else Color.Transparent
                                        )
                                        .selectable(active, role = Role.Tab) { navigate(route) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (active)
                                        Spacer(
                                            Modifier.align(Alignment.TopCenter)
                                                .fillMaxWidth()
                                                .height(2.dp)
                                                .background(Color(0xFF86C89C))
                                        )
                                    Text(
                                        label,
                                        color =
                                            if (active) Color(0xFFC3EBD1) else Color(0xFFADBAB1),
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun NativeSettingsPage(
    title: String,
    showApps: Boolean,
    navigate: (String) -> Unit,
    back: () -> Unit = { navigate("settings") },
    showBack: Boolean = true,
    backLabel: String = "Settings",
    showTabs: Boolean = true,
    scroll: Boolean = true,
    tab: String = "settings",
    card: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    PageFrame(tab, showApps, showTabs, navigate) {
        Column(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
            BoxWithConstraints(
                Modifier.fillMaxWidth().padding(vertical = 5.dp).heightIn(min = 44.dp),
                contentAlignment = Alignment.Center,
            ) {
                val side = if (showBack) minOf(95.dp, maxWidth * .29f) else 0.dp
                if (showBack)
                    SettingsButton(
                        "‹ $backLabel",
                        back,
                        Modifier.align(Alignment.CenterStart).widthIn(max = side),
                    )
                Text(
                    title,
                    Modifier.padding(horizontal = side).semantics { heading() },
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 25.sp,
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
