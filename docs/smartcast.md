# Lumo Remote and the local SmartCast API

Start with the [TV menu inventory](reference/tv.tsv), the [soundbar menu inventory](reference/soundbar.tsv)
or the [picture compatibility map](picture-compatibility.md). The inventories contain 254 TV entries
and 115 soundbar entries from tested firmware. The totals include folders, actions, status fields
and controls. They describe devices the project has observed. Other versions can expose different
paths, values and permissions.

The tab-separated files are searchable by menu path, label or type. A dash means the capture did
not provide that field. Choices and ranges come from menu metadata. The reference omits saved
values, network details, credentials, device identifiers and personal names. Lumo reads the TV or
soundbar when you open a menu. These files are documentation only and stay outside the APK.

## Why a control can be unavailable

A TV can list three Color Space choices and show Auto while it disables edits. Similarly, Full UHD
Color can be on while its switch is unavailable. A stored value, a list of possible values and
permission to change the value answer different questions.

1. The static menu lists field names, types, choices and limits.
2. The dynamic menu adds current values and flags. Lumo joins the responses by `CNAME` and gives
   live fields precedence. A static default alone cannot tell you the current state.
3. `ENABLED=FALSE` or `READONLY=TRUE` prevents a normal settings write. A field can also be
   marked `HIDDEN`. For HDMI ports, Lumo displays a known live UHD value as read-only when it
   cannot offer both choices. A port with no reported value can still be selected.
4. Before a menu change, Lumo checks the current leaf and validates the requested choice or range.
   A change uses its fresh `HASHVAL` and the device's `MODIFY` request. The client reads the
   result back. An acknowledgement alone does not confirm that a change took effect.
5. The TV can alter those flags when a signal, input or preset changes. Open the page again for
   a fresh reading. See [input and latency observations](picture-compatibility.md) for a measured
   example, including a display artifact at 4K.

[DeviceMenus](../app/src/main/java/app/lumoremote/DeviceMenus.kt) interprets the wire fields.
[SettingRules](../app/src/main/java/app/lumoremote/SettingRules.kt) validates entries and
[SettingActions](../app/src/main/java/app/lumoremote/SettingActions.kt) lists the actions Lumo
exposes. A menu item in the inventory does not grant permission to invoke it. Network setup,
pairing, mode edits, soundbar hotspot control and reset confirmations have dedicated handling.

## Transport and commands

Discovery uses `_viziocast._tcp.` for displays and soundbars. Soundbars can advertise device
type `dt=2` on port 9000 or identify their model through `_googlecast._tcp.`. Lumo listens for
both and combines results at the same address. The HTTPS ports Lumo checks are 7345 and 9000.
Paired traffic uses the saved certificate pin. A TV session sends its pairing
credential only to that TV. Never put pairing material, PINs or raw device reports in a bug report.

After a failed power or linked volume read, the open remote can look for a new address.
DeviceDiscovery checks the saved certificate, settings root and serial number without sending
pairing credentials. Some soundbars omit the serial from device info and expose it under Speaker
Information instead. A single match must also answer a power read for a soundbar or a paired
input-list read for a TV. The move preserves the device ID, volume links and settings backups.

| Purpose | Request or relative setting | Kotlin owner |
| --- | --- | --- |
| Confirm the device and settings root | GET `/state/device/deviceinfo` | DeviceDiscovery, DeviceSetup |
| Read a missing soundbar serial | Soundbar `system/system_information/speaker_information/serial_number` | DeviceDiscovery |
| Start, complete or cancel a TV challenge | PUT `/pairing/start`, `/pairing/pair`, `/pairing/cancel` | DeviceSetup |
| Read power | GET `/state/device/power_mode` | Device |
| Send button presses and live text | PUT `/key_command/` | DeviceKeys, SmartCastProtocol |
| Read menu metadata | GET `/menu_native/static/{root}/{path}` | DeviceMenus |
| Read settings or a leaf | GET `/menu_native/dynamic/{root}/{path}` | DeviceMenus |
| Change a writable setting or confirm an action | PUT the dynamic leaf using `MODIFY` or `ACTION` | DeviceMenus, SettingActions |
| Read the active app or launch an app | GET `/app/current`, PUT `/app/launch` | Shortcuts |
| List inputs, switch or check Full UHD Color | TV `devices/current_inputs`, `devices/current_input`, `devices/{port}/hdmi_color` | TvInputs |
| Read mode, change preset or save a custom mode | TV `picture/picture_mode`, `picture/picture_mode_edit` | PictureModes |
| Get resolution, refresh rate and HDR | TV `system/system_information/tv_information` | DeviceMenus |
| Read paired mobile devices | TV `system/mobile_devices` | DeviceMenus |
| Read or apply TV privacy choices | TV `system/reset_and_admin` and its `advertising` submenu | PrivacyControls |
| Return from SmartCast to a saved input | TV `devices/current_inputs`, `devices/current_input` | TvHome, TvInputs |
| Check whether TV apps require a terms review | TV `cast/tos_accepted` (read only) | TvAppAccess |
| Choose standby behavior | TV `system/power_mode` | DeviceSetup, DeviceMenus |
| Adjust soundbar audio and input | Soundbar `audio`, `input`, `input/current_input` | Soundbar, VolumeControls |
| Inspect or control setup Wi-Fi | Both `cast/soft_ap_status`, `cast/start_soft_ap`, `cast/stop_soft_ap` | DeviceWifi |
| Check link, scan and connect | Both `network` trees | DeviceWifi |

Use the `tv_settings` root for a TV and `audio_settings` for a soundbar. Paths in the
inventories are relative to those roots. The power status endpoint reports whether the device
is awake. The similarly named System setting chooses how a TV behaves in standby.

During TV setup, on TV privacy refresh and before launching apps, Lumo reads the dynamic
`cast/tos_accepted` value. TV privacy shows only the current answer, separate from the verified
privacy count. Confirmed acceptance and an available `system/reset_and_admin/factory_reset`
action let Lumo explain where the single reset control lives under **System → Reset & admin**.
A negative answer blocks app launches, including TV browser shortcuts and automatic Home,
for that pairing. An unavailable value leaves the last known restriction in place. Lumo does
not write this field. The recorded menu has no separate command for withdrawing acceptance.
The setup guide sends the TV's Home and Menu keys only when requested.

On tested firmware, privacy readings changed after the terms were accepted. The values saved at
pairing describe setup only. Opening or refreshing **TV privacy** reads Viewing Data, Limit Ad
Tracking and Ad Replacement again. Checking the terms sends no privacy writes.

When testing a TV browser launch, `/app/current` can report the requested URL before the page
finishes loading. Wait for the sign-in screen or the library on the TV before restoring its
previous input. A successful API check from the phone verifies only the phone’s server access.

When terms are pending or the local app switch is off, the Home input can replace the Home app.
Lumo saves the source ID with the TV. The monitor checks the active input even if the SmartCast
agreement screen appears before a foreground app is reported. Before an automatic return, it
checks that the TV is awake, SmartCast is still selected, the destination is enabled and the
pairing and Home choice still match. Opening the terms guide pauses both Home actions for that
TV. Neither the input choice nor a return changes Full UHD Color.

An input can also be chosen as Home while TV apps are allowed. Lumo saves `home_prefers_input`
with the TV beside the source ID, and the input then takes the place of the Home app on that TV.
The automatic return is narrower in this case: it runs only when `/app/current` reports
SmartCast's own Home screen, so launched apps stay open, and it waits for a launch in progress.
Choosing an app or SmartCast Home clears the flag and keeps the source ID for a later
restriction.

Soundbar inputs use `T_DEVICE_V1` at `input/{port}`. The original `NAME` selects the source.
The optional `VALUE.NAME` labels it on the remote. A rename reads the port’s own hash,
preserves its `VALUE.METADATA`, writes just that port and checks the returned name.
Clearing the name restores the original label. This was verified on an inactive input
without switching the active source.

`SettingsBackups` verifies the selected device and reads only the relevant menu tree.
`SettingsArchive` keeps the original TV file and an independent soundbar file. Each device has
its own automatic backup preference. Older files supply the initial choice for that device type.
A soundbar's settings apply across its inputs. Only supported tuning, input names and specific system preferences
are eligible. An empty input name is a restorable value. When a soundbar omits its model
from device info, Lumo can use an explicit model attribute from its LAN advertisement
after verifying the paired certificate and serial. A display name cannot identify the model.

The recorded soundbar menu has no LED brightness or light switch. Its `system/eco_power`
preference is independent of the TV's standby policy and power indicator.

The TV's Power button uses the selected TV's volume destination. When a bar is linked,
Lumo sends the TV's explicit power key first. After acknowledgment it checks the bar, skips
a matching state and uses the corresponding discrete key if needed. The soundbar remote
commands only its own bar. A bar can report awake for about 35 seconds after accepting
standby. Lumo allows 48 seconds for that transition and defers a linked wake during it.
The app never rewrites Eco Power as part of a power request.

The **Network** page reads `cast/soft_ap_status` even on Ethernet. Internet connectivity
does not indicate whether the setup broadcast is active. Only a known On or Off state
and a supported, writable action enable the button. After confirmation, Lumo rechecks
the state, uses the action's current hash and value if needed, then verifies the broadcast.
The generic Cast menu omits these fields. Network details combine repeated address fields
from the network, manual setup and system information trees.

During Wi-Fi setup, Lumo reads `connection_type`, `connection_status` and, when applicable,
`current_ssid_name`. It brackets a scan with `start_ap_search` and `stop_ap_search`, and reads
`wireless_access_points`. Joining uses the selected `current_access_point` and the transient
`set_wifi_password` field. A network transition can interrupt the reply. Setup verifies the
device again on the home network.

## Remote key map

A key uses a `KEYLIST` entry with `ACTION` set to `KEYPRESS` and the pair below. Direction refers
to the TV, even on a phone using a right-to-left language. The source of truth is
[SmartCastProtocol.kt](../app/src/main/java/app/lumoremote/SmartCastProtocol.kt).
[DeviceKeys.kt](../app/src/main/java/app/lumoremote/DeviceKeys.kt) validates the target and batches
up to 16 text events per request. Live text accepts up to 200 printable ASCII characters per edit.

| Controls | Code set | Codes in the same order |
| --- | --- | --- |
| Backspace, subchannel dash, digits 0–9 | 0 | 8, 45, 48–57 |
| Printable text | 0 | 32–126 |
| Seek forward, seek back, pause, play | 2 | 0, 1, 2, 3 |
| Up, down, left, right, OK | 3 | 8, 0, 1, 7, 2 |
| Back, Home, Menu, Info | 4 | 0, 15, 8, 6 |
| Volume up, volume down, mute | 5 | 1, 0, 4 |
| Channel up, channel down, previous channel | 8 | 1, 0, 2 |
| Exit | 9 | 0 |
| Power off, power on | 11 | 0, 1 |

The [SmartCast key map](https://github.com/raman325/pyvizio/blob/master/pyvizio/const.py) has
separate Play and Pause commands. Lumo switches the button after each tap and sends Back for
the square button. A TV app may handle Back as navigation. No TV Stop code is assumed.

Lumo shows playback only when one selected input identifies SmartCast. The last reported app
can remain visible to the API on HDMI. In a TV app, a tap sends one seek key. Holding repeats
that key every 450 ms while the TV responds. Each hold allows one outstanding key at a time.
Release cancels any unsent repeat and leaves playback to the TV app. Only tapping Play sends Play.

For an active Jellyfin player Lumo uses the server’s
[PlayPause, Stop and Seek commands](https://github.com/jellyfin/jellyfin/blob/master/MediaBrowser.Model/Session/PlaystateCommand.cs).
It checks the foreground page, player session and media item before sending a command.

The All devices remote starts hidden. A named group stores local pairing IDs, so a change of
network address leaves membership intact. Before sending volume up, volume down, standby or
wake, Lumo checks the selected group and its members against the saved roster. Each member
receives its own key once. The TV's audio assignment does not add a soundbar to a group.
If the selected group disappears, Lumo returns to an individual remote.

Soundbar mute uses
`audio/mute` with a known destination state. TV volume and mute use keys. The TV's reported
volume can be read-only. An available soundbar can still receive volume commands in TV standby.
The soundbar's TV remote option concerns physical remote compatibility. Use Lumo's per-TV volume
setting to choose where network commands go.

## References and limits

The menu inventory and comparisons are based on device responses. The
[community SmartCast settings reference](https://github.com/exiva/Vizio_SmartCast_API#display-settings)
also describes the fields returned by the dynamic API. Membership in a list of choices does not
establish that a combination works. The test results distinguish observed availability, verified
changes and visible problems.
