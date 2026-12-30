/**
 * Presents the shortcut buttons on the remote, their name dialog and the box that offers the first
 * shortcut, on the UI thread. Filtering leaves saved pins untouched. PinGrid places and drags the
 * buttons, RemotePinsModel saves edits and the remote model launches apps on its workers.
 * A blocked shortcut exposes one disabled button with its explanation to TalkBack.
 */
package app.lumoremote

import android.os.Build
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import kotlin.math.ceil

private val pinPadding = 5.dp
private val pinGap = 6.dp
private val iconGap = 4.dp
private val minIcon = 18.dp
private val maxIcon = 36.dp

@Composable
private fun pinColumns(pins: List<PinnedShortcut>, width: Dp): Int {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val style = keyLabelStyle()
    return remember(pins, width, style, density, measurer) {
        with(density) {
            // Keep the badge, artwork and label separate. Long labels can wrap at word boundaries.
            (minOf(3, pins.size) downTo 2).firstOrNull { count ->
                val keyWidth = (width - pinGap * (count - 1)) / count
                val available = (keyWidth - shortcutBadgeWidth - pinPadding * 2 - iconGap - minIcon).roundToPx()
                available > 0 &&
                    pins.all { pin ->
                        val result =
                            measurer.measure(
                                pin.label,
                                style,
                                maxLines = 2,
                                constraints = Constraints(maxWidth = available),
                            )
                        !result.hasVisualOverflow &&
                            (result.lineCount == 1 ||
                                pin.label.getOrNull(result.getLineEnd(0) - 1)?.isWhitespace() ==
                                    true)
                    }
            } ?: 1
        }
    }
}

@Composable
internal fun PinnedKeys(
    pins: RemotePinsModel,
    model: DeviceRemoteModel,
    tv: RemoteDevice,
    state: TvState?,
    tvReady: Boolean,
    web: WebsiteActions,
    website: TvPageControls?,
) {
    if (!pins.loaded) return
    val appCast = appCastAvailable(Build.VERSION.SDK_INT)
    val lumo = LocalLumoTv.current
    val shown = remember(pins.buttons, tvReady, lumo) { pins.buttons.remotePins(tvReady, appCast, lumo) }
    if (shown.isEmpty()) {
        LaunchedEffect(Unit) { pins.finishEditing() }
        // An allowed TV's buttons only wait for the TV to answer, so the remote isn't empty for good.
        val waiting = tv.appsAllowed && pins.buttons.remotePins(true, appCast, lumo).isNotEmpty()
        if (!waiting && pins.offerAdd) AddShortcutOffer(pins)
        return
    }
    val navigate = LocalRemoteNavigation.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(pinGap)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val labels = shown.map { it.value }
            // Dragging can't change the number of columns, because it only reorders the same labels.
            PinGrid(pins, shown, pinColumns(labels, maxWidth), pinGap) { pin, modifier ->
                val casting = website?.shortcut == pin.app
                PinKey(
                    pin,
                    pins,
                    model,
                    casting || website == null && state?.shortcut == pin.app,
                    modifier,
                ) {
                    when {
                        pins.editing -> Unit
                        casting -> website.options()
                        else -> model.openApp(pin, pins, web, lumo)
                    }
                }
            }
        }
        if (pins.editing) AddShortcutButton(Modifier.fillMaxWidth()) { navigate("apps") }
        else if (pins.hint) SettingsNote(stringResource(R.string.pins_hint))
    }
    pins.renaming?.let { RenamePin(pins, it) }
}

@Composable
private fun AddShortcutButton(modifier: Modifier, open: () -> Unit) {
    ConsoleButton(open, modifier.heightIn(min = 48.dp)) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RemoteIcon(R.drawable.shortcut_add, litInk, 18.dp)
            KeyLabel(stringResource(R.string.label_add_shortcut), color = litInk)
        }
    }
}

/** Removing the box first shows where shortcuts can still be added. */
@Composable
private fun AddShortcutOffer(pins: RemotePinsModel) {
    val navigate = LocalRemoteNavigation.current
    var leaving by rememberSaveable { mutableStateOf(false) }
    if (!leaving) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AddShortcutButton(Modifier.weight(1f)) { navigate("apps") }
            IconButton(onClick = { leaving = true }) {
                Icon(
                    painterResource(R.drawable.remote_close),
                    stringResource(R.string.add_box_remove),
                    Modifier.size(18.dp),
                )
            }
        }
        return
    }
    SettingsPanel {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            RemoteIcon(R.drawable.remote_apps, litInk)
            StatusMessage(stringResource(R.string.add_box_where), Modifier.weight(1f))
        }
        Row(Modifier.align(Alignment.End)) {
            TextButton(onClick = { leaving = false }) { Text(stringResource(R.string.add_box_keep)) }
            TextButton(onClick = pins::hideAdd) { Text(stringResource(R.string.add_box_confirm)) }
        }
    }
}

@Composable
private fun RenamePin(pins: RemotePinsModel, index: Int) {
    val pin = pins.buttons.pins.getOrNull(index) ?: return
    val navigate = LocalRemoteNavigation.current
    val custom = pins.buttons.custom.find { it.id == pin.app }
    AlertDialog(
        onDismissRequest = pins::closeName,
        title = { Text(stringResource(R.string.edit_name, pin.label)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    pins.label,
                    pins::label,
                    singleLine = true,
                    label = { Text(stringResource(R.string.label_name_on_remote)) },
                    isError = pins.labelError != null,
                )
                pins.labelError?.let { StatusMessage(it.text()) }
                if (custom != null)
                    TextButton(
                        onClick = {
                            pins.closeName()
                            navigate(if (custom.jellyfin) "jellyfin/edit/${custom.id}" else "apps/edit/${custom.id}")
                        }
                    ) {
                        Text(stringResource(R.string.edit_shortcut))
                    }
            }
        },
        confirmButton = { TextButton(onClick = pins::saveName) { Text(stringResource(R.string.label_save)) } },
        dismissButton = { TextButton(onClick = pins::closeName) { Text(stringResource(R.string.label_cancel)) } },
    )
}

/** Covers the input display while the buttons are edited, so nothing below it moves. */
@Composable
internal fun PinEditBar(pins: RemotePinsModel, modifier: Modifier) {
    SidesRow(
        // The keys behind this bar must not receive a tap that misses Done.
        modifier.pointerInput(Unit) { detectTapGestures {} },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsNote(stringResource(R.string.pins_drag))
        Button(onClick = pins::finishEditing) { Text(stringResource(R.string.label_done)) }
    }
}

/** Center the artwork and label together, shifting only as far as needed to clear the corner tag. */
private fun Modifier.pinContent() = layout { row, constraints ->
    val end = minOf(shortcutBadgeWidth.roundToPx(), constraints.maxWidth)
    val content = row.measure(constraints.offset(horizontal = -end))
    val start = (constraints.maxWidth - end - content.width).coerceIn(0, end)
    layout(start + content.width + end, content.height) { content.placeRelative(start, 0) }
}

/** Grow into the label's unused width without changing the grid or wrapping another line. */
@Composable
private fun Modifier.pinIcon(label: String, opening: Boolean): Modifier {
    val measurer = rememberTextMeasurer()
    val style = keyLabelStyle()
    return padding(end = iconGap)
        .layout { image, constraints ->
            val minimum = minIcon.roundToPx()
            val available = constraints.maxWidth - minimum
            // Intrinsic row sizing and the transient opening message keep the original reservation.
            val extra =
                if (!constraints.hasBoundedWidth || available <= 0 || opening) 0
                else {
                    val text = measurer.measure(label, style, constraints = Constraints(maxWidth = available))
                    val widest = (0 until text.lineCount).maxOf { text.getLineRight(it) - text.getLineLeft(it) }
                    (available - ceil(widest).toInt()).coerceAtLeast(0)
                }
            val size = minOf(minimum + extra, maxIcon.roundToPx(), constraints.maxWidth, constraints.maxHeight)
            val icon = image.measure(Constraints.fixed(size, size))
            layout(size, size) { icon.placeRelative(0, 0) }
        }
        .clip(RoundedCornerShape(4.dp))
}

@Composable
private fun PinKey(
    pin: PinnedShortcut,
    pins: RemotePinsModel,
    model: DeviceRemoteModel,
    active: Boolean,
    modifier: Modifier,
    click: () -> Unit,
) {
    val custom = pins.buttons.custom.find { it.id == pin.app }
    val destination = pins.buttons.destination(pin.app)
    val onPhone = destination == ShortcutDestination.PHONE
    val opening = model.launching == pin.app
    val notice = if (pins.editing) null else destination.launchNotice(pin.app, pins)
    val description = pins.buttons.openLabel(pin.app, pin.label).text() + ", " +
        stringResource(pins.kind(pin.app).title)
    val tile = modifier.heightIn(min = 48.dp)
    ConsoleButton(
        click,
        if (notice == null) tile.semantics { if (!onPhone) selected = active }
        else tile.clearAndSetSemantics {
            role = Role.Button
            disabled()
            contentDescription = "$description. $notice"
        },
        notice == null && (onPhone || model.launching == null),
        description = description.takeIf { notice == null },
        fill = if (active) litFill else keyFill,
    ) {
        // The grid uses intrinsic heights. Always measure the original label so the notice
        // cannot grow this row or move any key below it during a handover.
        val content = Modifier.pinContent().padding(pinPadding)
        Row(if (notice == null) content else content.alpha(0f), verticalAlignment = Alignment.CenterVertically) {
            if (active) SelectionCheck()
            else if (pin.app != CAST_APP_ID)
                AppIcon(
                    pin.app,
                    custom?.url,
                    Modifier.pinIcon(pin.label, opening),
                )
            if (opening)
                StatusMessage(stringResource(R.string.label_opening), Modifier.weight(1f))
            else KeyLabel(pin.label, Modifier.weight(1f, fill = active).clearAndSetSemantics {})
        }
        if (notice != null) Box(
            Modifier.matchParentSize().padding(horizontal = pinPadding).padding(end = shortcutBadgeWidth),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "${pin.label}\n$notice",
                Modifier.clearAndSetSemantics {},
                color = keyInk,
                style = keyLabelStyle().copy(lineHeight = 1.1.em),
                autoSize = TextAutoSize.StepBased(6.sp, KEY_LABEL_SP.sp, .5.sp),
            )
        }
        if (!pins.editing)
            ShortcutBadge(pins.kind(pin.app), Modifier.align(Alignment.TopEnd).padding(1.dp))
    }
}
