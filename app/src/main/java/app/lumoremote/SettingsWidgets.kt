/**
 * Draws the settings directory, panels and controls on the UI thread. Callers supply state and
 * handle navigation and failures. These components perform no I/O and persist nothing.
 */
package app.lumoremote

import android.os.Build
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlin.math.roundToInt

internal val panelShape = RoundedCornerShape(16.dp)

@Composable
internal fun SettingsPanel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .background(panelFill, panelShape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, panelShape)
            .padding(13.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
        content = content,
    )
}

@Composable
internal fun ConfirmAction(
    title: String,
    detail: String,
    action: String,
    dismiss: () -> Unit,
    confirm: () -> Unit,
    dismissText: String = stringResource(R.string.label_cancel),
) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { Text(detail, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = confirm) { Text(action) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(dismissText) } },
    )
}

@Composable
internal fun Guidance.text(): String = resolve(androidx.compose.ui.platform.LocalResources.current)

@Composable
internal fun StatusMessage(text: String, modifier: Modifier = Modifier) {
    if (text.isNotBlank()) Text(text, modifier.semantics { liveRegion = LiveRegionMode.Polite })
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
internal fun SingleChoice(label: String, checked: Boolean, enabled: Boolean, select: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(checked, enabled, Role.RadioButton, onClick = select),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RadioButton(selected = checked, onClick = null, enabled = enabled)
        Text(label)
    }
}

@Composable
internal fun SettingsButton(
    text: String,
    click: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    active: Boolean = false,
    description: String? = null,
) {
    val color = if (active) litInk else MaterialTheme.colorScheme.outline
    Surface(
        onClick = click,
        modifier =
            modifier
                .focusRing()
                .alpha(if (enabled) 1f else .6f)
                .then(
                    if (description == null) Modifier
                    else Modifier.semantics { contentDescription = description }
                ),
        enabled = enabled,
        shape = keyShape,
        color = if (active) litFill else controlFill,
        contentColor = if (active) litInk else MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, color),
    ) {
        Box(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 10.dp, vertical = 5.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text,
                modifier = if (description == null) Modifier else Modifier.clearAndSetSemantics {},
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
            .border(1.dp, MaterialTheme.colorScheme.outline, shape)
            .focusRing()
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
        RemoteIcon(
            R.drawable.remote_chevron,
            MaterialTheme.colorScheme.primary,
            18.dp,
            if (LocalLayoutDirection.current == LayoutDirection.Rtl) -90f else 90f,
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
                    .heightIn(min = 48.dp)
                    .clip(keyShape)
                    .background(if (selected) litFill else controlFill)
                    .border(
                        1.dp,
                        if (selected) litInk else MaterialTheme.colorScheme.outline,
                        keyShape,
                    )
                    .focusRing()
                    .selectable(selected, enabled, Role.RadioButton) {
                        if (!selected) select(choice)
                    }
                    .alpha(if (enabled) 1f else .55f)
                    .padding(6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (selected) SelectionCheck()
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
internal fun PreferenceSwitch(
    title: String,
    detail: String,
    checked: Boolean,
    enabled: Boolean,
    change: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(keyShape)
            .background(panelFill)
            .border(1.dp, MaterialTheme.colorScheme.outline, keyShape)
            .focusRing()
            .toggleable(checked, enabled, Role.Switch, onValueChange = change)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            SettingsNote(detail)
        }
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}

/** Dragging previews the level on this screen. Releasing saves it and ends the preview. */
@Composable
private fun DimLevelSlider(
    saved: Int,
    enabled: Boolean,
    show: (Int, Boolean) -> Unit,
    save: (Int) -> Unit,
) {
    val slider =
        remember(saved) {
            SliderState(
                saved.toFloat(),
                DarkRoom.LEVELS.count() - 2,
                DarkRoom.LEVELS.first.toFloat()..DarkRoom.LEVELS.last.toFloat(),
            )
        }
    val current = rememberUpdatedState(show)
    val preview = remember(slider) {
        DimPreview(saved) { level, active ->
            slider.value = level.toFloat()
            current.value(level, active)
        }
    }
    LifecycleResumeEffect(preview, enabled) {
        onPauseOrDispose { preview.finish() }
    }
    val title = stringResource(R.string.auto_dim_level)
    val value = stringResource(R.string.auto_dim_level_value, slider.value.roundToInt())
    Column(
        Modifier.fillMaxWidth()
            .clip(keyShape)
            .background(panelFill)
            .border(1.dp, MaterialTheme.colorScheme.outline, keyShape)
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                title,
                Modifier.weight(1f).clearAndSetSemantics {},
                fontWeight = FontWeight.SemiBold,
            )
            Text(value, Modifier.clearAndSetSemantics {})
        }
        Slider(
            slider,
            onValueChange = { preview.show(it.roundToInt()) },
            modifier =
                Modifier.fillMaxWidth().semantics {
                    contentDescription = title
                    stateDescription = value
                },
            enabled = enabled,
            onValueChangeFinished = { preview.finish()?.let(save) },
        )
        SettingsNote(stringResource(R.string.auto_dim_level_detail))
    }
}

@Composable
internal fun SettingsDirectory(
    roster: DeviceRoster,
    shell: RemoteShellModel,
    tvNotice: String?,
    lightSensorAvailable: Boolean,
    showDimLevel: (Int, Boolean) -> Unit,
    navigate: (String) -> Unit,
) {
    val current = roster.current
    NativeSettingsPage(stringResource(R.string.label_settings), back = { navigate("remote") }) {
        if (roster.selected == "all") SettingsNote(stringResource(R.string.group_choose_one))
        StatusMessage(shell.message)
        if (current != null) {
            DirectoryGroup(roster.label(current)) {
                val type = WifiDevice.entries.single { it.kind == current.kind }
                if (!current.smartCast) {
                    // A Samsung TV has no privacy page or settings backups. The handset choice stays.
                    PreferenceSwitch(
                        stringResource(R.string.show_channel_controls),
                        stringResource(R.string.channel_controls_detail),
                        current.showChannels,
                        !shell.switching,
                    ) {
                        shell.setChannels(current.id, it)
                    }
                    return@DirectoryGroup
                }
                if (type == WifiDevice.TV) {
                    if (tvNotice != null) SettingsNote(tvNotice)
                    SettingsLink(
                        stringResource(R.string.label_tv_privacy),
                        { navigate("privacy") },
                        detail = stringResource(R.string.tv_privacy_summary),
                        enabled = tvNotice == null,
                    )
                    PreferenceSwitch(
                        stringResource(R.string.show_channel_controls),
                        stringResource(R.string.channel_controls_detail),
                        current.showChannels,
                        !shell.switching,
                    ) {
                        shell.setChannels(current.id, it)
                    }
                }
                SettingsLink(
                    stringResource(type.backupTitle),
                    { navigate(type.backupRoute) },
                    detail = stringResource(
                        if (type == WifiDevice.TV) R.string.backup_summary else R.string.bar_backup_summary
                    ),
                    enabled = !shell.switching,
                )
            }
        }
        DirectoryGroup(stringResource(R.string.label_device_setup)) {
            SettingsLink(
                stringResource(R.string.shortcut_devices),
                { navigate("welcome") },
                detail = stringResource(R.string.label_manage_remotes),
            )
        }
        DirectoryGroup(stringResource(R.string.label_app_settings)) {
            FeedbackLink()
            SettingsLink(
                stringResource(R.string.appearance),
                { navigate("appearance") },
                detail = roster.appearance.summary(),
                enabled = !shell.switching,
            )
            PreferenceSwitch(
                stringResource(R.string.flip_controls),
                stringResource(R.string.flip_controls_detail),
                roster.placement.flipped,
                !shell.switching,
            ) { shell.setPlacement(roster.placement.copy(flipped = it)) }
            PreferenceSwitch(
                stringResource(R.string.align_bottom),
                stringResource(R.string.align_bottom_detail),
                roster.placement.bottom,
                !shell.switching,
            ) { shell.setPlacement(roster.placement.copy(bottom = it)) }
            PreferenceSwitch(
                stringResource(R.string.show_all_devices),
                stringResource(R.string.show_all_devices_detail),
                roster.showAllDevices,
                !shell.switching,
                shell::setShowAllDevices,
            )
            PreferenceSwitch(
                stringResource(R.string.auto_dim),
                stringResource(
                    if (roster.autoDim && !lightSensorAvailable) R.string.auto_dim_unavailable
                    else R.string.auto_dim_detail
                ),
                roster.autoDim,
                !shell.switching,
                shell::setAutoDim,
            )
            if (roster.autoDim)
                DimLevelSlider(
                    roster.autoDimLevel,
                    lightSensorAvailable && !shell.switching,
                    showDimLevel,
                    shell::setAutoDimLevel,
                )
            if (fullScreenAvailable(Build.VERSION.SDK_INT))
                PreferenceSwitch(
                    stringResource(R.string.full_screen),
                    stringResource(R.string.full_screen_detail),
                    roster.fullScreen,
                    !shell.switching,
                    shell::setFullScreen,
                )
            SettingsLink(
                stringResource(R.string.label_background_controls),
                { navigate("monitor/settings") },
                detail = stringResource(R.string.background_summary),
            )
            AboutLink()
        }
    }
}
