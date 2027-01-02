# Back up and restore settings

[Back to Lumo Remote](../README.md) · [Pairing and Wi-Fi](setup.md) · [Remote controls](settings.md)

Lumo saves settings for SmartCast TVs, Lumo TV and compatible soundbars on this phone. You can
recover a picture mode after a reset, undo a change or copy selected settings to another device
of the same model.

The [Samsung TV preview](setup.md#samsung-tv-preview) has no settings backup page. Its app buttons
stay with that phone’s pairing. Removing the pairing deletes those buttons.

Removing a pairing keeps your saved copies. Clearing Lumo’s app storage or uninstalling it deletes
them and your shortcuts, so [save them to a file](#keep-copies-outside-lumo) first.

## Save a copy

1. Turn on the device and open its individual remote. For a TV, select the input and picture mode
   you want to keep.
2. Open **Settings → TV settings backups** or **Settings → Soundbar settings backups**.
3. Tap **Save a copy now**. The button becomes available when Lumo verifies the device on your network.
   Check the saved copy before making changes. On a TV, look for the input and picture mode at the top.

Manual copies stay until you delete them. **Delete copy** removes the copy from this phone and leaves
the device’s settings alone.

### Automatic backups

Use **Automatic backups** on each device’s backup page to turn automatic copies on or off.

- **TV** — Lumo saves each picture mode by name for each input as you use it. It checks while the
  remote or Picture screen is open, including after edits and input changes. It never switches inputs
  or cycles through modes to make a backup.
- **Soundbar** — Settings apply across inputs. Lumo keeps the latest settings and the previous
  distinct set. It checks while you use the bar’s remote or a TV remote linked to the bar for volume.

If a setting is temporarily unavailable, Lumo keeps a prior automatic copy covering the missing
value when it rotates the copies. Lumo also checks for a daily copy while you use the remote. To make sure two modes are saved now,
select the first mode and tap **Save a copy now**, then repeat for the second.

## Keep copies outside Lumo

**Keep the export private.** Lumo writes readable JSON. Anyone with the file can see its contents.
Check that your shortcuts contain no private invitation or sign-in links. Never attach the file to feedback.

On either backup page, tap **Save copies to a file** and choose a location in Android’s file picker.
If you choose a cloud drive, that service receives the file. The export contains all of the following.

- every saved TV and soundbar copy, including input names
- your **Shortcuts**, with their web addresses
- pinned buttons for each SmartCast or Lumo TV, in order
- each Jellyfin server’s addresses, including extra TV addresses
- the app settings you have changed: theme, True black background, Flip controls, Align remote to the
  bottom, Show channel controls, Show All devices remote, Auto dim with its brightness, and Full screen
- each device’s [power options](settings.md#power-options)

Lumo omits saved passwords, PINs, pairing tokens, Jellyfin API keys, Samsung wake addresses and
permission to broadcast them. Removing a pairing keeps the saved copies. Delete them separately.
The counts show all three kinds even if there are none.
Lumo leaves out a shortcut whose address it can’t use, such as one with `http://` or a password in it, and
says how many. Fix it with the pencil under **Shortcuts**, then save the file again.
Files saved by version 1.3.1 or earlier hold TV and soundbar copies only.

The file operation can finish while a remote reconnects. Check its result on either backup page.
Save the file again after making copies you want to keep.

After reinstalling Lumo or clearing its storage, pair your devices again, open either backup page
and tap **Load copies from a file**. Lumo checks both sections before adding new copies.
A damaged file is refused. If an import was interrupted, Lumo checks both archives on reopening
and completes or rolls back the import. Leave room for both types of copy. On a newly paired
remote, Lumo offers matching imported settings even if it already made an automatic copy.

Loading adds shortcuts and pinned buttons that are missing and removes nothing. A shortcut you have edited
since stays as it is. Pinned buttons return to the TV they came from, so pair every TV before loading,
or load the file again after pairing another one. If you haven’t changed a TV’s buttons yet, they take the
saved order. Otherwise the missing ones go at the end.

App settings and power options return where this phone still has the default. A setting you have
already changed here stays as it is. Power links return once both devices are paired, so load the file
again after pairing the second one.

Jellyfin shortcuts return without their API key. They open on the TV right away. For playback controls, open
**Shortcuts**, tap the pencil and enter the key again.

## Restore a copy

1. Open the remote for the device that should **receive** the settings. For a TV, switch to the input
   you want to change first. A picture restore stays on the current input.
2. Open that device’s backups and select a copy. Check the destination and expand a group to compare
   the saved and current values.
3. Choose **Restore all**, or tap **Clear selection**, select individual settings or groups and tap
   **Restore selected**.
4. Confirm and keep Lumo open with the device on. Lumo saves a **Before restore** copy, applies your
   choices and reports which values changed, already matched or couldn’t be verified.

If the restore stops partway through, check the settings that reached the device before retrying.
To undo changes, restore the appropriate **Before restore** copy.

### Restore a picture mode by name

For just the picture, tap **Clear selection** and select **Picture**. Add **Calibration** separately
if you need it. Calibration can look different even on another TV of the same model.

- **The mode exists.** Lumo checks the saved name, including in older copies. If another mode is active,
  choosing a picture adjustment also selects its required mode. Deselecting that mode clears its
  picture and calibration selections. Before editing a different existing mode, Lumo also saves
  that mode’s picture settings.
- **The custom mode is missing.** If the TV can recreate it, choose a **Starting preset**.
  The TV doesn’t report the original preset. Check the name and preset before confirming.
  Lumo creates the named mode, selects it and verifies the restored settings.
- **The mode is unavailable.** Lumo skips its adjustments. If the TV fails to switch or save,
  the restore stops. Check the input, signal and [available picture controls](picture-compatibility.md).

Some TVs require an edit before they can save a new mode. Lumo may temporarily change one selected
picture level and restore it on the starting preset. Before making a temporary change, Lumo
saves that preset under **Before restore**, even if automatic copies are off. If the TV can’t
confirm the rollback, check that copy on the same input. When restoring an existing mode,
Lumo stops if it can’t save the selected levels for recovery. The TV may mark an edited preset
with an asterisk. Restoring an earlier copy leaves any newly created mode on the TV.

### Copy to another device

Pair both devices with this phone. In the destination remote’s backups, choose **Another TV of this model**
or **Another soundbar of this model**. Review the source copy and select what to restore.
Both devices must report the same model number. A matching display name alone won’t qualify.

## Before and after a factory reset

**A reset erases settings and can remove the pairing.** Save any picture modes you need individually
before resetting. A single copy captures just the active mode.

- **Before a reset in Lumo**, leave **Back up before resetting** on. For a TV, hold **Menu** and open
  **System → Reset & admin**. For a soundbar, open **Soundbar settings → System**.
  Lumo cancels the reset if it can’t save a complete copy. Leaving the page cancels a reset
  that hasn’t been sent yet, even with the backup switch off. Once sent, a reset can’t be
  recalled. If the reply is missing, check the device before trying again.
- **Before a reset using the device’s own controls**, save and check a manual copy first.
- **Afterward**, if the TV is stuck on the language screen,
  [start with its rear buttons](setup.md#set-up-a-tv-without-a-remote).
  Reconnect the device to the network and [pair again](setup.md#add-a-device) on the same phone
  if needed. If the reset changed the TV’s certificate, remove its old pairing first.
  Open the remote. When Lumo recognizes the device, choose **Review settings** or **Later**.

A wired soundbar may stay connected after a reset. If you see no prompt, open the backup page yourself.
You may also see the prompt after pairing again for another reason.

## What a copy includes

| Device | Supported settings |
| --- | --- |
| TV | Active picture mode, picture adjustments, calibration, audio, input names and port options, captions, privacy and power preferences |
| Soundbar | Equalizer, bass, treble, subwoofer, surround, volume leveling, input names, language, region, time preferences, TV remote compatibility and Eco Power |

Restoring a blank soundbar input name brings back the original label. Available settings depend on the
model, firmware, input and signal.

Copies exclude network settings, passwords, PINs, accounts, pairings, device and receiver names,
terms acceptance and Google’s privacy opt-in. They also leave out reset commands, test patterns,
system information, volume, mute and the sleep countdown.
