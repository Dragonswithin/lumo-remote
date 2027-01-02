/**
 * Fits the selected remote and its key guide to the safe window on the UI thread, at the top or, if
 * the user chose it, at the bottom. A taller remote fills the window and scrolls. A Samsung TV gets
 * [SamsungRemoteControls], its own guide and its own model. A TV that has removed this phone gets
 * only the way to pair again, except while it shows a cast page, which needs no pairing. The desktop
 * editor uses the safe window without remote swipes or scrolling. The header shows the active link
 * without moving the controls. Layout, gestures and drafts are transient. The ViewModels handle
 * blocking work, saved changes, commands and errors.
 */
package app.lumoremote

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

// Less empty space than this counts as a full screen, which looks the same in both alignments.
private val liftedSpace = 48.dp

/** [lifted] reports the top edge of a remote with empty space above it, in window pixels, or null. */
@Composable
internal fun DeviceRemoteScreen(
    roster: DeviceRoster,
    model: DeviceRemoteModel,
    pins: RemotePinsModel,
    samsung: SamsungRemoteModel,
    shell: RemoteShellModel,
    navigate: (String) -> Unit,
    web: WebsiteActions,
    website: TvPageControls?,
    controlVolume: VolumeRoute?,
    lifted: (Float?) -> Unit,
) {
    val selected = roster.current
    val all = roster.selected == "all" && roster.groupAvailable
    val samsungTv = selected?.maker == DeviceMaker.SAMSUNG
    val target = if (samsungTv) samsung.target else model.target
    val removedByTv = if (samsungTv) samsung.removedByTv else model.removedByTv && website == null
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    BackHandler(enabled = pins.editing) { pins.finishEditing() }
    val swipe =
        Modifier.pointerInput(roster.selected, roster.devices, rtl) {
            var dx = 0f
            var dy = 0f
            detectHorizontalDragGestures(
                onDragStart = {
                    dx = 0f
                    dy = 0f
                },
                onDragEnd = {
                    if (abs(dx) >= 52.dp.toPx() && abs(dx) > abs(dy) * 1.5f)
                        shell.cycleRemote(next = (dx < 0) != rtl)
                },
            ) { event, travel ->
                dx += travel
                dy += event.position.y - event.previousPosition.y
                event.consume()
            }
        }
    val title =
        selected?.let { stringResource(R.string.remote_title, roster.label(it)) }
            ?: if (all) stringResource(R.string.label_all_devices)
            else stringResource(R.string.app_name)
    CompositionLocalProvider(LocalRemoteNavigation provides navigate) {
        PageFrame(remote = true) {
            if (selected?.id == model.target && model.desktop.showing && website == null) {
                SideEffect { lifted(null) }
                DesktopPanel(model.desktop, model.pointer, title)
                return@PageFrame
            }
            BoxWithConstraints(Modifier.fillMaxSize().then(if (pins.editing) Modifier.finishOnTap(pins) else swipe)) {
                val channels = selected?.kind == "tv" && roster.showChannels
                val layout =
                    HandsetLayout(
                        maxWidth,
                        maxHeight,
                        LocalDensity.current,
                        tv = selected?.kind == "tv",
                        channels = channels,
                    )
                var raised by remember { mutableStateOf(false) }
                val margin = with(LocalDensity.current) { layout.margin.toPx() }
                val minimumSpace = with(LocalDensity.current) { liftedSpace.toPx() }
                Column(
                    Modifier.align(if (roster.placement.bottom) Alignment.BottomCenter else Alignment.TopCenter)
                        .onGloballyPositioned {
                            val space = it.positionInParent().y
                            raised = space >= minimumSpace
                            lifted((it.positionInRoot().y + margin).takeIf { raised })
                        }
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(layout.horizontalPadding, layout.margin)
                        .handsetFrame(roster.appearance) { raised }
                        .padding(layout.horizontalPadding, layout.inset),
                    verticalArrangement = Arrangement.spacedBy(layout.gap),
                ) {
                    RemoteHeader(title, roster, shell, model)
                    StatusMessage(shell.message)
                    if (samsungTv) {
                        if (target == selected.id) StatusMessage(samsung.message)
                    } else {
                        StatusMessage(pins.message)
                        StatusMessage(model.message)
                    }
                    when {
                        shell.switching -> Text(stringResource(R.string.label_switching_remote))
                        all -> GroupControls(roster, model, shell::selectGroup) { navigate("groups") }
                        selected == null ->
                            Button(onClick = { navigate("welcome") }) {
                                Text(stringResource(R.string.label_set_up_a_remote))
                            }
                        target != selected.id -> Text(stringResource(R.string.label_loading_remote))
                        removedByTv -> SettingsLink(stringResource(R.string.issue_pair_again), { navigate(PAIR_TV) })
                        samsungTv -> SamsungRemoteControls(samsung, layout, selected.samsungWake == SamsungWake.MISSING)
                        selected.kind == "tv" -> {
                            TvRemoteControls(
                                model,
                                pins,
                                selected,
                                shell,
                                checkNotNull(controlVolume),
                                channels,
                                layout,
                                web,
                                website,
                            )
                            model.feedbackQuestion?.let { FeedbackQuestion(it, model) }
                        }
                        else -> SoundbarControls(model, navigate)
                    }
                }
                UndoRemove(pins, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

/** A tap anywhere but on a button ends editing, as on a phone's home screen. */
private fun Modifier.finishOnTap(pins: RemotePinsModel) =
    pointerInput(pins) { detectTapGestures { pins.finishEditing() } }

@Composable
private fun UndoRemove(pins: RemotePinsModel, modifier: Modifier) {
    val removed = pins.removed ?: return
    val host = remember { SnackbarHostState() }
    val text = stringResource(R.string.pin_removed, removed.pin.label)
    val undo = stringResource(R.string.pin_undo)
    LaunchedEffect(removed) {
        val result = host.showSnackbar(text, undo, duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) pins.undoRemove() else pins.forgetRemoved()
    }
    SnackbarHost(host, modifier)
}

@Composable
private fun Modifier.handsetFrame(appearance: RemoteAppearance, raised: () -> Boolean): Modifier {
    if (appearance.trueBlack) return this
    val shape = RoundedCornerShape(28.dp)
    if (appearance.theme == HandsetTheme.EVERGREEN)
        return clip(shape)
            .background(Brush.linearGradient(listOf(Color(0xFF343B38), Color(0xFF232926))))
            .border(1.dp, Brush.verticalGradient(listOf(Color(0xFF59605B), Color(0xFF171D19))), shape)
    // The remote can grow over the horizon with extra pins, channel keys or large text. A raised
    // remote has only dark ground behind it, which must not tint the panel.
    val colors = MaterialTheme.colorScheme
    return clip(shape)
        .drawBehind { drawRect(colors.surface, alpha = if (raised()) 1f else .84f) }
        .border(1.dp, colors.outlineVariant, shape)
}

@Composable
private fun RemoteHeader(title: String, roster: DeviceRoster, shell: RemoteShellModel, model: DeviceRemoteModel) {
    val navigate = LocalRemoteNavigation.current
    val multiple = roster.devices.size > 1
    val ink = MaterialTheme.colorScheme.onSurface
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // On narrow displays the selector and swipe gestures still reach every remote.
        val device = roster.current
        val arrows = multiple && fitsHeaderArrows(maxWidth, LocalDensity.current.fontScale, device != null)
        // The arrows keep pointing at their own remote when the ends of the header swap.
        val flipped = LocalControlsFlipped.current
        SidesRow(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { navigate("apps") }, enabled = !shell.switching) {
                Icon(
                    painterResource(R.drawable.remote_apps),
                    stringResource(
                        if (device?.smartCast == false) R.string.shortcut_apps else R.string.label_shortcuts
                    ),
                    tint = litInk,
                )
            }
            if (arrows) HeaderArrow(next = flipped, shell)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                if (multiple) {
                    val labels =
                        roster.devices.associate { row ->
                            val kind =
                                if (row.kind == "tv") R.string.device_tv
                                else R.string.device_soundbar
                            row.id to "${stringResource(kind)} · ${roster.label(row)}"
                        }.toMutableMap()
                    if (roster.groupAvailable) labels["all"] = stringResource(R.string.label_all_devices)
                    RemoteMenu(
                        labels.keys.toList(),
                        roster.selected,
                        shell::selectDevice,
                        labels::getValue,
                    ) { open ->
                        Row(
                            Modifier.fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .focusRing()
                                .clickable(
                                    enabled = !shell.switching,
                                    role = Role.Button,
                                    onClickLabel = stringResource(R.string.label_switch_remote),
                                    onClick = open,
                                )
                                .semantics { heading() }
                                .padding(vertical = 4.dp),
                            horizontalArrangement =
                                Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                title,
                                Modifier.weight(1f, fill = false),
                                color = ink,
                                fontSize = 14.sp,
                                lineHeight = 17.sp,
                                textAlign = TextAlign.Center,
                            )
                            RemoteIcon(R.drawable.remote_chevron, ink, 16.dp, 180f)
                        }
                    }
                } else
                    Text(
                        title,
                        Modifier.semantics { heading() },
                        color = ink,
                        fontSize = 14.sp,
                        lineHeight = 17.sp,
                        textAlign = TextAlign.Center,
                    )
            }
            if (arrows) HeaderArrow(next = !flipped, shell)
            if (device?.smartCast == false) HandsetGuide(null, samsung = true)
            else if (device != null && model.target == device.id)
                HandsetGuide(if (device.kind == "tv") model.tvFeatures else null)
            Box {
                IconButton(onClick = { navigate("settings") }, enabled = !shell.switching) {
                    Icon(
                        painterResource(R.drawable.remote_settings),
                        stringResource(R.string.label_settings),
                        tint = litInk,
                    )
                }
                // Keep the badge outside the circular button clip and inside its existing footprint.
                if (LocalTvBluetooth.current) Icon(
                    painterResource(R.drawable.remote_bluetooth),
                    stringResource(R.string.bluetooth_connected),
                    Modifier.align(Alignment.TopEnd).size(16.dp)
                        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(50)).padding(1.dp),
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
            }
        }
    }
}

@Composable
private fun HeaderArrow(next: Boolean, shell: RemoteShellModel) {
    val description = stringResource(if (next) R.string.label_next_remote else R.string.label_previous_remote)
    val rotation = if (next) 90f else -90f
    Box(
        Modifier.size(48.dp)
            .focusRing()
            .clickable(enabled = !shell.switching, role = Role.Button) { shell.cycleRemote(next) }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        RemoteIcon(
            R.drawable.remote_chevron,
            MaterialTheme.colorScheme.onSurfaceVariant,
            18.dp,
            if (LocalLayoutDirection.current == LayoutDirection.Rtl) -rotation else rotation,
        )
    }
}

@Composable
internal fun PowerKey(model: DeviceRemoteModel, tv: Boolean) =
    PowerKey(model.power, model.changingPower || model.eco.waiting, model.checkingPower, tv, model::togglePower)

/** A null reading offers an explicit choice. A missing wake address leads to setup before sending anything. */
@Composable
internal fun PowerKey(
    power: DevicePower?,
    changing: Boolean,
    checking: Boolean,
    tv: Boolean,
    toggle: () -> Unit,
    setupWake: (() -> Unit)? = null,
) {
    val device = stringResource(if (tv) R.string.device_tv else R.string.device_soundbar)
    val setup = setupWake?.takeIf { power == DevicePower.OFF || power == DevicePower.UNKNOWN }
    val label =
        when {
            setup != null -> stringResource(R.string.samsung_setup_wake)
            power == null -> stringResource(R.string.samsung_choose_power)
            power == DevicePower.ON -> stringResource(if (tv) R.string.label_turn_off else R.string.label_standby)
            power == DevicePower.OFF -> stringResource(if (tv) R.string.label_turn_on else R.string.label_wake)
            else -> stringResource(if (tv) R.string.label_try_power_on else R.string.label_check_power)
        }
    val tint =
        when (power) {
            DevicePower.ON -> MaterialTheme.colorScheme.secondary
            DevicePower.OFF -> MaterialTheme.colorScheme.error
            DevicePower.UNKNOWN, null -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        RoundKey(
            stringResource(R.string.power_action, device, label),
            !changing,
            setup ?: toggle,
            44.dp,
            hold = RemoteAction.POWER,
        ) {
            if (changing || checking)
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else RemoteIcon(R.drawable.remote_power, tint)
        }
        if (power != DevicePower.ON)
            Text(
                when {
                    changing -> stringResource(R.string.label_waiting)
                    checking -> stringResource(R.string.label_checking)
                    power == DevicePower.OFF ->
                        stringResource(if (tv) R.string.device_power_off else R.string.label_standby)
                    else -> stringResource(R.string.label_unknown)
                },
                color = keyInk,
                style = MaterialTheme.typography.labelSmall,
            )
    }
}

@Composable
private fun GroupControls(
    roster: DeviceRoster,
    model: DeviceRemoteModel,
    select: (String) -> Unit,
    manage: () -> Unit,
) {
    val target = roster.groupTarget ?: return
    val members = roster.devices.filter { it.id in target.members }
    val result = model.groupResult.takeIf { it.target == target } ?: GroupResult()
    val all = target.everyone
    val everyone = stringResource(R.string.label_all_devices)
    if (roster.groups.isNotEmpty()) {
        val labels = roster.groups.associate { it.id to it.name }
        ChoiceButton(
            stringResource(R.string.control_group),
            listOf("all") + labels.keys,
            if (all) everyone else target.name,
            !result.busy,
            optionLabel = { labels[it] ?: everyone },
            select = select,
        )
    }
    model.groupEco?.takeIf { it.target == target }?.let { warning ->
        ConfirmAction(
            stringResource(R.string.eco_warning_title),
            stringResource(
                R.string.eco_group_warning,
                roster.devices.filter { it.id in warning.tvs }.joinToString { roster.label(it) },
            ),
            stringResource(if (all) R.string.label_power_off_all else R.string.group_off),
            model::dismissGroupEco,
            model::confirmGroupOff,
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((id, label) in
            listOf(
                "power-on" to stringResource(if (all) R.string.label_power_on_all else R.string.group_on),
                "power-off" to stringResource(if (all) R.string.label_power_off_all else R.string.group_off),
            )) RemoteKey(label, enabled = !result.busy, modifier = Modifier.weight(1f)) {
            model.group(id, target)
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceEvenly,
        modifier = Modifier.fillMaxWidth(),
    ) {
        RemoteKey(
            "−",
            description = if (all) stringResource(R.string.label_group_volume_down)
                else stringResource(R.string.group_down, target.name),
            modifier = Modifier.weight(1f),
            enabled = !result.busy,
        ) {
            model.group("volume-down", target)
        }
        Text(stringResource(R.string.label_volume), Modifier.padding(horizontal = 10.dp))
        RemoteKey(
            "+",
            description = if (all) stringResource(R.string.label_volume_up_on_all_devices)
                else stringResource(R.string.group_up, target.name),
            modifier = Modifier.weight(1f),
            enabled = !result.busy,
        ) {
            model.group("volume-up", target)
        }
    }
    RemoteKey(
        stringResource(R.string.device_groups),
        modifier = Modifier.fillMaxWidth(),
        enabled = !result.busy,
        click = manage,
    )
    val actionLabel =
        when (result.action) {
            "volume-up" -> stringResource(R.string.label_volume_up)
            "volume-down" -> stringResource(R.string.label_volume_down)
            "power-on" -> stringResource(R.string.label_power_on)
            "power-off" -> stringResource(R.string.label_power_off)
            else -> ""
        }
    if (result.busy)
        StatusMessage(stringResource(R.string.group_sending, actionLabel, if (all) everyone else target.name))
    else if (result.deliveries.isNotEmpty()) {
        val count = result.deliveries.count { it.error == null }
        val replies = members.all { it.smartCast }
        val summary = if (replies) R.plurals.group_result else R.plurals.group_handled
        val total = result.deliveries.size
        StatusMessage(pluralStringResource(summary, total, actionLabel, count, total))
        SettingsNote(stringResource(if (replies) R.string.group_acknowledged else R.string.group_check_result))
    }
    for (device in members) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(device.model, style = MaterialTheme.typography.titleMedium)
        val kind =
            if (device.kind == "tv") stringResource(R.string.device_tv)
            else stringResource(R.string.device_soundbar)
        SettingsNote("$kind · ${device.place}")
        val status = model.members[device.id]
        val observed =
            listOfNotNull(
                    when (status?.power) {
                        DevicePower.ON -> stringResource(R.string.device_power_on)
                        DevicePower.OFF -> stringResource(R.string.label_standby)
                        else -> null
                    },
                    status?.volume?.let {
                        if (it.muted) stringResource(R.string.muted_volume, it.level)
                        else stringResource(R.string.level_reading, it.level)
                    },
                )
                .joinToString(" · ")
        if (observed.isNotEmpty()) SettingsNote(stringResource(R.string.last_seen, observed))
        result.deliveries
            .find { it.id == device.id }
            ?.let {
                val label = if (it.already) R.string.group_already else R.string.group_sent
                Text(it.error?.text() ?: stringResource(label, actionLabel))
            }
    }
    SettingsNote(stringResource(R.string.group_step))
}
