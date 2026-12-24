/**
 * Previews the local handset style and offers independent theme and black background choices.
 * UI thread only. The preview has no input handlers. The shell persists selections on its worker
 * and returns the last saved style and a message on failure.
 */
package app.lumoremote

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun RemoteAppearance.summary(): String {
    val name = stringResource(theme.title)
    return if (trueBlack) stringResource(R.string.appearance_black_summary, name) else name
}

@Composable
internal fun AppearanceScreen(
    current: RemoteAppearance,
    shell: RemoteShellModel,
    back: () -> Unit,
) {
    NativeSettingsPage(
        stringResource(R.string.appearance),
        back,
        backLabel = stringResource(R.string.label_settings),
    ) {
        // Match the physical sides of the real volume buttons, which Flip controls swaps.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            AppearancePreview(current)
        }
        StatusMessage(shell.message)
        PreferenceSwitch(
            stringResource(R.string.true_black),
            stringResource(R.string.true_black_detail),
            current.trueBlack,
            !shell.switching,
        ) { shell.setAppearance(current.copy(trueBlack = it)) }
        Text(
            stringResource(R.string.theme_title),
            Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleMedium,
        )
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (theme in HandsetTheme.entries) {
                val choice = current.copy(theme = theme)
                ThemeRow(choice, theme == current.theme, !shell.switching) { shell.setAppearance(choice) }
            }
        }
        Text(
            stringResource(R.string.theme_meaning),
            Modifier.fillMaxWidth().padding(vertical = 6.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ThemeRow(choice: RemoteAppearance, selected: Boolean, enabled: Boolean, select: () -> Unit) {
    val sample = remember(choice) { choice.colors() }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 58.dp)
            .clip(keyShape)
            .background(if (selected && !choice.trueBlack) litFill else panelFill)
            .border(
                if (selected) 2.dp else 1.dp,
                if (selected) litInk else MaterialTheme.colorScheme.outlineVariant,
                keyShape,
            )
            .focusRing()
            .selectable(selected, enabled, Role.RadioButton, onClick = select)
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected, onClick = null, enabled = enabled)
        FlowRow(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(choice.theme.title),
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            )
            if (choice.theme == RemoteAppearance.DEFAULT_THEME)
                Text(
                    stringResource(R.string.theme_default),
                    color = if (selected) litInk else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium,
                )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (color in listOf(sample.surfaceContainerHighest, sample.primary, sample.tertiary)) {
                Spacer(Modifier.size(20.dp).background(color, CircleShape).border(1.dp, sample.outline, CircleShape))
            }
        }
    }
}

// Show the same key, disc and landscape drawing as the remote without constructing a live remote.
@Composable
private fun AppearancePreview(appearance: RemoteAppearance) {
    val shape = RoundedCornerShape(22.dp)
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(
        Modifier.fillMaxWidth()
            .height(166.dp)
            .clip(shape)
            .background(colors.surface)
            .remoteLandscape(appearance)
            .border(1.dp, colors.outlineVariant, shape)
            .clearAndSetSemantics {},
        contentAlignment = if (appearance.scenic) Alignment.CenterStart else Alignment.Center,
    ) {
        val diameter = minOf(maxWidth * .34f, 120.dp)
        SidesRow(
            Modifier.padding(horizontal = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(if (appearance.scenic) 6.dp else 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PreviewKeys(
                listOf(R.drawable.remote_louder, R.drawable.remote_mute, R.drawable.remote_quieter),
                diameter * .28f,
                colors.secondaryContainer,
                colors.onSecondaryContainer,
            )
            Box(Modifier.size(diameter).discFace(), contentAlignment = Alignment.Center) {
                val positions = listOf(
                    Alignment.TopCenter, Alignment.CenterEnd, Alignment.BottomCenter, Alignment.CenterStart,
                )
                for ((index, position) in positions.withIndex()) {
                    Box(Modifier.align(position).padding(6.dp)) {
                        RemoteIcon(R.drawable.remote_chevron, size = diameter * .15f, rotate = index * 90f)
                    }
                }
                Box(
                    Modifier.size(diameter / 3).keyFace(colors.tertiary, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.printed_ok),
                        color = colors.onTertiary,
                        fontWeight = FontWeight.Bold,
                        autoSize = TextAutoSize.StepBased(5.sp, 11.sp, 1.sp),
                        maxLines = 1,
                    )
                }
            }
            if (!appearance.scenic)
                PreviewKeys(
                    listOf(R.drawable.remote_back, R.drawable.remote_home, R.drawable.remote_sleep),
                    diameter * .28f,
                    keyFill,
                    keyInk,
                )
        }
    }
}

@Composable
private fun PreviewKeys(icons: List<Int>, size: Dp, fill: Color, ink: Color) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (icon in icons) {
            Box(Modifier.size(size).keyFace(fill, CircleShape), contentAlignment = Alignment.Center) {
                RemoteIcon(icon, ink, size * .56f)
            }
        }
    }
}
