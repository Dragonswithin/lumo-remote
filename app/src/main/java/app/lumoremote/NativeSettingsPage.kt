/**
 * Provides the native settings layout, scrolling and remote tab navigation. Main-thread
 * presentation only. Performs no I/O and retains no device state.
 */
package app.lumoremote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private val remoteColors =
    darkColorScheme(
        primary = Color(0xffa5d8b5),
        surface = Color(0xff101413),
        onSurface = Color(0xffeef3ee),
    )

@Composable
internal fun NativeSettingsPage(
    title: String,
    showApps: Boolean,
    navigate: (String) -> Unit,
    modifier: Modifier = Modifier,
    back: () -> Unit = { navigate("settings") },
    showBack: Boolean = true,
    showTabs: Boolean = true,
    scroll: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    MaterialTheme(colorScheme = remoteColors) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Column(modifier = Modifier.weight(1f).widthIn(max = 600.dp).fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (showBack) TextButton(onClick = back) { Text("Back") }
                        Text(
                            title,
                            Modifier.semantics { heading() },
                            style = MaterialTheme.typography.headlineSmall,
                        )
                    }
                    HorizontalDivider()
                    Column(
                        modifier
                            .fillMaxWidth()
                            .then(
                                if (scroll) Modifier.verticalScroll(rememberScrollState())
                                else Modifier
                            )
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        content = content,
                    )
                }
                if (showTabs) HorizontalDivider()
                if (showTabs)
                    Row(
                        Modifier.widthIn(max = 600.dp).fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        for ((route, label) in
                            listOf(
                                "remote" to "Remote",
                                "apps" to "Apps",
                                "settings" to "Settings",
                            )) {
                            if (route == "apps" && !showApps) continue
                            TextButton(onClick = { navigate(route) }) { Text(label) }
                        }
                    }
            }
        }
    }
}
