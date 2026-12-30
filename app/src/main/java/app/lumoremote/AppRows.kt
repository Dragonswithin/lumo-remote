/**
 * Shows an app or shortcut with its open and pin controls on the UI thread. The ViewModel owns pin
 * changes and launch requests. No I/O, persistence or retries happen here.
 */
package app.lumoremote

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun ShortcutDestination.launchNotice(id: String, model: AppListModel): String? {
    if (this == ShortcutDestination.CAST && LocalTvBluetooth.current)
        return stringResource(R.string.bluetooth_needs_wifi)
    val list = model.installedApps
    if (this != ShortcutDestination.TV || !LocalLumoTv.current && list?.lumo != true) return null
    if (!isLumoAppId(id)) return stringResource(R.string.website_not_on_lumo)
    if (list?.lumo != true) return stringResource(
        if (model.listIssue != null) R.string.app_list_partial else R.string.label_loading_apps
    )
    return list.pinProblem(id)?.text()
}

@Composable
internal fun AppLaunch(
    model: AppsModel,
    id: String,
    name: String,
    tvReady: Boolean,
    modifier: Modifier = Modifier,
    setup: Boolean = false,
    action: () -> Unit,
) {
    val resources = LocalResources.current
    val custom = model.buttons.custom.find { it.id == id }
    val destination = model.buttons.destination(id)
    val phone = destination == ShortcutDestination.PHONE
    val notice = destination.launchNotice(id, model)
    val current = model.active == id
    val pending = model.launching == id
    val enabled =
        notice == null && !model.saving &&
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
                if (notice != null) stateDescription = notice
                else if (current) stateDescription = resources.getString(R.string.running_on_tv)
            },
        shape = keyShape,
        enabled = enabled,
        color = if (current) litFill else controlFill,
        contentColor = if (enabled) keyInk else MaterialTheme.colorScheme.onSurfaceVariant,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(9.dp, 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            if (current) SelectionCheck()
            if (id != jellyfinListing.id && id != CAST_APP_ID) AppIcon(id, custom?.url)
            if (pending)
                StatusMessage(stringResource(R.string.opening_app, name), Modifier.weight(1f))
            else
                Text(
                    if (notice == null) name else stringResource(R.string.label_with_detail, name, notice),
                    Modifier.weight(1f).clearAndSetSemantics {},
                    fontWeight = FontWeight.SemiBold,
                )
        }
    }
}

@Composable
internal fun PinButton(model: AppsModel, id: String, name: String, action: () -> Unit) {
    val resources = LocalResources.current
    val pinned = model.buttons.pins.any { it.app == id }
    if (!pinned && model.buttons.destination(id) == ShortcutDestination.TV &&
        (LocalLumoTv.current || model.installedApps?.lumo == true) &&
        model.installedApps?.offered?.none { it.id == id } != false
    ) return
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
