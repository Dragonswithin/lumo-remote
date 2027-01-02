# SmartCast API reference

[Back to Lumo Remote](../README.md) · [Find a setting in the app](settings.md) · [Developer guide](development.md)

Use this reference to trace a button or setting from the Android app to the local SmartCast API.

- [Menu permissions](#why-a-control-can-be-unavailable) and [observations from a TV and soundbar](#tv-and-soundbar-control-review)
- [Discovery, pairing and command paths](#transport-and-commands)
- [TV terms and privacy](#tv-terms-and-privacy) and [Home behavior](#app-launches-and-home)
- [Soundbar inputs](#soundbar-inputs), [settings backups](#settings-backups) and [linked power](#linked-power)
- [Network settings](#network-settings) and [remote key codes](#remote-key-map)

## Menu inventories

The [TV inventory](reference/tv.tsv) contains 254 entries and the [soundbar inventory](reference/soundbar.tsv)
contains 115. These counts include folders, actions, status fields and controls on the tested firmware.
Other versions can expose different paths, values and permissions. See the
[picture comparison](picture-compatibility.md) for results by input and preset.

Search either table by menu path, label or type. A dash means the device omitted the field.
Choices and ranges come from menu metadata. The files exclude saved values, network details,
credentials, device identifiers and personal names. Tests use the inventories. The installed remote
reads the selected device when you open a menu.

## Why a control can be unavailable

A TV can report **Full UHD Color** as on and still lock the switch. It can list three Color Space
options while allowing no changes. Check the live value, the allowed choices and the permission
to edit separately.

1. The static menu lists field names, types, choices and limits.
2. The dynamic menu adds current values and flags. Lumo joins the responses by `CNAME` and gives
   live fields precedence. A static default alone cannot tell you the current state.
3. `ENABLED=FALSE` or `READONLY=TRUE` prevents a normal settings write. A field can also be
   marked `HIDDEN`. Hold **Current input** and choose a port to check its Full UHD Color value.
   Lumo omits the control if the TV reports no live value.
4. Before a menu change, Lumo checks the current leaf and validates the requested choice or range.
   A change uses its fresh `HASHVAL` and the device's `MODIFY` request. The client reads the
   result back. An acknowledgement alone does not confirm that a change took effect.
5. The TV can alter those flags when a signal, input or preset changes. Use **Check availability**
   on a picture page, **Refresh** in a menu or reopen the page to read them again.
   See [input and latency observations](picture-compatibility.md) for a measured
   example, including a display artifact at 4K.

### HDMI inputs and visibility

Lumo reads `VISIBLE` separately from `ENABLED` in `devices/current_inputs`. A false visibility
flag removes a port from the input picker and Home choices. Firmware that omits the flag keeps
the existing choices. The active input can still report its name and signal while hidden.

SmartCast can hide an HDMI port’s Full UHD Color switch while that port remains available.
Each visible HDMI port has one button. Selecting it sends only the input command, with the port's fixed
`CNAME` (`hdmi1`) as the value. Newer firmware refuses the `NAME` (`HDMI-1`). Firmware 11.0.120.1-1
accepts either, as [tests on two TV generations](https://github.com/openhab/openhab-addons/issues/21237)
show. The visible remote
reads the active HDMI signal separately from display information. It shows recognized resolution,
refresh rate and dynamic range values, and drops late replies after a source change. An unknown
signal leaves the input name and button usable. Signal detection never changes a port setting.

### How Lumo checks a change

[DeviceMenus](../app/src/main/java/app/lumoremote/DeviceMenus.kt) interprets the wire fields.
[SettingCapabilities](../app/src/main/java/app/lumoremote/SettingCapabilities.kt) checks the
available choices, numeric ranges, display names and structured results.
[SettingRules](../app/src/main/java/app/lumoremote/SettingRules.kt) validates entries and
[SettingActions](../app/src/main/java/app/lumoremote/SettingActions.kt) lists the actions Lumo
exposes. A menu item in the inventory does not grant permission to invoke it. Network setup,
pairing, mode edits, setup Wi-Fi and reset confirmations have dedicated handling.

## TV and soundbar control review

[SettingsPlacement](../app/src/main/java/app/lumoremote/SettingsPlacement.kt) assigns each control
to an app screen while preserving the original paths. The [placement tests](../app/src/test/java/app/lumoremote/SettingsPlacementTest.kt) check
the 89 TV and 15 soundbar list or level paths outside Cast, network and system status.
They verify one route for each of 103 controls, exclude the TV’s picture mode lock
and classify all 36 firmware action paths across
the two inventories. The [settings guide](settings.md) shows where to find each group.

In a read-only check through an Android 17 phone, the paired TV reported 252 of 254
reference paths and the soundbar reported 113 of 115. The check deliberately skipped the
hidden Wi-Fi name and password fields on both. It compared the menu flags with individual
controls where availability was unclear. These observations describe one configuration.
The write and cancellation checks used simulated devices.

| Area | What the device reported and how Lumo handles it |
| --- | --- |
| TV audio | The equalizer folder was inactive. Its five bands and Audio Mode each advertised a live writable control. **Tuning** checks each one. Turning the speakers off also leaves the other advertised audio choices accessible. |
| TV captions and geometry | Closed Captions and ten size or position folders were inactive. The caption switch and 20 individual geometry fields still reported permission to edit. Lumo can open these folders and checks each value separately. |
| TV input names | Six entries in the shared list were disabled. Each corresponding port had a writable name. Lumo falls back to the port, retains its metadata and verifies the new label. |
| TV picture | The individual Film Mode, Reduce Judder, Reduce Motion Blur and both noise controls were disabled. Two calibration tables lacked current values. Lumo explains the restrictions and leaves those changes unavailable. |
| TV calibration | In addition to the reference paths, 11 white balance rows reported 33 editable fields. Six color tuner rows reported 27. Lumo reads the individual rows from the TV. |
| Time | The TV locked the time zone and daylight saving fields. The soundbar allowed both. The bar uses its own flags. |
| Soundbar | All six input names and the advertised tuning and system preferences allowed edits. On other firmware, a multi-choice surround or leveling setting moves to **Soundbar tuning**. Only a true On/Off pair gets a switch. |
| Names | The TV’s System and Cast names matched. The bar’s device and receiver names differed. TV System takes precedence when editable. The bar keeps both fields. Lumo accepts 1–24 printable characters and checks the result. |
| Actions | The soundbar and TV both exposed connection tests. Lumo offers one supported command per device. Color tuner reset and advertising ID reset each require confirmation when supported. Color tuner reset was disabled on the tested TV. |

An inactive folder never authorizes a write. For ordinary controls the selected device must
be awake, the field must allow edits and the requested value must match the advertised
choices or numeric limits and step. Lumo keeps the same individual pairing throughout a
menu change. Picture actions also check the selected input and mode. Reset requests can be
acknowledged before the result can be measured. The UI distinguishes a request from a
verified setting value.

The app excludes system PIN editing, firmware service checks, generic text writes and
direct changes to status fields. It leaves Wi-Fi profile deletion, general TV terms actions
and audio mode deletion out of the command list. These can affect connectivity, consent
or saved settings without a verified recovery or readback. The TV handles picture locking
and its system PIN. A factory reset still requires
typing `RESET` on the selected device’s confirmation screen.

### Optional read-only audit

**Developer reference only.** This procedure requires a debug app and a test helper.
Keep both off the designated phone, which uses the [public release](development.md#one-public-build).

[SettingsMap](../app/src/androidTest/java/app/lumoremote/testing/SettingsMap.kt) runs on a
paired Android 17 debug installation with the matching test APK. It skips a device type
unless there is exactly one pairing of that type. The transport permits menu GET requests
only. Output contains public paths, value types, permission flags, counts for additional
fields and calibration tables, and a name equality check. It omits names, setting values,
identifiers, addresses and credentials.

The check briefly closes the app. Verify the physical phone and replace `SERIAL` with its ADB
serial number. With the matching test package installed, run the read-only check.

```sh
adb -s SERIAL shell am instrument -w app.lumoremote.test/app.lumoremote.testing.SettingsMap
```

Remove the optional test package with `adb -s SERIAL uninstall app.lumoremote.test`
when finished. The main app and its pairings remain in place.

## Transport and commands

Discovery uses `_viziocast._tcp.` for displays and soundbars. Soundbars can advertise device
type `dt=2` on port 9000 or identify their model through `_googlecast._tcp.`. Lumo listens for
both and combines results at the same address. The HTTPS ports Lumo checks are 7345 and 9000.
Paired traffic uses the saved certificate pin. A TV session sends its pairing
credential only to that TV. Never put pairing material, PINs or raw device reports in a bug report.

Lumo reuses a pinned HTTPS client while the saved pairing and network remain current. Losing either
retires that client, even if Android assigns the same network ID again. Idle connections receive
no keep-alive requests. Key and typing batches use fixed-length streaming so a missing reply
cannot cause a buffered retry. If a press fails, check what the device did before pressing again.

After a failed power or linked volume read, the open remote can look for a new address.
A brief interruption or a busy response during a volume check gets one read-only recheck first.
A full socket timeout, a permission denial or a certificate error skips that recheck.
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
| List inputs or switch | TV `devices/current_inputs`, `devices/current_input` | TvInputs |
| Check or edit Full UHD Color | TV `devices/{port}/hdmi_color` | DeviceMenus |
| Read mode, change preset or save a custom mode | TV `picture/picture_mode`, `picture/picture_mode_edit` | PictureModes |
| Get resolution, refresh rate and HDR | TV `system/system_information/tv_information` | HdmiSignal, DeviceMenus |
| Read paired mobile devices | TV `system/mobile_devices` | DeviceMenus |
| Read or apply TV privacy choices | TV `system/reset_and_admin` and its `advertising` submenu | PrivacyControls |
| Recognize a TV that runs Lumo TV | TV `system/system_information/tv_information/software` is `Lumo TV` there and missing on SmartCast | LumoTv |
| Identify the foreground app on a selected Lumo Hub input | `GET /app/current` returns `T_APP_V1` with a null message. Program IDs identify Hub, Player and local apps in namespace 3. Web apps use namespace 4. Keep the source label if the TV has no report or the screen is covered. | LumoForeground |
| Read the largest picture that the TV’s Cast player shows smoothly, on Lumo TV only | TV `cast/google_video`, such as `1920x1080@60` | CastReceiver, CastVideo |
| Accept or withdraw Google’s terms for Chromecast, and its reports, on Lumo TV only | TV `cast/google_terms`, `cast/google_reports` | LumoTvPrivacy |
| Return from SmartCast to a saved input | TV `devices/current_inputs`, `devices/current_input` | TvHome, TvInputs |
| Check whether TV apps require a terms review | TV `cast/tos_accepted` (read only) | TvAppAccess |
| Read Cast setup and optionally confirm Google’s privacy opt-in | TV `cast/google_privacy_policy` and read-only `cast/tos_accepted` | TvCastSetup, TvTermsModel |
| Choose standby behavior | TV `system/power_mode` | DeviceSetup, DeviceMenus |
| Adjust soundbar audio and input | Soundbar `audio`, `input`, `input/current_input` | Soundbar, VolumeControls |
| Inspect or control setup Wi-Fi | Both `cast/soft_ap_status`, `cast/start_soft_ap`, `cast/stop_soft_ap` | DeviceWifi |
| Check link, scan and connect | Both `network` trees | DeviceWifi |
| Edit DHCP and manual IPv4 | Both `network/manual_setup` forms | IpSettings |
| Run the built-in connection test | Both `network/test_connection` menus | DeviceMenus, SettingActions |

Use the `tv_settings` root for a TV and `audio_settings` for a soundbar. Paths in the
inventories are relative to those roots. The power status endpoint reports whether the device
is awake. The similarly named System setting chooses how a TV behaves in standby.

### TV terms and privacy

Lumo reads `cast/tos_accepted` during setup, when the user refreshes **TV privacy** and before
an app launch. **TV privacy** shows the current answer separately from the privacy setting count.

- Pending terms block TV apps, TV web pages and custom Home apps on that TV. A saved Home input
  can still work. If the TV stops reporting the value, the last known restriction stays in place.
- The TV handles acceptance. Lumo only reads the field. The setup guide sends Home and Menu keys
  when the user requests them.
- The recorded menu offers no separate command to withdraw acceptance. If the TV reports acceptance
  and offers `system/reset_and_admin/factory_reset`, Lumo points to **System → Reset & admin**.

### Google Cast consent and connection checks

**Cast Settings** keeps the setup guide available even after acceptance. A paired TV
reported accepted terms with Google’s separate privacy choice off. The two fields can
vary independently. Only the terms field controls the TV app restriction. **Check again**
reads both fields on the selected TV. Missing or unexpected values remain unknown.
The observed Cast menu has no separate action for reopening Google’s privacy prompt.
The guide cannot force a completed TV setup to show it again. No Cast consent field
is included in a settings backup or written by restore.

**Review Google’s Privacy Policy** opens the fixed policy URL in the phone browser.
Opening it never submits a choice. When the TV reports accepted terms and an editable
privacy choice that is off, the app keeps the review in memory for that TV and address.
**I agree and opt in** requires a separate acknowledgment on the named TV’s confirmation
screen. Cancellation, changing TVs or leaving Cast Settings clears the review.

Before submitting, Lumo checks the selected individual pairing, TV address, power,
accepted terms, menu permissions and current field. The TV setup flow uses a string
`FALSE` → `TRUE` on `cast/google_privacy_policy` with the current field hash. Lumo
limits that write to the same advertised field and checks its value afterward.
**Check result** reads the TV again without repeating the request. The soundbar’s
choice and other values such as `Off` stay read-only. No opt-out command has been
verified. Automated tests exercise the write with a simulated TV. The hardware check only
read the privacy setting. Its effect on Cast connectivity remains unknown.

**Check Cast connection** uses the same paired TV, receiver ID, network, video capability
and certificate checks as page casting. It requests the receiver’s status and closes its
connection without launching a receiver app, starting a media session or stopping playback.
It works independently of a website, saved shortcut or the TV’s privacy opt-in value.

On tested firmware, privacy readings changed after the terms were accepted. The values saved at
pairing describe setup only. Opening or refreshing **TV privacy** reads Viewing Data, Limit Ad
Tracking and Ad Replacement again. Checking the terms sends no privacy writes.

### App launches and Home

When testing a TV browser launch, `/app/current` can report the requested URL before the page
finishes loading. Wait for the sign-in screen or the library on the TV before restoring its
previous input. A successful API check from the phone verifies only the phone’s server access.

When terms are pending or the local app switch is off, the Home input can replace the Home app.
Lumo saves the source ID with the TV. The monitor checks the active input even if the SmartCast
agreement screen appears before a foreground app is reported. Before an automatic return, it
checks that the TV is awake, SmartCast is still selected, the destination is enabled and visible,
and the pairing and Home choice still match. Opening the terms guide pauses both Home actions
for that TV. Neither the input choice nor a return changes Full UHD Color.

An input can also be chosen as Home while TV apps are allowed. Lumo saves `home_prefers_input`
with the TV beside the source ID, and the input then takes the place of the Home app on that TV.
With apps enabled, the automatic return runs only when `/app/current` reports
SmartCast's own Home screen, so launched apps stay open, and it waits for a launch in progress.
Choosing an app or SmartCast Home clears the flag. Older pairings continue to use the saved
source as their fallback until the user edits it with apps restricted. That edit saves a separate
`restricted_home_input`, including an explicit empty value for no return.

### Soundbar inputs

Soundbar inputs use `T_DEVICE_V1` at `input/{port}`. The original `NAME` selects the source.
The optional `VALUE.NAME` labels it on the remote. A rename reads the port’s own hash,
preserves its `VALUE.METADATA`, writes just that port and checks the returned name.
Clearing the name restores the original label. This was verified on an inactive input
without switching the active source.

### Settings backups

[SettingsBackups](../app/src/main/java/app/lumoremote/SettingsBackups.kt) verifies the selected device
and reads only the relevant menu tree. [SettingsArchive](../app/src/main/java/app/lumoremote/SettingsArchive.kt)
keeps separate TV and soundbar files. Each device has its own automatic backup preference.
Older files supply the initial choice for that device type.

TV backups use the active input and picture mode name. A scan strips the trailing modification
marker (`*`) and rejects input or mode changes during the read. The restore plan associates picture
and calibration fields with the saved mode. See [named picture restores](backups.md#restore-a-picture-mode-by-name)
for missing custom modes and rollback.

A soundbar's settings apply across its inputs. Only supported tuning, input names and specific system preferences
are eligible. An empty input name is a restorable value. When a soundbar omits its model
from device info, Lumo can use an explicit model attribute from its LAN advertisement
after verifying the paired certificate and serial. A display name cannot identify the model.

### Linked power

The recorded soundbar menu has no LED brightness or light switch. Its `system/eco_power`
preference is independent of the TV's standby policy and power indicator.

Each remote's Power button can also control linked devices of the other kind. Until the user
chooses, a TV's link follows its volume destination and a bar has none. Lumo sends the
remote's own explicit power key first. After acknowledgment it checks each linked device, skips
a matching state and uses the corresponding discrete key if needed. This continues after the
remote closes. A newer power command for the same device replaces it. A bar can report awake for about 35 seconds after accepting
standby. Lumo allows 48 seconds for that transition and defers a linked wake during it.
The app never rewrites Eco Power as part of a power request.

### Network settings

The **Network** page reads `cast/soft_ap_status` even on Ethernet. Internet connectivity
does not indicate whether the setup broadcast is active. Only a known On or Off state
and a supported, writable action enable the button. After confirmation, Lumo rechecks
the state and uses the action's current hash and value once if needed. The visible Network
page checks for three consecutive matching readings and continues to read status every ten
seconds. Checks stop when the page leaves the foreground. A timeout or unknown state never
counts as confirmation. A new On reading after Off is shown as a restart.

On one wired TV, the stop action returned success but every status reading over the next
20 seconds remained On. Both that TV and a wired soundbar reported the same numeric
`soft_ap_mode` while their broadcast states differed. Neither advertised a labeled persistent
Off choice. Lumo leaves that mode alone. These checks establish the device-reported state
only. The generic Cast menu omits these fields. Network details combine repeated address fields
from the network, manual setup and system information trees.

For IP changes, [IpSettings](../app/src/main/java/app/lumoremote/IpSettings.kt) requires a live,
writable `T_MANUAL_IP_CONFIG_V1` form. Only `DHCP_MODE`, `IP_ADDRESS`, `SUBNET_MASK`,
`DEFAULT_GATEWAY`, `PREF_DNS` and `ALT_DNS` are submitted. Other properties, including
hardware addresses, stay out of the request. The editor checks the subnet, host and gateway,
and rejects a new device address already assigned to the phone or another pairing. It cannot
rule out conflicts elsewhere on the LAN. Lumo compares the current form with the one the
user reviewed and sends one change to the original paired endpoint. A disconnection leaves
the change unconfirmed. Normal discovery can then verify the device at its new address.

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
| Back, Exit, Home, Menu, Info | 4 | 0, 3, 15, 8, 6 |
| Volume up, volume down, mute | 5 | 1, 0, 4 |
| Channel up, channel down, previous channel | 8 | 1, 0, 2 |
| Power off, power on | 11 | 0, 1 |

Exit sends a single navigation key (`4/3`) to close native Settings. A successful key reply
alone cannot confirm that the picture is back. [ScreenRequests.kt](../app/src/main/java/app/lumoremote/ScreenRequests.kt)
retains the separate `9/0` restore request solely for **Screen On** after an acknowledged
Blank Screen request. Exit never sends it as a fallback.

### Playback commands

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

### Group commands and soundbar volume

The **All devices** remote starts hidden. A named group stores local pairing IDs, so a change of
network address leaves membership intact. Before sending volume up, volume down, standby or
wake, Lumo checks the selected group and its members against the saved roster. Each member
receives its own key once. The TV's audio assignment does not add a soundbar to a group.
If the selected group disappears, Lumo returns to an individual remote.

With **Soundbar** selected, volume taps and meter checks go only to the linked bar. Each press
sends one key. The number and bar move immediately by one step from the last displayed level,
within the output’s range. Before the first reading, a signed number shows the requested change.
When the phone’s volume buttons control the same TV and output, they share this display.

A failed key drops out of the estimate. A quarter of a second after the last command finishes,
Lumo checks the actual level and mute state. If the device still reports an earlier step in that
burst, Lumo rechecks once after 750 ms before correcting the display. It never repeats a key
because of a missed reply. The meter reuses the bar’s range while the remote stays open.
The TV’s regular power, input and app checks run independently. With **Both** selected, volume
sync checks that TV speakers are on before comparing levels.

Soundbar mute uses `audio/mute` with a known destination state. TV volume and mute use keys. The TV's reported
volume can be read-only. An available soundbar can still receive volume commands in TV standby.
The soundbar's TV remote option concerns physical remote compatibility. Use Lumo's per-TV volume
setting to choose where network commands go.

## References and limits

The menu inventory and comparisons are based on device responses. The
[community SmartCast settings reference](https://github.com/exiva/Vizio_SmartCast_API#display-settings)
also describes the fields returned by the dynamic API. Membership in a list of choices does not
establish that a combination works. The test results distinguish observed availability, verified
changes and visible problems.
