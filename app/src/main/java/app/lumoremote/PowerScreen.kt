/**
 * Shows one device's power options, reached by holding its Power button or from Settings: turning on
 * when Lumo opens, and the devices its Power button also controls. Main thread only. RemoteShellModel
 * saves each choice on its worker and reports errors. The page sends nothing to a device, so it also
 * works while the device is off or unreachable. Bluetooth temporarily disables linked power.
 */
package app.lumoremote

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

@Composable
internal fun PowerScreen(
    roster: DeviceRoster,
    device: RemoteDevice,
    shell: RemoteShellModel,
    backLabel: String,
    back: () -> Unit,
) {
    val tv = device.kind == "tv"
    NativeSettingsPage(stringResource(R.string.power_options), back, backLabel = backLabel) {
        StatusMessage(shell.message)
        DirectoryGroup(roster.label(device)) {
            PreferenceSwitch(
                stringResource(R.string.power_on_open),
                stringResource(if (tv) R.string.power_on_open_tv else R.string.power_on_open_bar),
                device.powerOnOpen,
                !shell.switching,
            ) { shell.setPowerOnOpen(device.id, it) }
        }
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
