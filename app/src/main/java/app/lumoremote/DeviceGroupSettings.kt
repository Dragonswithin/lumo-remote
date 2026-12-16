/**
 * Renders group membership on the main thread. A draft survives rotation. The shell commits
 * changes on DeviceStore's worker and leaves a failed edit open. No device commands run here.
 */
package app.lumoremote

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun DeviceGroupsScreen(roster: DeviceRoster, shell: RemoteShellModel, back: () -> Unit) {
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<DeviceGroup?>(null) }
    val original = roster.groups.find { it.id == editing }
    val close = {
        shell.dismiss()
        editing = null
    }
    val title = when {
        editing == null -> R.string.device_groups
        original == null -> R.string.create_group
        else -> R.string.edit_group
    }
    BackHandler(enabled = editing != null, onBack = close)
    NativeSettingsPage(
        stringResource(title),
        back = if (editing != null) close else back,
        backLabel = stringResource(if (editing == null) R.string.label_settings else R.string.device_groups),
    ) {
        StatusMessage(shell.message)
        if (editing != null) {
            GroupEditor(roster, shell, original, close)
            return@NativeSettingsPage
        }
        SettingsNote(stringResource(R.string.groups_help))
        SettingsButton(
            stringResource(R.string.create_group),
            { editing = "" },
            Modifier.fillMaxWidth(),
            enabled = !shell.switching,
            active = true,
        )
        for (group in roster.groups) {
            SettingsPanel {
                val members = roster.devices.filter { it.id in group.members }
                SettingsLink(
                    group.name,
                    { editing = group.id },
                    detail = members.joinToString { roster.label(it) },
                    enabled = !shell.switching,
                )
                TextButton(onClick = { removing = group }, enabled = !shell.switching) {
                    Text(stringResource(R.string.delete_group))
                }
            }
        }
    }
    removing?.let { group ->
        ConfirmAction(
            stringResource(R.string.delete_named_group, group.name),
            stringResource(R.string.delete_group_note),
            stringResource(R.string.delete_group),
            { removing = null },
            {
                removing = null
                shell.removeGroup(group)
            },
        )
    }
}

@Composable
private fun GroupEditor(
    roster: DeviceRoster,
    shell: RemoteShellModel,
    original: DeviceGroup?,
    close: () -> Unit,
) {
    var name by rememberSaveable(original?.id) { mutableStateOf(original?.name.orEmpty()) }
    var devices by rememberSaveable(original?.id) { mutableStateOf(original?.members.orEmpty().toList()) }
    val error = groupError(name, devices.toSet(), roster.groups.filterNot { it == original })
    val enabled = !shell.switching
    OutlinedTextField(
        value = name,
        onValueChange = { name = it },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.group_name)) },
        enabled = enabled,
        singleLine = true,
        isError = name.isNotEmpty() && error != null && error.id != R.string.group_empty,
    )
    SettingsNote(stringResource(R.string.group_members_help))
    for (device in roster.devices) {
        val selected = device.id in devices
        val kind = if (device.kind == "tv") R.string.device_tv else R.string.device_soundbar
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = 56.dp)
                .toggleable(selected, enabled, Role.Checkbox) {
                    devices = if (it) devices + device.id else devices - device.id
                }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(selected, null, enabled = enabled)
            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                Text(device.model, style = MaterialTheme.typography.titleMedium)
                SettingsNote("${stringResource(kind)} · ${device.host}")
            }
        }
    }
    error?.let { SettingsNote(it.text()) }
    SettingsButton(
        stringResource(R.string.save_group),
        { shell.editGroup(original, name, devices.toSet(), close) },
        Modifier.fillMaxWidth(),
        enabled = enabled && error == null,
        active = true,
    )
}
