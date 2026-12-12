/**
 * Draws the settings directory, panels and controls on the UI thread. Callers supply state and
 * handle navigation and failures. These components perform no I/O and persist nothing.
 */
package app.lumoremote

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val panelFill = Color(0xFF1B221E)
internal val controlFill = Color(0xFF29312D)

@Composable
internal fun SettingsPanel(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth()
            .background(panelFill, shape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .padding(13.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
        content = content,
    )
}

@Composable
internal fun SettingsNote(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun SettingsButton(
    text: String,
    click: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    active: Boolean = false,
) {
    val color = if (active) Color(0xFF789881) else MaterialTheme.colorScheme.outlineVariant
    Surface(
        onClick = click,
        modifier = modifier.alpha(if (enabled) 1f else .35f),
        enabled = enabled,
        shape = keyShape,
        color = if (active) litFill else controlFill,
        contentColor = if (active) litInk else MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, color),
    ) {
        Box(
            Modifier.heightIn(min = 44.dp).padding(horizontal = 10.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text,
                fontSize = 15.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
internal fun SettingsLink(
    title: String,
    click: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String = "",
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(if (detail.isEmpty()) 12.dp else 16.dp)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .alpha(if (enabled) 1f else .5f)
            .clip(shape)
            .background(panelFill)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = click)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                fontSize = if (detail.isEmpty()) 15.sp else 16.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.Bold,
            )
            if (detail.isNotEmpty()) SettingsNote(detail)
        }
        Text(
            "›",
            Modifier.clearAndSetSemantics {},
            color = MaterialTheme.colorScheme.primary,
            fontSize = 21.sp,
        )
    }
}

@Composable
internal fun SettingsChoices(
    choices: List<String>,
    current: String?,
    enabled: Boolean,
    select: (String) -> Unit,
) {
    FlowRow(
        Modifier.fillMaxWidth().selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        for (choice in choices) {
            val selected = current == choice
            Box(
                Modifier.weight(1f)
                    .widthIn(min = 48.dp)
                    .heightIn(min = 44.dp)
                    .clip(keyShape)
                    .background(if (selected) litFill else controlFill)
                    .border(
                        1.dp,
                        if (selected) Color(0xFF789881)
                        else MaterialTheme.colorScheme.outlineVariant,
                        keyShape,
                    )
                    .selectable(selected, enabled, Role.RadioButton) {
                        if (!selected) select(choice)
                    }
                    .alpha(if (enabled) 1f else .55f)
                    .padding(6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    choice,
                    textAlign = TextAlign.Center,
                    fontWeight = FontWeight.SemiBold,
                    color = if (selected) litInk else MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

@Composable
private fun DirectoryGroup(label: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            label.uppercase(java.util.Locale.ROOT),
            Modifier.semantics { heading() },
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            letterSpacing = .9.sp,
        )
        content()
    }
}

@Composable
internal fun SettingsDirectory(kind: String?, tvNotice: String?, navigate: (String) -> Unit) {
    val tv = kind == "tv"
    NativeSettingsPage("Settings", tv, navigate, showBack = false) {
        if (tvNotice != null) SettingsNote(tvNotice)
        if (kind != null) {
            DirectoryGroup("Everyday") {
                if (tv)
                    SettingsLink(
                        "Picture",
                        { navigate("picture") },
                        detail = "Picture modes, levels and calibration",
                        enabled = tvNotice == null,
                    )
                SettingsLink(
                    "Audio",
                    { navigate("audio") },
                    detail =
                        if (tv) "TV speakers and outputs" else "Soundbar volume, source and tuning",
                    enabled = tvNotice == null,
                )
                if (tv)
                    SettingsLink(
                        "Privacy",
                        { navigate("privacy") },
                        detail = "Viewing data and ad tracking",
                        enabled = tvNotice == null,
                    )
            }
            DirectoryGroup("Device menus") {
                if (tv)
                    SettingsLink(
                        "TV settings",
                        { navigate("tv-menu") },
                        detail = "Inputs, network and system",
                        enabled = tvNotice == null,
                    )
                else
                    SettingsLink(
                        "Soundbar settings",
                        { navigate("bar-menu") },
                        detail = "Wi-Fi, pairing and system",
                    )
            }
        }
        DirectoryGroup("Device setup") {
            SettingsLink(
                "Set up a TV",
                { navigate("tv-setup") },
                detail = "Pair with the PIN on your TV",
            )
            SettingsLink(
                "Set up a soundbar",
                { navigate("setup") },
                detail = "Connect a new bar to the remote",
            )
            SettingsLink(
                "Paired devices",
                { navigate("welcome") },
                detail = "Review or remove a saved remote",
            )
        }
        DirectoryGroup("App settings") {
            SettingsLink(
                "Background controls",
                { navigate("monitor") },
                detail = "Keep remote controls active when you leave the app",
            )
        }
    }
}
