/**
 * Shows one device's power options, reached by holding its Power button or from Settings: turning on
 * when Lumo opens, linked devices and per-TV permission for Samsung wake broadcasts.
 * The draft stays in memory on the main thread. RemoteShellModel saves each choice on its worker
 * and reports errors. The page sends nothing to a device, so it also works in standby or offline.
 * Bluetooth temporarily disables linked power.
 */
package app.lumoremote

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType

@Composable
internal fun PowerScreen(
    roster: DeviceRoster,
    device: RemoteDevice,
    shell: RemoteShellModel,
    backLabel: String,
    back: () -> Unit,
) {
    val tv = device.kind == "tv"
    val needsAddress = device.samsungWake == SamsungWake.MISSING
    NativeSettingsPage(stringResource(R.string.power_options), back, backLabel = backLabel) {
        StatusMessage(shell.message)
        DirectoryGroup(roster.label(device)) {
            if (device.samsungWake != null && !needsAddress) {
                PreferenceSwitch(
                    stringResource(R.string.samsung_wake_allow),
                    stringResource(R.string.samsung_wake_notice),
                    device.wakeAllowed,
                    !shell.switching,
                ) { shell.setWakeAllowed(device.id, it) }
            }
            PreferenceSwitch(
                stringResource(R.string.power_on_open),
                stringResource(
                    when {
                        needsAddress -> R.string.samsung_wake_needed
                        device.samsungWake != null && !device.wakeAllowed -> R.string.samsung_wake_off
                        tv -> R.string.power_on_open_tv
                        else -> R.string.power_on_open_bar
                    }
                ),
                device.powerOnOpen,
                !shell.switching && device.canEditPowerOnOpen,
            ) { shell.setPowerOnOpen(device.id, it) }
        }
        if (needsAddress || device.samsungWake == SamsungWake.ENTERED) WakeAddress(device, shell)
        DirectoryGroup(stringResource(R.string.power_linked)) {
            val bluetooth = LocalTvBluetooth.current
            val others = roster.devices.filter { it.kind != device.kind }
            if (others.isEmpty())
                SettingsNote(stringResource(if (tv) R.string.power_no_bar else R.string.power_no_tv))
            for (other in others) PreferenceSwitch(
                roster.label(other),
                if (bluetooth) stringResource(R.string.bluetooth_needs_wifi)
                else stringResource(if (tv) R.string.power_link_bar else R.string.power_link_tv),
                other.id in device.powerWith,
                !bluetooth && !shell.switching,
            ) { shell.setPowerPartner(device.id, other.id, it) }
        }
        SettingsNote(stringResource(if (device.smartCast) R.string.power_reach else R.string.samsung_power_reach))
    }
}

@Composable
private fun WakeAddress(device: RemoteDevice, shell: RemoteShellModel) {
    var draft by remember(device.id, device.samsungWake) { mutableStateOf("") }
    val saved = device.samsungWake == SamsungWake.ENTERED
    val valid = shell.validWakeAddress(draft)
    DirectoryGroup(stringResource(R.string.samsung_wake_address)) {
        SettingsNote(stringResource(if (saved) R.string.samsung_wake_saved else R.string.samsung_wake_help))
        if (!saved) SettingsNote(stringResource(R.string.samsung_wake_notice))
        OutlinedTextField(
            value = draft,
            onValueChange = { if (it.length <= 32) draft = it },
            modifier = Modifier.fillMaxWidth(),
            enabled = !shell.switching,
            label = { Text(stringResource(R.string.mac_address_label)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
            isError = draft.isNotEmpty() && !valid,
            singleLine = true,
        )
        if (draft.isNotEmpty() && !valid) StatusMessage(stringResource(R.string.samsung_invalid_mac))
        SettingsButton(
            stringResource(if (saved) R.string.samsung_wake_replace else R.string.samsung_wake_save),
            { shell.setWakeAddress(device.id, draft) { draft = "" } },
            enabled = !shell.switching && valid,
        )
        if (saved) SettingsButton(
            stringResource(R.string.samsung_wake_forget),
            { shell.setWakeAddress(device.id, null) { draft = "" } },
            enabled = !shell.switching,
        )
    }
}
