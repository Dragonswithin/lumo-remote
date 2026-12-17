# Where to find each setting

Choose the remote for the device you want to change. Each TV and soundbar keeps its own settings. If two paired devices have the same model name, Lumo adds the network address to the name so you can tell them apart.

## TV

| To change | Open on the TV remote |
| --- | --- |
| Power Mode, power indicator, language and HDMI-CEC | Hold **Menu** → **System** |
| TV display name | Hold **Menu** → **System → Display Name**. Some TVs offer it under **Cast Settings → Cast Device Name** instead. |
| Device information or paired mobile devices on the TV | Hold **Menu** → **System** → the corresponding menu |
| Factory reset and the option to save a copy first | Hold **Menu** → **System** → **Reset & admin** |
| Wi-Fi access point, network details or home Wi-Fi | Hold **Menu** → **Network** |
| Google privacy opt-in, TV setup guide and receiver check | Hold **Menu** → [**Cast Settings**](../README.md#check-google-cast-after-tv-setup) |
| Closed captions | Hold **Menu** → **Closed Captions** |
| Auto Power Off when there is no signal | Hold **Menu** → **Timers** |
| Sleep countdown or screen off | Tap the moon or screen icon on the remote |
| Picture presets, adjustments, size, position and calibration | Hold **PIC** |
| Color tuner reset | Hold **PIC** → **Calibration**. Check the warning before confirming. |
| TV speakers, sound processing and equalizer | Hold a TV volume button or **Mute** |
| Which devices respond to TV volume, mute and Power | Hold the volume meter or its TV, soundbar or chain-link icon. On narrow screens, hold the volume readout. |
| Input names and visibility | Hold **Current input** |
| HDMI signal | The **Current input** display shows the detected resolution, refresh rate and HDR or SDR when available. |
| Full UHD Color | Hold **Current input** → choose the HDMI port → **Full UHD Color** if the TV offers it. |
| TV privacy, channel buttons and backups | Open **Settings** on this TV’s remote |
| Reset the advertising ID | **Settings → TV privacy → Reset advertising ID**. Applying private settings leaves the ID alone. |
| Allow TV apps, Home app or Home input | Open **Apps** on this TV’s remote |
| Pin order and button names | **Apps → On the Remote** |

The volume destination also selects at most one soundbar for the TV's Power button. With **TV** selected, only the TV receives the command. **Soundbar** and **Both** use the assigned bar. Lumo can control power over the network even when audio travels through an optical cable. Switching the screen off leaves sound playing.

Hold a volume button and choose **Tuning** for the TV equalizer. Switching the built-in speakers off can change what you hear. The TV can still allow adjustments to individual bands, balance and audio processing.

To rename a port, hold **Current input**. Open **Name Input** or choose the individual port. Lumo uses the individual port when the shared list leaves that name out or disables it. Editing a name or adjusting picture size and position leaves the active input alone.

If a picture control is dimmed, check the note below it. Use **Check availability** after changing the source, preset or signal. Some TVs lock motion and noise processing while Game Low Latency is on. Read the [4K RGB display warning](picture-compatibility.md#known-display-problem) before changing latency. Lumo never switches sources or changes the preset to unlock another setting.

### Google Cast

| [Cast settings](screenshots/cast-setup.png) | [Confirm on one TV](screenshots/cast-consent.png) | [TV setup controls](screenshots/cast-review.png) |
| --- | --- | --- |
| ![Cast settings with Google privacy opt-in off and the TV’s terms accepted](screenshots/cast-setup.png) | ![Selected TV, sharing warning and an unchecked policy acknowledgment](screenshots/cast-consent.png) | ![TV setup guide with Menu, navigation keys and Check again](screenshots/cast-review.png) |

These screenshots show a simulated TV on Android 17. **Review Google’s Privacy Policy** opens the phone browser. Returning to Cast Settings lets you [confirm an opt-in for that TV](../README.md#check-google-cast-after-tv-setup) if the TV supports it. Opting in may share data with Google and may not fix Cast. Lumo can’t undo it.

**Check Cast connection** asks the selected video receiver for its status, even if Android’s display picker only lists speakers. **Review Cast setup on TV** opens the guide on your phone. Only tapping **Show SmartCast** sends the TV’s Home key.

## Soundbar

| To change | Open on the soundbar remote |
| --- | --- |
| Equalizer, bass, treble and subwoofer level | **Soundbar tuning** |
| Surround and volume leveling | Use the remote’s switches for On/Off. If the bar offers more modes, select one in **Soundbar tuning**. |
| Sleep and current input | Use the controls on the remote |
| Port names | Hold **Current input**, then choose **Rename** |
| Wi-Fi access point, network details or home Wi-Fi | **Soundbar settings → Network** |
| Bluetooth pairing | **Soundbar settings** |
| Cast Device Name and Cast Receiver Name | **Soundbar settings → Cast Settings**. These can have different values. |
| Eco Power, TV remote compatibility, system information or factory reset | **Soundbar settings → System** |
| Backups | **Settings → Soundbar settings backups** |

**Soundbar settings** is directly below **Soundbar tuning**. Power on the soundbar remote controls that bar alone. It can take several seconds to reach standby. Tap Power again once **Standby** appears to wake it.

**Vol +** and **Vol −** use the bar’s volume keys even if the bar reports the absolute volume as read-only. On some models these keys can also wake the bar from standby. Changing a device or receiver name leaves the phone’s pairing, group membership and volume assignment in place.

| [TV audio with speakers off](screenshots/tv-audio.png) | [Soundbar with multiple surround modes](screenshots/soundbar-tuning.png) |
| --- | --- |
| ![TV audio showing Tuning, Surround sound and Balance while the speakers are off](screenshots/tv-audio.png) | ![Soundbar tuning with Equalizer, Bass, Treble, Subwoofer and Surround mode](screenshots/soundbar-tuning.png) |

These Android 17 examples use a simulated TV and soundbar. Your model can offer different adjustments.

## Wi-Fi and saved copies

| [TV setup Wi-Fi](screenshots/tv-network.png) | [Soundbar setup Wi-Fi](screenshots/soundbar-network.png) |
| --- | --- |
| ![TV access point and network controls](screenshots/tv-network.png) | ![Soundbar access point and network controls](screenshots/soundbar-network.png) |

These Android 17 screenshots use simulated devices. The setup access point is the temporary Wi-Fi network a device broadcasts. A blocked internet connection or active Ethernet link alone cannot tell you whether that broadcast is running. Choose **Turn off access point** and confirm to send one stop request. **Change Wi-Fi network** moves the device to another home network.

While **Network** is visible, Lumo checks the device’s own reports. It distinguishes a stop that never took effect from a network that came back on. If a TV continues to report **On**, a permanent shutdown may be unavailable. Lumo leaves the Wi-Fi radio, saved networks and Ethernet settings untouched. It never sends repeated stop commands in the background.

### Network details

Open the selected TV or soundbar’s **Network → Network details**. The available options depend on its firmware.

- **Test Connection** asks the device to run its own network test. Confirm to start it. Use **Refresh** if results are still pending. A device with internet access blocked can still respond to Lumo on the home network.
- **IP settings** appears when the device supplies a complete, editable network form. **Automatic (DHCP)** lets the router assign the address. For **Manual**, check your router for a free address on the same network, then enter the address, subnet mask, gateway and any DNS servers. Lumo checks the format and can detect conflicts with this phone and other paired devices. It cannot see every address in use.
- **Review changes** shows the target device and the proposed values. **Edit** takes you back without sending anything. **Apply** sends the change once. It can disconnect the remote. Have the device’s own controls available before applying it. If confirmation fails, return to the remote and let it [find the device again](../README.md#when-a-tv-or-soundbar-changes-address) before trying anything else.

### Backups

**Save a copy now** is at the top of the selected device’s backup page. It becomes available after Lumo verifies that device on the local network. The automatic backup switch applies only to that unit. TV copies are separate for each input and picture mode name. A trailing asterisk marks a modified mode. Lumo reads only the active mode when backing up. Each soundbar has one set of preferences across its inputs. Old backups stay on your phone. A copy from another device of the same type and model can be reviewed and applied after confirmation. Other models have no restore button.

During a [picture restore](../README.md#back-up-or-restore-tv-settings), Lumo selects the saved mode by name on the current input. If that mode is missing, the review offers a starting preset when the TV supports creating a custom mode. Unchecking a required mode also unchecks its picture and calibration settings. Lumo skips those adjustments if it cannot select the saved mode.

Network configuration, device and receiver names, credentials, PINs and reset actions stay out of saved copies. Input labels are separate and can be backed up.

## Phone preferences

- **Settings → Paired devices** adds or removes a device on this phone.
- **Settings → App settings** contains Auto dim, dark-room brightness, Full screen, Background controls and About Lumo Remote. These affect the app on this phone.
- The app catalog, custom shortcut definitions and Jellyfin server connections stay on the phone. Each TV saves its own Home choice, pin order and button names. Removing a shared shortcut clears its references on every TV.

## Optional group remote

**Settings → App settings → Show All devices remote** starts off. Turn it on with two or more paired devices. Select **All devices** in the remote picker and tap **Device groups** below the volume controls to create groups, change membership, rename or delete them. Each group can include TVs and soundbars. The same device can belong to multiple groups.

On **All devices**, use **Control group** to select the recipients. The remote lists the devices in the selected group and remembers the selection. Power and volume go to exactly those members, independently of the volume destination on each TV. An individual TV’s Power button still follows its audio assignment. See the [two-room example](../README.md#control-a-group-of-devices).

Group names and membership stay on the phone. Turning the switch off keeps your groups. Forgetting a paired device removes it from every group. A group with no remaining members disappears. Removing the selected group returns you to an individual remote.

## How placement is checked

The [TV inventory](reference/tv.tsv) has 254 paths and the [soundbar inventory](reference/soundbar.tsv) has 115. They include folders, information and unavailable actions. Each model can expose a different subset.

[SettingsPlacement](../app/src/main/java/app/lumoremote/SettingsPlacement.kt) assigns firmware items to screens while keeping the original device paths for reads and writes. It combines repeated network information, keeps a single network test action, and falls back to individual input names when a grouped name is missing. Backup reads use the original firmware paths.

[Placement tests](../app/src/test/java/app/lumoremote/SettingsPlacementTest.kt) decode both inventories. [Android 17 navigation checks](../tools/smoke/navigation.mjs) verify the visible destinations, the remaining long presses and that retired holds send no commands. [Soundbar checks](../tools/smoke/soundbarChecks.mjs) exercise linked power, slow standby, manual copies and selective restore against simulated devices.

The [control review](smartcast.md#tv-and-soundbar-control-review) records what the devices reported and which restrictions remain. [Android 17 control checks](../tools/smoke/controlChecks.mjs) verify changes, confirmations and cancellations with simulated devices.

[Group tests](../app/src/test/java/app/lumoremote/DeviceGroupsTest.kt) cover saved selections, stale membership and device removal. [Android 17 group checks](../tools/smoke/groupChecks.mjs) check the default, create and edit groups, then verify the actual commands received by each simulated device.
