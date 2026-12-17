/**
 * Shows keyed app, shortcut and pin rows on the UI thread. Dragging uses the measured list rows.
 * The ViewModel owns pin changes and launch requests. No I/O, persistence or retries happen here.
 */
package app.lumoremote

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.abs

@Composable
internal fun AppLaunch(
    model: AppsModel,
    id: String,
    name: String,
    tvReady: Boolean,
    modifier: Modifier = Modifier,
    setup: Boolean = false,
    fromPins: Boolean = false,
    action: () -> Unit,
) {
    val resources = LocalResources.current
    val custom = model.buttons.custom.find { it.id == id }
    val destination = model.buttons.destination(id)
    val phone = destination == ShortcutDestination.PHONE
    val showBadge = fromPins || id == CAST_APP_ID || custom != null || model.query.isNotBlank() && !setup
    val current = model.active == id
    val pending = model.launching == id
    val enabled =
        !model.saving &&
            (custom == null || custom.addressError() == null) &&
            (phone || setup || tvReady && model.launching == null)
    val description =
        when {
            setup -> stringResource(R.string.label_set_up_jellyfin)
            else -> model.buttons.openLabel(id, name).text()
        }
    Surface(
        onClick = action,
        modifier =
            modifier.focusRing().semantics {
                contentDescription = description
                if (current) stateDescription = resources.getString(R.string.running_on_tv)
            },
        shape = keyShape,
        enabled = enabled,
        color = if (current) litFill else controlFill,
        contentColor = if (enabled) keyInk else MaterialTheme.colorScheme.onSurfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Box {
            Row(
                Modifier.fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .padding(end = if (showBadge) shortcutBadgeWidth else 0.dp)
                    .padding(9.dp, 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                if (current) SelectionCheck()
                if (id != jellyfinListing.id && id != CAST_APP_ID) AppIcon(id, custom?.url ?: model.listing?.fetched)
                if (pending)
                    StatusMessage(stringResource(R.string.opening_app, name), Modifier.weight(1f))
                else
                    Text(
                        name,
                        Modifier.weight(1f).clearAndSetSemantics {},
                        fontWeight = FontWeight.SemiBold,
                    )
            }
            if (showBadge) ShortcutBadge(destination, Modifier.align(Alignment.TopEnd).padding(1.dp))
        }
    }
}

@Composable
internal fun PinButton(model: AppsModel, id: String, name: String, action: () -> Unit) {
    val resources = LocalResources.current
    val pinned = model.buttons.pins.any { it.app == id }
    Box(
        Modifier.heightIn(min = 50.dp)
            .widthIn(min = 70.dp)
            .clip(keyShape)
            .background(if (pinned) litFill else controlFill)
            .border(1.dp, MaterialTheme.colorScheme.outline, keyShape)
            .focusRing()
            .toggleable(pinned, !model.saving, Role.Checkbox) { action() }
            .semantics {
                contentDescription =
                    if (pinned) resources.getString(R.string.unpin_name, name)
                    else resources.getString(R.string.pin_name_to_remote, name)
            }
            .padding(9.dp, 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (pinned) stringResource(R.string.unpin) else stringResource(R.string.pin_app),
            Modifier.clearAndSetSemantics {},
            color = if (pinned) litInk else keyInk,
        )
    }
}

@Composable
internal fun LaunchAndPin(
    model: AppsModel,
    id: String,
    name: String,
    tvReady: Boolean,
    open: () -> Unit,
    pin: () -> Unit,
    server: Boolean = false,
) {
    val multiple = server && model.servers.size > 1
    val action: @Composable () -> Unit = {
        if (multiple)
            SettingsButton(stringResource(R.string.label_manage_pins), pin, enabled = !model.saving)
        else PinButton(model, id, name, pin)
    }
    if (LocalDensity.current.fontScale > 1.4f || multiple) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AppLaunch(
                model,
                id,
                name,
                tvReady,
                Modifier.fillMaxWidth(),
                server && model.servers.isEmpty(),
                action = open,
            )
            action()
        }
    } else
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppLaunch(
                model,
                id,
                name,
                tvReady,
                Modifier.weight(1f),
                server && model.servers.isEmpty(),
                action = open,
            )
            action()
        }
}

@Composable
internal fun PinRow(
    model: AppsModel,
    index: Int,
    list: LazyListState,
    tvReady: Boolean,
    destination: Int?,
    showDestination: (Int?) -> Unit,
    web: WebsiteActions,
) {
    val pin = model.buttons.pins[index]
    val enabled = !model.saving
    val bottom = model.buttons.pins.lastIndex
    val highlight = if (index == destination) Modifier.border(2.dp, litInk, keyShape) else Modifier
    Column(highlight, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (model.reorder) {
                Box(
                    Modifier.size(48.dp)
                        .clip(keyShape)
                        .background(controlFill)
                        .pointerInput(pin.app, enabled, index) {
                            if (!enabled) return@pointerInput
                            var y = 0f
                            var selected = index
                            detectDragGesturesAfterLongPress(
                                onDragStart = { start ->
                                    val row =
                                        list.layoutInfo.visibleItemsInfo.find {
                                            it.index == index + 1
                                        }
                                    y = (row?.offset ?: 0) + start.y
                                    showDestination(index)
                                },
                                onDragCancel = { showDestination(null) },
                                onDragEnd = {
                                    showDestination(null)
                                    model.move(index, selected)
                                },
                            ) { change, delta ->
                                change.consume()
                                y += delta.y
                                val closest =
                                    list.layoutInfo.visibleItemsInfo
                                        .filter { it.index in 1..bottom + 1 }
                                        .minByOrNull { abs(y - (it.offset + it.size / 2f)) }
                                selected = closest?.index?.minus(1) ?: index
                                showDestination(selected)
                            }
                        }
                        .clearAndSetSemantics {},
                    contentAlignment = Alignment.Center,
                ) {
                    Text("≡")
                }
                Text("${index + 1} · ${pin.label}", Modifier.weight(1f))
            } else {
                AppLaunch(model, pin.app, pin.label, tvReady, Modifier.weight(1f), fromPins = true) {
                    model.open(pin.app, pin.label, web)
                }
                SettingsButton(
                    stringResource(R.string.label_edit),
                    { model.rename(index) },
                    enabled = enabled,
                    description = stringResource(R.string.edit_pin_name, pin.label),
                )
            }
        }
        if (model.reorder) {
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                for (up in listOf(true, false)) {
                    val target = if (up) index - 1 else index + 1
                    SettingsButton(
                        if (up) stringResource(R.string.label_move_up)
                        else stringResource(R.string.label_move_down),
                        { model.move(index, target) },
                        Modifier.weight(1f),
                        enabled && target in 0..bottom,
                        description =
                            stringResource(
                                if (up) R.string.move_pin_up else R.string.move_pin_down,
                                pin.label,
                            ),
                    )
                }
            }
        }
    }
}
