# Remote buttons and settings

[Back to Lumo Remote](../README.md) · [SmartCast and Lumo TV](#tv) · [Samsung TV](#samsung-tv-preview) · [Soundbar](#soundbar) · [Volume and power](#volume-and-power) · [Groups](#optional-group-remote) · [Phone](#phone-preferences)

Tap the device name or swipe left or right to switch remotes. Choose an individual device to change
its settings. If two devices share a model name, Lumo shows their network addresses to tell them apart.

Tap the **grid** for [Shortcuts](apps.md) or [Samsung TV apps](apps.md#samsung-tv-apps),
**?** for the button guide or the **gear** for Settings.

## Samsung TV preview

After [pairing](setup.md#samsung-tv-preview), choose that TV by name. Only its remote shows
**Source**, **Tools** and **Guide**. Tap **Source** and use the arrows and **OK** to choose
an input on the TV. Tap or hold a direction, volume or playback key. The TV decides which
keys work in the current app. Holding **Power** opens [Power options](#power-options).
On wide screens, playback and apps sit beside the navigation pad.

Turn on **Settings → Appearance → Show channel controls** for channel keys and a number pad.
In landscape, the channel buttons move under **Source** if there’s too little room below the arrows.
On that pad, **List** opens the TV’s channel list and **Previous channel** returns to the last station.
The [Apps page](apps.md#samsung-tv-apps) lets you pin apps to this remote.
Select a text field on the TV before using **Keyboard**. The text you type replaces the whole field.
Tap **Done** to finish. The keyboard accepts up to 200 characters on one line.

Volume changes in steps. The TV’s encrypted remote channel does not report its volume level,
input list or picture settings.

### Samsung power and network wake

If the TV answers without saying whether it’s on, you can still use
the remote and **Apps**. Tap **Power** to choose **Try power on** or **Turn off**.
If wake is off or the address is missing, you’ll see **Set up wake** in place of **Try power on**.
Choose **Turn off** only when the screen is on. Samsung uses a toggle for that command.
Group power-off skips the toggle when Lumo can’t verify the TV is on.

**Network wake starts off**, including on TVs paired before version 1.12.0. Waking a TV
broadcasts its MAC address. Other devices on the home network can read that address.
The permission applies to one TV and covers direct, group, linked and automatic power-on.
Power-off and ordinary remote buttons work without it.

The TV also needs to support network wake in standby. Look for
[Power On with Mobile](https://www.samsung.com/my/support/tv-audio-video/samsung-tv-is-offline-in-the-smartthings-app/)
under **Network → Expert Settings** on the TV. Menu names vary. If the TV left out its
hardware address during pairing, you can supply it.

1. Choose **Set up wake** when prompted, or hold **Power** on that TV’s remote in Lumo.
   If the TV reported its address, turn on **Allow network wake**. You’re done.
2. If Lumo asks for an address, open **Settings → Support → About This TV** on the TV. Some older TVs call this menu
   **Contact Samsung**. [Find the MAC address](https://www.samsung.com/ca/support/tv-audio-video/verify-network-status-on-your-samsung-tv/)
   for the connection the TV uses, either wired or wireless.
3. Enter the 12 digits and letters, with or without colons or dashes. Tap **Save and allow wake**.
   If you change connections, use **Replace and allow wake**. **Forget wake address** removes it.

Turn off **Allow network wake** to stop broadcasts without removing the pairing.
**Turn on when Lumo opens** is a separate setting. It stays paused while wake permission is off.
Restoring power preferences from a file cannot grant permission.

Lumo uses an address you enter only for wake packets on your home network. It can’t use that
address to identify a TV after the TV’s IP address changes. Use the TV’s own remote if it stays asleep.

#### Samsung models with missing power or wake information

These 50 [emulator profiles](development.md#samsung-model-profiles) paired with a missing power
reading, wake address or both. Lumo follows the reply from your TV. The same model can send different
information depending on its firmware and network connection. All Samsung TVs need your permission
before Lumo can send a wake packet.

| What Lumo offers | Software group | Example model codes |
| --- | --- | --- |
| Power choice and MAC address field | 2017 | QA65Q7FAM, QE65Q8CAM, UA65MU6100, UA75MU7000, UE55LS003, UE55MU6220, UE55MU7000, UE55MU7052, UE65MU8009 |
| Power choice and MAC address field | 2018 | UE43NU7405, UE65NU8009 |
| Power choice only | 2017 | QE65Q9FAM, UA55M5570, UA65MU7000, UE40MU6120, UE40MU6400, UE43LS003, UE49MU6400, UE55MU6100, UE55MU6120, UE55MU6179, UE55MU6400, UE55MU7009, UE65LS003, UE75MU6105, UE75MU6179, UN55MU6300, UN55MU650D, UN65MU6290, UN65MU800D, UN82MU8000 |
| Power choice only | 2018 | GQ55Q6FNG, QE55Q7FNA, UA50NU7090, UA82NU8000, UE32N5300, UE43LS03N, UE49LS03N, UE50NU7025, UE50NU7090, UE65NU7455, UE75NU7179, UN32N5300, UN55NU7100, UN75NU6900 |
| Power choice only | 2021 | QN55QN90AAFXZA |
| MAC address field only | 2020 | QE55LS03TAUXXC |
| MAC address field only | 2022 | QN43LS03BDFXZA, QN55QN88BAFXZC, QN75QN95BAFXZA |

## TV

On SmartCast and Lumo TV, the remote and its **?** guide show **PIC**, **Sleep timer** and **Screen Off**
when the TV offers them on the current input. These buttons can change when you switch TVs or
inputs. If you turned the display off in Lumo, **Screen On** stays available to bring it back.

**Tap a button to use it. Hold it to open its settings** without sending the usual command.

| Control | Normal use | Press and hold |
| --- | --- | --- |
| **Current input** | Switch inputs | Rename or hide ports, change Full UHD Color |
| **Home** | Go to SmartCast Home or your chosen Home | [Choose what Home opens](apps.md#choose-what-home-opens) |
| **PIC** | Choose a picture mode | Adjust picture, size, position and calibration |
| **Volume +**, **Volume −**, **Mute** | Change volume or mute | Adjust TV audio, speakers and equalizer |
| **Volume meter** | Shows the selected output and level | [Choose a soundbar or TV](#volume-and-power) |
| **Menu** | Open the TV’s on-screen menu | Open more TV settings on your phone |

### Inputs and HDMI

Tap **Current input** to choose a source. Each visible HDMI port has one button. The remote shows
the resolution, refresh rate and HDR or SDR whenever the TV reports them. It updates while the remote
is open. Switching inputs preserves the port’s **Full UHD Color** setting.

Hold **Current input** to edit a port.

- **Rename** — Open **Name Input** or choose the individual port. If the shared list is missing
  a name, try the port itself.
- **Hide** — Choose a port and set **Hide From Input List** to **Hidden**. This removes it from the
  input picker and Home choices. A hidden source can still appear as the current input.
  Set it to **Visible** to bring it back. Lumo remembers a hidden Home choice.
- **Full UHD Color** — Choose the HDMI port and open **Full UHD Color** if available.
  It can enable 4K at 60 Hz. A device can still send 1080p while it’s on. The TV may temporarily
  lock this setting while you can still select the input. Changing it can briefly interrupt the picture.

The **Chromecast** input opens the built-in wallpaper. To share a website or an app, use
[Add shortcut → TV mode via Cast](casting.md).

### Picture and sleep timer

Tap **PIC** for the current mode or the **moon** to set a sleep timer. Lumo checks both when you
open the remote or change inputs. Reopen the list to check a change made with another remote.

Hold **PIC** to adjust or save a mode. A trailing asterisk marks a modified preset.
If a setting is dimmed, read the note below it and tap **Check availability** after changing
the input, signal or mode. Some TVs lock motion and noise controls while **Game Low Latency** is on.
On the M60-D1, Lumo keeps it on in Computer and custom modes on HDMI 1 to 4
[to prevent green bars](picture-compatibility.md#known-display-problem), unless the TV runs Lumo TV.

[Save a copy](backups.md) before resetting a mode or using **Calibration → Reset Color Tuner**.
Check the mode name before confirming a reset or deletion. Lumo cancels if the input or mode changes.
If a save is interrupted, check any preset and values named in the warning.

Use **Exit** to close the TV’s on-screen settings menu.

Tap the **screen icon** to listen with the picture off. Tap **Screen On** to bring the
picture back. A red check means the TV accepted the request. An amber flash means Lumo couldn’t
confirm it. The TV doesn’t report its screen state, so the indicator can be out of date if you
used another remote.

### Channels, keyboard and playback

- **Channels** — For a TV with a tuner, turn on **Settings → Appearance → Show channel controls**.
  **CH−**, **Number pad** and **CH+** appear below the direction pad. Digits go straight to the TV.
  For channel 7-2, tap **7**, **−**, **2**, **OK**. **Previous channel** returns to the last station.
  The setting starts off and applies to every TV remote on this phone.
- **Keyboard** — Select a text field on the TV, then tap **Keyboard**. Lumo sends edits as you type,
  up to 200 printable English letters, numbers, spaces or symbols at a time. Backspace can delete on
  the TV even with an empty phone field. If a SmartCast or Lumo TV stops answering, it may
  already have the beginning of your text. The phone keeps the unsent part in the open field.
  Check the TV, edit the remaining text if necessary and tap **Send**. With the phone field
  empty, each Backspace still deletes one character on the TV. New text waits for **Send**.
  Closing the field discards the remaining text.
- **Touchpad** — If your paired TV offers pointer control, tap the touchpad icon beside **Keyboard**.
  The touchpad can stay open over HDMI. It waits for a screen that accepts it, such as Lumo Hub,
  the input cards or the TV’s menus. Slide one finger slowly for precise movement or swipe
  quickly to cover more ground. Tap to select or hold to go Back. To drag, tap once, then
  hold and move on the second tap. Lift to let go. In Lumo Desktop holding is a right-click,
  and the touchpad says so. **Back** stays on its own key.
  Slide two fingers to scroll. **Back**, **Home**, **Exit** and **Keyboard** still work.
  Tap the icon again or use the phone’s Back gesture to return to the direction pad.
  Leaving the remote closes the touchpad. This feature has been tested with a simulated TV only.
- **Playback** — On SmartCast, tap **Rewind** or **Fast forward** once, or hold to repeat.
  Release to stop sending presses. If playback stays paused, tap **Play**. The TV app decides the
  speed. The Play/Pause icon follows your taps and **Stop** sends Back, which can leave the screen.
- **Jellyfin** — With [playback controls connected](jellyfin.md), the icon follows the player.
  Drag the timeline to seek without changing the pause state. **Stop** ends the video. While Lumo
  checks for the player, wait for the controls or explicitly choose **Use TV keys** to use Back.

### More TV settings

Hold **Menu** on the remote for these options. The list varies by model. Tap **Refresh** to check
what your TV currently allows.

| To find | Choose |
| --- | --- |
| Quick Start, power indicator, language or HDMI-CEC | **System** |
| Device details or paired phones | **System → System information** or **Mobile Devices** |
| TV name | **System → Display Name** or **Cast Settings → Cast Device Name** |
| Factory reset and the [backup option](backups.md#before-and-after-a-factory-reset) | **System → Reset & admin** |
| [Connection test, setup access point or Wi-Fi](setup.md#change-wi-fi) | **Network** |
| [Cast setup, privacy choice or receiver test](casting.md#check-the-cast-connection) | **Cast Settings** |
| Captions | **Closed Captions** |
| Auto Power Off when there’s no signal | **Timers** |

For the equalizer, hold a volume button and choose **Tuning**. Some TVs let you change individual
bands, balance and processing even with the built-in speakers off.

Use the **gear** for [TV privacy](setup.md#what-changes-on-the-tv), [power options](#power-options) and
[TV settings backups](backups.md). Use the **grid** for [pin order and Home](apps.md).

### Return to the last input

Some TVs always start on the same input, such as HDMI-1, instead of the one you were using. Select
that TV, open **Settings → Background controls** and turn on **Return this TV to its last input**.
Also turn on **Keep controls active in the background** so it keeps working after you leave Lumo.

- While Lumo watches the TV, it saves the input the TV shows, including inputs picked with the TV's
  own remote or another phone. Turning the TV off with Lumo and choosing an input in Lumo also save it.
- When Lumo sees the TV turn off, or drop off the network for under five minutes during a restart,
  and then come back on, it switches the TV to the saved input. It retries for about 20 seconds
  while the TV still shows the input it started on.
- If someone picks a different input first, from any remote or phone, Lumo leaves it and saves that
  choice instead. If the TV stays on its starting input, Lumo keeps the earlier saved input.
- Lumo checks about every 5 seconds while the TV is off or starting and every 10 seconds while it is
  on, so the switch can take a few seconds. If the TV stays unreachable, checks slow to every
  30 seconds. If the phone was away, asleep or not watching when the TV came on, Lumo leaves the TV
  on whatever it shows and learns that input instead.
- When you turn the TV on or restart it from **System → Reset & admin** in Lumo, Lumo also follows
  up on its own while Lumo stays open, even without background controls.
- If the saved input is hidden or unavailable, Lumo leaves the TV where it started.

The setting starts off and applies only to that TV. Turning it off forgets the saved input. Turn it
off if you usually choose inputs with the TV's own remote.

**Several phones on one TV.** Each phone that has this setting on learns the same input while it
watches the TV, so they agree on where to return. The first switch after startup wins, and every
other phone leaves the TV there. A phone that wasn't watching never moves the TV when it next sees
it. If two people prefer different inputs, turn the setting on for only one phone.

## Soundbar

Select the soundbar’s own remote for power, volume, mute, input and sleep. The soundbar’s **Power**
button controls only that bar unless you [link a TV](#power-options). Give it a few seconds to show **Standby** before trying to wake it.
On some bars, a volume press can also wake the device.

| To change | Where to go |
| --- | --- |
| Equalizer, bass, treble or subwoofer level | **Soundbar tuning** |
| Surround or volume leveling | Use the switches on the remote. For more than two modes, open **Soundbar tuning**. |
| Input name | Hold **Current input**, choose **Rename** and enter up to 24 characters. Clear the name to restore the original label. |
| Bluetooth pairing | **Soundbar settings** below **Soundbar tuning** |
| [Wi-Fi and network details](setup.md#change-wi-fi) | **Soundbar settings → Network** |
| Cast Device Name and Cast Receiver Name | **Soundbar settings → Cast Settings** |
| Eco Power, TV remote compatibility, system information or factory reset | **Soundbar settings → System** |
| [Backups](backups.md) | **Settings → Soundbar settings backups** |

The soundbar can report different device and receiver names. Renaming either keeps the pairing,
group membership and volume assignment. The volume buttons can still work when the bar shows a
read-only volume level.

## Volume and power

On your home network, hold the vertical volume meter or the small icon above it. On narrow screens,
hold the volume readout below the keys. In **Volume controls**, choose the output and, if needed,
the soundbar. Tap **Save volume controls**.

| Icon and choice | Volume and mute |
| --- | --- |
| Screen · **TV** | TV |
| Bar with two speakers · **Soundbar** | Selected soundbar |
| Link · **Both** | TV and selected soundbar |

The label beside the meter names the device supplying the level. With **Both** selected, the
link icon stays visible and the number comes from the soundbar.

With [Control without Wi-Fi](setup.md#control-without-wi-fi-on-lumo-tv), volume and mute follow
the active TV or HDMI soundbar. A dash means the level is unknown. The buttons can still work
if the bar accepts volume steps. A fixed output disables them.

With one paired soundbar, a TV without a saved choice defaults to that bar. Removing the assigned
bar returns the volume buttons to the TV. A saved **TV** choice stays in place.

### Power options

Hold **Power** on a TV or soundbar remote, or open **Settings → Power**. Each device has its own choices.

- **Turn on when Lumo opens** — If the device is off, opening Lumo turns it on along with anything
  linked to its Power button. It works for every device where you turn it on, whichever remote is
  showing. Unlocking a phone that still shows Lumo doesn’t count as opening it, and neither does
  coming back within a minute, so a device you just turned off stays off. The setting starts off.
- **Linked power** — On a TV’s page, choose the soundbars its Power button also wakes and puts in
  standby. On a soundbar’s page, choose the TVs its Power button also turns on and off. Turn the link
  on in both places if you want either button to control both.

Until you change a TV’s link, its Power button follows the soundbar chosen in **Volume controls**.
A Samsung TV and a soundbar’s own Power button start with nothing linked.

Lumo waits for the first device to acknowledge the command, then checks the linked one. If HDMI-CEC
has already switched it, Lumo skips the extra command. The link works over your home network, so it
also works with an optical audio cable, and it finishes even if you leave Lumo right away.

Lumo can only turn on a device that stays on your network while it’s off. If one doesn’t respond,
[turn off Eco Mode or Eco Power](setup.md#if-the-remote-stops-responding).

### Keep TV volume in sync with a soundbar

With **Both**, each press changes both devices by one step. If the TV or its speakers are off,
only the soundbar changes. To keep the TV at a percentage of the soundbar’s relative volume instead,
turn on **Keep TV volume in sync with soundbar**. Set the percentage, tap **Save volume controls**,
check the proposed TV level and confirm **Start sync**.

Sync starts off. It follows the soundbar while that TV is selected. It pauses on other remotes and
in groups. [Background controls](apps.md#background-controls) can keep it running when you leave Lumo.

## Optional group remote

With two or more paired devices, you can control a room or the whole house at once.

1. Open **Settings**. Under **Devices**, turn on **Show All devices remote**.
2. Tap the device name and choose **All devices**. Under the volume keys, open
   **Device groups → Create group**.
3. Name the group, check the devices to include and tap **Save group**. Include the soundbar if you
   want it to follow the TV. Group commands go only to checked members, regardless of individual
   TV volume choices.
4. Return to the remote and use **Control group** to select your group or **All devices**.
   Check the member list before pressing Power or adjusting volume.

For example, create a **Bedroom** group with one TV and one soundbar. Select **Bedroom** and tap
**Power on group** to wake just those two devices. Lumo shows which devices replied and remembers
the selected group.

In a group that includes a Samsung TV, Lumo reports which requests finished without errors.
Check the result on each device. A Samsung TV has one power toggle, so **Power off** checks
its state first and skips that key if the TV is asleep or its power state is unknown.

Tap a saved group to rename it, change members or delete it. Devices can belong to several groups.
Deleting a group keeps the pairings. Removing a device removes it from all groups and clears any
empty group. Hiding the group remote keeps your groups on the phone.

## Feedback

Open **Settings → Feedback** or **? → Give feedback**. You can also reach Feedback during TV
setup if you can’t pair. You can report an issue even if the TV is offline.

1. Choose **TV report**, check the model number and pick **Worked**, **Partly** or **Didn’t work**.
   For a Samsung TV, use the full model code on the label. A series name like S90D is too short.
   A short comment about which controls you tried helps us review the result. For ideas or other
   problems, choose **General feedback**. Leave private details out of your comments.
2. If useful, turn on **Include diagnostic log**. This adds version and permission information
   and a short list of check results when available. See [what the log includes](../PRIVACY.md#optional-feedback).
3. Tap **Review report**. Check the exact text, then tap **Open email draft** to address a message
   to **support@lumotv.org**. Check the draft in your mail app and send it if you wish. Support
   will see your email address. **Copy report** also works without a mail app.

After you use a SmartCast or Lumo TV remote on three different days, you may see a small question below the
controls. Lumo asks once on this phone for each model that this version hasn’t confirmed.
Tap the question to give feedback or **×** to dismiss it. The manual options remain available.
Reports are reviewed before any changes to the [model guide](tv-models.csv).

## Phone preferences

**Settings** starts with the selected device’s own options. Below them:

- **Devices** — [add or remove a remote](setup.md) under **Paired devices**, or turn on the
  [All devices remote](#optional-group-remote).
- **App** — **Appearance** and **Background controls**. The latter can keep
  [Home and volume sync](apps.md#background-controls) active,
  [return a TV to its last input](#return-to-the-last-input), and let the
  [phone’s volume buttons](apps.md#phone-volume-buttons) control the TV.
- **Help** — [Feedback](#feedback), and **About Lumo Remote** with connection help, the version and
  an offline copy of the privacy policy.

### Appearance

These choices apply to the TV, soundbar and group remotes on this phone.

- **Theme** previews each choice as you select it. **Lumo TV**, the default, shows a sunrise over
  the lake. Choose **Aurora** for northern lights, **Moonrise** for a violet night sky,
  **Daylight** for light controls or **Evergreen** for the original green look without scenery.
- **True black background** switches off the scenery and turns the background
  and idle keys pure black (`#000000`). The theme still sets the accent colors. Mute and Screen Off
  still turn red. Turn True black off to bring back your theme’s background.
- **Flip controls** swaps the left and right sides of the remote. Settings, the key guide and power
  move to the left, and volume moves to the right. The arrow keys, playback keys, channel keys and
  your shortcut buttons keep their order.
- **Align remote to the bottom** puts any empty space above the remote instead of below it, within
  reach of the hand that holds the phone. The scenery moves up with it and rests on the remote. A remote
  that already fills the screen keeps its place. Flip controls and this option both start off.
- **Show channel controls** adds the [channel keys](#channels-keyboard-and-playback) to TV remotes.
- **Full screen** hides the status and navigation bars. Swipe in from the top or bottom to see them
  briefly. Auto dim and Full screen both start on. Full screen needs Android 11 or newer.
  Android 10 always shows its bars.
- **Auto dim** uses the light sensor to dim Lumo in a dark room. Drag **Dark-room brightness** to
  preview a level from 1% to 30%. It starts at 3%. Lumo keeps a dimmer system setting and leaves
  brightness alone on phones without a light sensor. If you leave during a preview or the phone
  can’t save a change, the slider and Lumo’s window return to the last saved level.
