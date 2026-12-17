# Lumo Remote

> **Status: in development.** Lumo Remote has not been released, and there is no
> download yet. The setup wizard has discovered a real TV and soundbar connected by Ethernet.
> A factory-reset TV also displayed a pairing PIN on its setup hotspot and joined home Wi-Fi.
> Automated tests cover the home-network check and saving the remote with simulated devices.

A free, open-source phone remote for Vizio SmartCast TVs and soundbars, with no ads
and no trackers. Lumo Remote is an independent project, not made or endorsed by Vizio.
Website: <https://lumoremote.app>.

Control multiple Vizio SmartCast TVs and network-capable soundbars directly from a phone on the same home network. The APK contains the Remote, Apps and Settings screens and the device-control code. Pairing and remote controls work directly over the LAN, including when the internet is disconnected.

This Android app controls compatible devices over their local SmartCast API.

The app's source code is licensed under the [Apache License, Version 2.0](LICENSE).

## Screenshots

| TV remote | Picture settings | TV privacy |
| :---: | :---: | :---: |
| [![TV remote with three rows of app shortcuts, soundbar volume, channel keys and Jellyfin playback controls](docs/screenshots/remote.png)](docs/screenshots/remote.png) | [![Picture mode, calibration and input settings](docs/screenshots/picture.png)](docs/screenshots/picture.png) | [![Viewing data, ad tracking and ad replacement controls](docs/screenshots/privacy.png)](docs/screenshots/privacy.png) |

All three screenshots were captured on Android 17. The remote shows Jellyfin playback on a paired TV. The picture and privacy screens use a simulated TV. Select a screenshot to see it at full size. See the [guide to settings](docs/settings.md) and [device groups](#control-a-group-of-devices) for more examples.

## First use

1. Install the APK on a phone running **Android 17 or newer**. Join your home Wi-Fi. The TV and soundbar can use Wi-Fi or Ethernet.
2. Choose **Add a TV** or **Add a soundbar**. If Android asks for Nearby devices access, allow it so Lumo can find and control your devices. If you denied access, tap **Open app settings** and grant the permission there.
3. Select your device in the list. Wired and wireless devices appear together. If yours is missing, try **Search again** or **Enter IP address**. For a device still broadcasting setup Wi-Fi, follow the steps below.
4. For a TV, enter the four-digit PIN shown on the screen. The fourth digit starts pairing. For a soundbar on your home network, tap **Save soundbar remote**.
5. If **Review terms on TV** appears, you can review the SmartCast terms now or come back later. HDMI, volume and the regular remote keys work either way.
6. Open the new remote or choose **Add another device**. Later, use **Settings → Paired devices** to add, select or remove a remote. Removing it from your phone leaves the TV’s own authorized-device list intact.

On each newly paired TV, Lumo tries to disable Viewing Data and Ad Replacement and enable Limit Ad Tracking. Pairing a saved TV again checks its current settings and leaves your choices intact. The setup result counts verified values and lists unavailable or unconfirmed controls separately. Use **Settings → TV privacy** to check the current values. These controls cover what the TV reports and don’t govern individual apps.

### TV apps and the Home button

In **Apps**, **Allow TV apps in Lumo** starts on for each TV. Turn it off to hide TV pins and stop launching TV apps and web pages on that TV. Your shortcuts and Home app stay saved. The switch leaves the TV’s own SmartCast settings and terms unchanged.

When TV apps are off or the TV requires acceptance, **Apps → Home input** replaces **Home app**. Lumo starts with the current enabled input if it’s eligible. Tap the input to choose another one, then tap **Apply**. If the TV is already on SmartCast and no input is saved, choose one first. **Don’t switch inputs** turns the override off.

- Press **Home** to go straight to the chosen input. While Lumo is open, it returns to that input whenever SmartCast opens. It leaves other inputs and each port’s Full UHD Color setting alone.
- In **Settings → Background controls**, turn on **Keep controls active in the background** to keep the return active while using other apps. That TV must be selected individually or be the only TV in the selected group.
- The return pauses while the SmartCast setup guide is open. Once TV apps are allowed and the TV confirms acceptance, your usual Home app setting applies again. An input you chose under **Home app** while TV apps were allowed stays your Home.

### Review SmartCast terms on a TV

When a TV reports that its terms are pending, Lumo disables launching TV apps and TV web pages, including Jellyfin. It also pauses a custom Home app on that TV. Unavailable pins stay in **Apps → On the Remote** and return to the remote in their saved order when the TV is ready. Phone links, editing shortcuts, managing pins, volume sync and your other TVs still work.

1. Tap **Review terms on TV** in setup or in **Apps** on the selected TV’s remote.
2. Tap **Show SmartCast** and wait for the TV to load. Tap **Menu** and use the arrows and **OK** to choose **Network**. Review the terms from Google and VIZIO and your privacy choices on the TV. Lumo leaves SmartCast terms acceptance to the TV.
3. Tap **Check again** to read the TV’s answer. If the TV confirms acceptance and **Allow TV apps in Lumo** is on, its app controls become available. You can close the guide at any time and use **Current input** to return to HDMI.

**Settings → TV privacy** shows the selected TV’s current SmartCast terms status separately from the privacy settings. Tap **Refresh** to check again. If the TV doesn’t answer, this page shows **Couldn’t verify** and Lumo keeps the last known app restriction.

Check **TV privacy** again after accepting the terms. Some TVs change their viewing or advertising settings during this step. If you want to restore the private choices, tap **Apply private settings** and check the results.

On the tested TV, clearing acceptance requires a factory reset. This erases TV settings and pairings. To review that option, hold **Menu** on the TV remote and choose **System → Reset & admin**. Lumo asks for confirmation before sending a reset.

### Check Google Cast after TV setup

On the selected TV’s remote, hold **Menu** and open **Cast Settings**. Lumo shows **Google privacy opt-in** separately from the TV’s Cast terms. Seeing **Off** here does not establish why casting failed. [Google’s Cast setup guide](https://support.google.com/googlecast/answer/7020323) describes how Vizio includes Cast in the TV’s terms screen. [Google’s privacy guide](https://support.google.com/googlecast/answer/6076570) explains optional diagnostic sharing.

**Opting in may share data with Google and may not fix Cast. Lumo can’t undo it.** You can check the receiver without opting in.

1. Tap **Review Google’s Privacy Policy** to open [Google’s policy](https://policies.google.com/privacy) in your phone browser. Returning to Lumo leaves your choices unchanged.
2. If the TV reports accepted Cast terms and offers an editable privacy choice that is off, you can now tap **Opt in on this TV…**. Check the TV model and address. To leave the choice off, tap **Cancel**.
3. To proceed, check **I’ve read Google’s Privacy Policy** and tap **I agree and opt in**. Lumo sends the choice only to this TV, then reads the result back. If the TV doesn’t confirm, **Check result** reads the status again without resending the choice.

**Review Cast setup on TV** stays available after the TV reports the terms accepted. Opening the guide leaves the input alone. Tap **Menu** and select **Network** on the TV. If needed, **Show SmartCast** switches inputs. The TV decides whether to show a prompt. **Check again** reads both answers without submitting a choice. Use **Current input** on the remote to go back to HDMI.

Tap **Check Cast connection** to find and verify the selected TV’s video receiver and ask for its current status. Lumo leaves the current input and playback alone. A response confirms that the receiver is reachable. Streaming a particular page can still fail. See the [Cast screens](docs/settings.md#google-cast).

### Back up or restore TV settings

Choose the TV’s remote, open **Settings → TV settings backups** and tap **Save a copy now**. The button becomes active when Lumo verifies the TV on the local network. Manual copies stay on this phone until you delete them.

With **Automatic backups** on, Lumo keeps a separate copy for each input and picture mode you use on this TV. Lumo checks the active mode while the remote or Picture screen is open, after input changes and edits, and daily. It never changes inputs or cycles through presets to make a backup. To save a particular setup immediately, select it yourself and tap **Save a copy now**. The mode name and input appear at the top of each TV copy.

- **Before a reset**, leave **Back up before resetting** on in **Reset &amp; admin**. Lumo saves a copy before sending your confirmed reset request. A failed save cancels the request. If you plan to reset using the TV itself, save and check a copy first.
- **After a reset**, connect the TV to the network, pair it with the same phone and open its remote. If the TV certificate changed, remove the old pairing before adding the TV again. Lumo keeps the copies. When it recognizes the serial number from a previous pairing, choose **Review settings** or **Later**. Re-pairing for other reasons can also bring up this prompt.
- **To copy to another TV**, pair it with this phone, open its remote and go to **TV settings backups → Another TV of this model**. Choose the source copy. Both TVs must report the same model. Different models have no restore button.
- **To restore**, check the destination and active input. Expand a group to compare values. Choose **Restore all** or **Clear selection**, check the desired groups or individual settings and choose **Restore selected**. Confirm to start. Keep Lumo open. It saves a **Before restore** copy first and reports what changed, what already matched and what it couldn’t confirm.

**To restore a picture mode**, tap **Clear selection** and choose **Picture**. Select **Calibration** separately if needed. Lumo uses the mode name in the copy, even in older backups, and stays on the current input. If a different mode is active, selecting a picture adjustment also selects its saved mode. Lumo checks the name before applying the adjustments.

If the custom mode is missing and the TV supports saving it, choose a **Starting preset** in the review. The TV does not report which preset was originally used. Check the name and preset before confirming. Lumo creates the mode, selects it and verifies your settings. If the TV requires a modified preset to save, Lumo can temporarily apply one selected picture level and restore it on the starting preset. The TV may mark that preset with an asterisk. If the mode is unavailable, Lumo skips its adjustments. If a switch or save fails, the restore stops.

**To undo a restore**, choose the **Before restore** copy for the mode you want to recover. If a confirmed restore switches to a different existing mode, Lumo also saves that mode’s picture settings before editing them. Restoring an earlier copy leaves any newly created mode on the TV.

Lumo also saves the audio, input names, per-port options, captions, privacy and power preferences SmartCast exposes. The TV can lock controls depending on input, signal, firmware or mode. Check skipped controls again after changing modes.

Wi-Fi credentials, PINs, accounts, pairings, terms acceptance, Google privacy opt-in, system information, service and reset commands, test patterns and temporary playback state such as volume, mute and the sleep countdown are excluded. Copies stay on this phone. Clearing app storage or uninstalling Lumo removes them.

<details>
<summary>See the backup and restore screens</summary>

| After pairing again | Saved copies | Choose individual settings |
| --- | --- | --- |
| [![Prompt to review saved TV settings after pairing](docs/screenshots/restore-prompt.png)](docs/screenshots/restore-prompt.png) | [![Copies for this TV and another TV of the same model](docs/screenshots/tv-backups.png)](docs/screenshots/tv-backups.png) | [![Brightness selected with current and saved values side by side](docs/screenshots/choose-settings.png)](docs/screenshots/choose-settings.png) |

Captured on an Android 17 emulator with simulated TVs.

</details>

### Back up or restore soundbar settings

Open the soundbar remote and tap **Settings → Soundbar settings backups**. Lumo keeps the latest and previous distinct settings for each soundbar, shared across inputs. It checks daily and after edits while you use its remote or a TV remote that controls its volume. The **Automatic backups** switch applies only to this soundbar. Tap **Save a copy now** at the top to keep a separate snapshot on this phone.

- **What gets saved** includes supported equalizer, bass, treble, subwoofer, surround and volume leveling settings, input names, language, region, time preferences, TV remote compatibility and Eco Power. A blank input name restores the original port label. Restoring leaves the active source, volume, mute, sleep timer, pairings, Wi-Fi access point and network settings alone.
- **Before a reset**, leave **Back up before resetting** on in **Soundbar settings → System**. Lumo cancels the reset if the backup fails. For a reset using the soundbar’s physical buttons, save a copy first.
- **After a reset**, reconnect the soundbar and open its remote. A reset from Lumo or adding the same soundbar again can bring up **Restore saved soundbar settings?**. Choose **Review settings** or **Later**. A reset outside Lumo can leave a wired soundbar reachable without a new pairing. In that case, open the saved copies manually.
- **To restore**, review the destination. Use **Restore all** or **Clear selection** and choose groups or individual settings. Lumo saves a **Before restore** copy before making changes and checks the result. You can restore that copy to undo changes.
- **To copy to another soundbar**, open the other remote and choose **Settings → Soundbar settings backups → Another soundbar of this model**. Lumo requires a matching model number. A shared display name is insufficient.

<details>
<summary>See the soundbar remote, input names and restore prompt</summary>

| Soundbar remote | Hold Current input to rename a port | After a reset |
| --- | --- | --- |
| [![Soundbar settings below Soundbar tuning](docs/screenshots/soundbar.png)](docs/screenshots/soundbar.png) | [![Input settings with AUX 2 named Radio](docs/screenshots/soundbar-inputs.png)](docs/screenshots/soundbar-inputs.png) | [![Prompt to review saved soundbar settings after a reset](docs/screenshots/soundbar-restore.png)](docs/screenshots/soundbar-restore.png) |

Captured on an Android 17 emulator with a simulated soundbar. Available settings vary by model.

</details>

### When a TV or soundbar changes address

Switching between Ethernet and Wi-Fi or renewing a router lease can give a device a different IP address. Leave its remote open on the same home network. If the saved address stops responding, Lumo searches for the device automatically. A TV remote that controls a soundbar’s volume also looks for that soundbar. You can stay on the TV remote even if both addresses change.

Lumo checks the saved certificate and serial number, then reads the soundbar’s power state or checks the TV’s pairing before saving the new address. Your shortcuts, volume links and saved settings copies stay in place. Lumo never repeats a missed key press.

Automatic recovery needs local device discovery and a unique serial number. For older pairings, open the remote once while the device is reachable so Lumo can learn its serial number. If Lumo can’t verify a single match, it leaves the existing remote alone. A factory reset can erase a TV pairing and requires a new PIN.

### Test the connection or change IP settings

Open **Network** by holding **Menu** on a TV remote or tapping **Soundbar settings** on a soundbar remote. Choose **Network details** for the built-in connection test and any available **IP settings**.

**Changing the address can disconnect the remote.** Check the router for conflicts first. Review the selected device and values before tapping **Apply**. Lumo sends the change once and reports whether it could verify the result. See [Network details](docs/settings.md#network-details) for manual addresses and DHCP.

### Change Wi-Fi on a paired TV or soundbar

1. Select the TV and turn it on. While Lumo can still reach it, hold **Menu** on the remote and open **Network → Change Wi-Fi network**.
2. Pick a network the TV can see, enter its password if needed, and tap **Join network**. Confirm the switch. The remote may disconnect immediately.
3. Join the same network on your phone and return to Lumo. Lumo checks the TV’s identity and the connected network before updating its saved address. If discovery misses the TV, enter its new IP address.

Lumo keeps the pairing and never saves the Wi-Fi password. If the TV fails to join, you may need its physical remote or an Ethernet connection to get back online.

For a saved soundbar, tap **Soundbar settings** directly below **Soundbar tuning** on its remote. Choose **Network → Change Wi-Fi network**. Once Lumo verifies the new address, it keeps the same remote and its volume links. If several devices match, enter the soundbar’s address to identify it.

### Turn off a setup access point

- On a TV remote, hold **Menu** and choose **Network**.
- On a soundbar remote, tap **Soundbar settings → Network**.

If the device reports **Wi-Fi access point is on**, choose **Turn off access point** and confirm. The button appears only when the device reports a known state and offers the matching action. Your Ethernet connection and saved home Wi-Fi settings stay in place.

Lumo sends one stop request and checks for three consecutive **Off** readings. Keep **Network** open to see whether the device starts broadcasting again. Some TVs continue reporting **On** even after acknowledging the request. Lumo shows that result and leaves the TV’s Wi-Fi mode alone. See the [TV network screen](docs/screenshots/tv-network.png) and [soundbar network screen](docs/screenshots/soundbar-network.png).

### Connect a device using its setup Wi-Fi

1. On the **Add a TV** or **Add a soundbar** screen, choose **Connect using the TV’s setup Wi-Fi** or **Connect using the soundbar’s setup Wi-Fi**. You can do this while Lumo is searching your home network.
2. Turn on the device. Tap **Connect to TV** or **Connect to soundbar** as soon as its setup screen or lights appear. Choose the matching VIZIO network in Android’s prompt. A TV may show a name starting with **VIZIOCastDisplay**. Enter the PIN for a TV.
3. Pick your home network and enter its password if required. Tap **Join network**. Lumo sends the password directly to the device and never saves it.
4. Lumo releases the setup network and looks for your device on the home network for up to three minutes. If SmartCast is updating, wait for the update to finish. Use **Check again** or **Enter IP address** if the search stops.

If the device’s network doesn’t appear, try **Use Wi-Fi settings instead**. Join the setup network in Android settings and stay connected without internet. Lumo requests a TV PIN when you join. For a soundbar, return to Lumo and tap **I’m on the soundbar’s Wi-Fi**. After **Join network**, switch the phone back to your home Wi-Fi.

- **TV shows no PIN.** Tap **No PIN on the TV?** for help. If the language screen is visible and the TV has rear **INPUT** and **VOL +** buttons, hold both for about ten seconds. Release when the screen changes. To leave store demo, hold the rear **INPUT** button. Then tap **Request new PIN**. If setup Wi-Fi disappears, restart the TV and connect promptly, or connect an Ethernet cable to the router and find the TV on your network.
- **Soundbar doesn’t respond.** Press Power on the soundbar. Check for lights when you press Volume up. If there’s no response, unplug the soundbar for 30 seconds, plug it back in and turn it on.

## Controls

See [Where to find each setting](docs/settings.md) for the TV, soundbar and phone controls.

The remote opens with **Apps** (the grid) at the top left and **Settings** (the gear) at the top right. Apps is available even when nothing is pinned. Tap the device name or swipe left or right to switch remotes. Wider screens also show arrows. The list distinguishes identical models by address. Use the individual remote to edit that device’s settings. The optional **All devices** remote is off by default.

Tap a button to use it. Press and hold one of the controls below to open its settings without sending the usual command. Use Back to return to the remote. Tap **?** next to **Settings** for a guide to the icons and buttons.

| Hold | On a TV | On a soundbar |
|---|---|---|
| Volume +, Volume − or Mute | TV audio and equalizer | — |
| Volume meter | Volume controls for the TV and soundbar | — |
| Current input | Input names, visibility and Full UHD Color | Rename soundbar inputs |
| PIC | Picture | — |
| Menu | More TV settings, including System, Network and Timers | — |

For TV information, hold **Menu** and choose **System → System information**. For the soundbar’s system controls, tap **Soundbar settings → System** below **Soundbar tuning**. Tap the moon to set a sleep timer on either remote.

On a soundbar that supports naming, hold **Current input**, tap **Rename** for the port and enter up to 24 characters. Clear the field to go back to the original label. Names are stored on the soundbar. A normal tap still selects the input.

The playback row appears only on **SmartCast**. Tap **Rewind** or **Fast forward** once for a single press. Hold to repeat and release to stop sending presses. The TV app controls the speed and whether playback resumes. If the video stays paused, tap **Play**. The TV doesn’t report playback status, so the **Play/Pause** icon follows your taps. **Stop** sends **Back**, which some apps use for navigation.

During Jellyfin playback, the icon follows the player. The title and episode appear beside the time and playback status when space allows. Drag the bar to seek. Seeking keeps the player’s pause state. **Stop** ends the video.

Each remote uses the controls its device currently allows. **Tuning**, **Closed Captions** and per-input picture adjustments can still work when a TV marks their menu inactive. Use **Check availability** on a picture page or **Refresh** in a menu to check again. The [control review](docs/smartcast.md#tv-and-soundbar-control-review) covers supported controls and remaining restrictions.

- **Power.** Lumo enables Quick Start during pairing on TVs that offer it. Hold **Menu** and choose **System → Power Mode** to change it later. Eco Mode can disconnect the TV in standby. If that happens, use the power button on the TV. Until the TV confirms it is on, TV keys, TV launches and TV settings stay disabled. Power, phone links and volume routed to a reachable soundbar remain available.
- **Channels and number pad.** These start hidden. For a TV with a tuner, select that TV and turn on **Settings → Show channel controls**. Return to **Remote** to use **CH−**, **Number pad** and **CH+** below the direction pad. Each digit goes straight to the TV. For a subchannel, tap **7**, **−**, **2**, then **OK**. **Previous channel** returns to the last station. The choice is saved separately on this phone for each TV. Soundbar and group remotes never show these keys.
- **Inputs.** Tap **Current input** and choose a source. Each visible HDMI port has one button. Switching inputs keeps the port’s existing settings. When the TV reports an HDMI signal, the remote shows its resolution below the input name, with the refresh rate and HDR or SDR when available. The display updates automatically while the remote is open.
- **Hidden inputs.** Hold **Current input**, choose a port and set **Hide From Input List** to **Hidden** or **Visible**. A hidden port stays in settings and can still appear as the current source. Lumo leaves it out of the input picker and Home choices. If you hide your saved Home input, Lumo remembers it and resumes using it when you make it visible again.
- **Chromecast.** On TVs with SmartCast and TV apps enabled, tap **Chromecast** in the input list for the built-in Google Cast wallpaper. **SmartCast** still opens the Vizio screen. Lumo verifies the TV’s Cast receiver, opens an empty session and closes it without sending media. It leaves an existing cast alone. The wallpaper can take a few seconds to appear.
- **Full UHD Color.** Hold **Current input**, choose the HDMI port and open **Full UHD Color** if available. This setting can enable 4K at 60 Hz. A device can send a lower resolution while the setting is on. Lumo leaves it alone when the signal changes. The TV can temporarily lock the setting while still allowing you to select the port.
- **Keyboard.** Select a text field on the TV, then tap **Keyboard**. Lumo sends edits live, up to 200 printable English letters, numbers, spaces or symbols at a time. Backspace also deletes on the TV when the phone field is empty. Dismiss the phone keyboard to return to the handset.
- **Auto dim.** Lumo uses the phone’s light sensor to dim its own window in a dark room, even while you press buttons. Normal brightness returns in brighter light or when you leave Lumo. This starts on for all remotes. Turn it off under **Settings → App settings → Auto dim**. The **Dark-room brightness** slider under the switch sets how bright Lumo stays in the dark, from 1% to 30% of full brightness (it starts at 3%). Dragging it previews the level on the screen. A phone already set dimmer than the chosen level keeps its own brightness. Phones without a light sensor keep their usual brightness.
- **Full screen.** Lumo hides Android’s status and navigation bars by default, including in Apps, Settings and setup. Swipe in from the top or bottom edge to show the bars briefly. To keep them visible, turn off **Settings → App settings → Full screen**. Lumo remembers your choice on this phone.
- **Soundbar.** Select its own remote for power, volume, mute, input and tuning. Surround and volume leveling appear as switches when the bar offers On and Off. Additional modes appear in **Soundbar tuning**. Open **Soundbar settings → Cast Settings** to edit the names the bar makes available.
- **Screen.** Tap the screen icon to listen with the picture off. A red button with a white check shows that the TV accepted the request. Tap the same button again or press **Exit** to bring the picture back. A brief amber flash means the TV didn’t confirm the change. Lumo remembers the last confirmed request for each TV even after you close the app. The TV doesn’t report its screen state, so changes made with another remote can leave the indicator out of date.
- **Picture and device menus.** Hold **PIC** for presets, custom modes, calibration and screen size. If the TV disables a picture setting, Lumo shows the value without letting you change it. See the [picture comparison](docs/picture-compatibility.md) for Game Low Latency, Color Space and steps to recover from green bars at 4K and 60 Hz. **More TV settings** and **Soundbar settings** show additional controls reported by that device.
- **Help and privacy.** Open **Settings → About Lumo Remote** for connection help, version and the offline app privacy policy. The policy is also available before pairing.

### Picture modes and timers

Tap **PIC** to see the current picture mode or tap the moon to check the sleep timer. Lumo reads both when you enter the remote and after an input change. Opening a list shows its last choices while Lumo checks the device for changes. Reopen the list to check an adjustment made with another remote.

Before deleting or resetting a mode, check its name in the confirmation. Lumo cancels if the TV changes input or mode. **Calibration** can offer **Reset Color Tuner** when the TV allows it. Save a settings copy before clearing calibration values.

If saving a new mode is interrupted and Lumo can’t verify restoration, check the preset and settings listed in the warning.

### Control a group of devices

1. Turn on **Settings → App settings → Show All devices remote**. The remote appears when at least two devices are paired.
2. Tap the device name on your remote and choose **All devices**. Below the volume keys, tap **Device groups → Create group**. Give it a name, check its members and tap **Save group**. You can use a device in several groups.
3. Return to the remote and use **Control group** to choose a saved group or **All devices**. Check the member list before pressing Power or volume.

For example, put your bedroom TV and soundbar in a **Bedroom** group. Select **Bedroom** and tap **Power on group** to wake those two devices. Other rooms stay as they were. Lumo reports which members answered and remembers the selected group when you reopen the app.

Tap a saved group in **Device groups** to rename it or change its members. Deleting a group keeps its pairings. Turning the switch off hides the group remote and keeps your groups.

<details>
<summary>See how to set up two rooms and control one at a time</summary>

| Saved groups | Choose devices | Control one room |
| --- | --- | --- |
| [![Living room and Bedroom groups](docs/screenshots/groups.png)](docs/screenshots/groups.png) | [![Choosing the TV and soundbar in one room](docs/screenshots/group-members.png)](docs/screenshots/group-members.png) | [![The Bedroom group with two replies to Power off](docs/screenshots/group-remote.png)](docs/screenshots/group-remote.png) |

Captured on Android 17 with two simulated TVs and two simulated soundbars.

</details>

### Choose what the TV remote controls for power and volume

Hold the vertical volume meter beside the TV volume keys to open **Volume controls**. On narrow screens, hold the volume readout below the keys. The badge shows the selected output. The screen means **TV**, the bar with two speakers means **Soundbar**, and the chain link means **Both**. This choice also determines what the TV’s **Power** button controls. With one soundbar paired, a TV without a saved preference defaults to that bar.

- **TV** sends power only to this TV.
- **Soundbar** or **Both** sends the TV’s power request first. After the TV acknowledges it, Lumo checks the assigned soundbar and requests standby or wake if needed. This works over the local network even with optical audio. If HDMI-CEC already put the bar in the requested state, Lumo skips the extra command.
- The soundbar’s own **Power** button controls only that bar. Standby may take several seconds. Wait for **Standby** before waking the bar. If it loses network access, check **Soundbar settings → System → Eco Power**. Lumo leaves that preference alone.

Select the intended soundbar if you have several. Removing that soundbar returns the affected TV to its own speakers for volume commands. A TV already using its own speakers keeps that destination even when only one soundbar remains.

With **Both**, each volume press adjusts both devices by one step while the TV and its speakers are on. Otherwise only the soundbar changes. Proportional sync starts off. To use it, select **Both**, turn on **Keep TV volume in sync with soundbar**, adjust the percentage and review the proposed TV level before confirming **Start sync**. Sync follows the soundbar’s relative volume while that individual TV is selected. Lumo waits for stable readings and checks the selected devices and sync setting again before each adjustment. The **All devices** remote always uses group commands.

### Apps, shortcuts and Home

Each TV has its own pinned apps, button names, order and Home choice. Existing TVs keep their previous choices when you update. The remote shows all available pins in their saved order. Extra pins add rows. Swipe up to reach the lower controls when the remote extends past the bottom of the screen.

- **Apps → Search** finds TV apps, saved shortcuts, pin names and suggested Chromecast sites together. Open **Apps → Chromecast** to browse the [suggested sites and controls](docs/casting.md#suggested-sites). Tap **Add** to review the address, change the name or turn off pinning before you save. The suggestions are built in. Searching them contacts no sites.
- The first TV pairing starts the U.S. catalog download. Lumo checks for changes daily while in use and caches icons as they appear. **Update app list** checks immediately. Without internet the last downloaded catalog stays available. A soundbar-only setup skips the catalog.
- Choose **Apps → Shortcuts → Add shortcut**. Select **TV web page**, **Phone browser** or **TV mode via Cast** and enter the name and web address. Open **Apps → On the Remote** and choose **Reorder pins** to change their order. New installs have no custom websites or servers.
- The badge in the top right of each shortcut shows where it opens. A green screen opens the app or page directly on the TV. An amber screen with waves casts a page or an app from your phone to Chromecast. A blue phone opens the link in your phone’s browser, even when the TV is off. Tap **?** on the remote to see the three symbols.
- **Web address** starts with `https://`. Type a domain and optional path, or paste a full link. The selector follows the pasted link and removes any repeated prefixes. TV web pages and phone links also support `http://`. TV mode via Cast always uses `https://`.
- **Apps → Home app** lets you replace SmartCast Home with a catalog app, a TV shortcut or one of the TV’s inputs. Select a choice and tap **Apply**. Choose **Use SmartCast Home** to restore the default. Lumo saves the choice for this TV. On the optional **All devices** remote, it runs only if the current group includes exactly one TV.
- The TV’s inputs are listed above the apps as **Input: name** while the TV is on. With an input chosen, **Home** switches straight to it, and while Lumo is open the TV also returns to it when it reaches SmartCast Home. TV apps keep working, because only the SmartCast Home screen triggers the return. The input is saved for that TV. Your Home app stays saved for your other TVs.
- Open **Settings → Background controls** to keep Home or volume sync active after leaving Lumo. This is optional. Stop it with the switch or the notification’s **Stop** action. With notifications denied, use the switch. The service pauses without an eligible task.
- Long-press the launcher icon for **Paired devices** or **Apps**.

### Cast an app

1. Select one TV. In **Apps → Chromecast**, tap **Pin** next to **Cast an app** to add the button to this remote. You can also use **Search** to find it.
2. Tap **Cast an app** on the remote or in Apps. Choose the app in Android’s sharing prompt and approve sharing. Android asks each time. Canceling leaves the TV alone.
3. Use the app on your phone. People watching the TV can see the shared app. Sound stays on your phone. Some apps or protected videos may show a blank picture.
4. Stop from Android’s sharing indicator, the notification’s **Stop** action or **Stop casting** in Lumo. You can use the indicator or Lumo even if notifications are off. Switching TVs or closing Lumo from Recents also ends the session.

This needs TV apps enabled and a working Cast video receiver on that TV. Lumo uses the [same receiver checks as website casting](docs/casting.md#how-the-destination-is-chosen). The **Chromecast** input still opens the wallpaper.

### TV mode via Cast (experimental)

Use **TV mode via Cast** for a site that’s too demanding for the TV’s browser. Lumo runs the site on your phone. Its remote controls stay on the phone while the selected TV’s built-in Google Cast receiver displays the page. This needs a working video receiver that supports mirroring. Existing Cast pins work without editing.

1. Select the TV’s remote. In **Apps → Shortcuts → Add shortcut**, choose **TV mode via Cast** and enter an HTTPS page designed for keyboard or TV navigation. Only shortcuts saved in this mode use Cast. **TV web page** and Jellyfin shortcuts open directly on the TV.
2. Tap the shortcut or its pin. Lumo checks the TV’s Cast ID and network address and connects directly. It opens the site only after that receiver acknowledges video. Speakers, other displays and groups are skipped.
3. Use the arrows, **OK**, **Back** and the keyboard to control the site. **Tab** moves to the next control and **Shift+Tab** goes back. Tap the page name above the pins or its highlighted pin and choose **Close page** to stop. Keep Lumo open. Leaving the app, switching TVs or losing the receiver ends direct sharing.

Sound goes to the selected TV automatically when the page plays audio. Lumo mutes only the cast page on your phone. It leaves the phone’s volume and other apps alone and needs no microphone or screen recording permission. If the receiver accepts only video or a site restricts audio, you’ll get a silent picture. Some embedded players and media served from other sites have this limitation.

On **Spelunkr**, the guide can start with a muted preview. Press **OK** to watch. For supported public Internet Archive videos, Lumo decodes the soundtrack on the phone from the same video the player loads. It follows the player’s pause, mute, volume and playback position. There’s no separate audio download or media lookup on the TV.

People watching the TV can see what you enter. The site can save cookies and sign-ins on this phone and load embedded resources over HTTPS. The main page stays on the saved site. Lumo disables downloads, file access and third-party cookies. Protected media may be blank or silent. TV apps must be allowed for that TV, and automatic Home return pauses while casting.

**If the TV doesn’t answer**, [check the TV’s Cast setup](#check-google-cast-after-tv-setup), internet connection and software updates. Discovery can still work when the receiver can’t start a session. See [Vizio’s Cast troubleshooting steps](https://www.vizio.com/en/blogs/2025/apr/google-cast-update). Lumo doesn’t send the website to the TV browser or try another screen on its own.

If direct casting fails, **Use Android’s display picker (picture only)** can show a silent page on a separate Android presentation display. In **Android Cast settings** select your display and share Lumo Remote only. Return to Lumo and check the display before choosing **Show page on TV**. Disconnect this manual connection through Android.

## Jellyfin setup

**Just want to open Jellyfin?** Choose **Apps → Shortcuts → Add shortcut → TV web page** and enter the full Jellyfin Web address. You can navigate with the TV keys without an API key.

**For a playback timeline, Play/Pause, Stop and seeking from Lumo**, use the Jellyfin shortcut. It requires a Jellyfin API key. The TV and phone can use different addresses for the same server.

1. Choose **Apps → Streaming services → Jellyfin**. Give the shortcut a name you’ll recognize on the remote.
2. In **Web address the TV opens**, enter the player page the TV can reach, such as `https://media.example.org/web/`. If the TV shows the desktop layout or loses focus, try the [optional lumo-remote.html helper](docs/jellyfin-tv-helper.md). The helper is independent of the API key.
3. In Jellyfin’s **Dashboard → API Keys**, create a key named **Lumo Remote**. The key grants server access. Lumo uses it to identify playback on this TV and send controls. Keep the key private.
4. In **Server address the phone uses**, enter the server’s base address without `/web/`. Keep any server prefix. For example, `https://media.example.org/jellyfin/web/` becomes `https://media.example.org/jellyfin`. The phone can also use a local address such as `http://jellyfin.local:8096`. On a phone, `localhost` means the phone itself.
5. Paste the key only into **API key**. HTTP sends it unencrypted. Use HTTP only on a trusted private network. Internet addresses require HTTPS. Tap **Test API connection** to check the phone’s access, choose **Pin to Remote** if desired and tap **Save**.
6. Open the shortcut. Lumo may show **Jellyfin** while the TV is still loading. Wait for the sign-in screen or your library. If the TV shows a code, enter it under **Settings → Quick Connect** in a signed-in Jellyfin client.
7. Start a video. The timeline appears automatically once Jellyfin reports playback on this TV. While you sign in or browse, the regular TV keys stay available. If Lumo loses the player, tap **Check player** or choose **Use TV keys**. Switching inputs clears the playback panel.

Lumo checks the paired TV address first. If a proxy hides that address, Lumo can recognize the TV model reported by Jellyfin Web. That model must identify a single paired TV and a single browser session.

Under **Advanced options**, add only addresses unique to the selected TV. Leave shared router and proxy addresses out. When two TVs use the same server, select each TV and edit the shortcut to enter its own addresses. If you upgrade with multiple TVs paired, older server-wide addresses stay inactive until you enter them for the right TV.

To change a server, choose **Apps → Shortcuts → Edit**. Leave the key blank to keep it for the same server address. Use **Add Jellyfin server** there to create a separate shortcut for another server. **Remove server from this phone** removes its shortcut and saved key. Revoke the key in Jellyfin to invalidate it.

**Advanced options → TV helper setup guide on GitHub** opens the [installation guide](docs/jellyfin-tv-helper.md) in an external app without sending server details or keys.

## SmartCast reference

See the [local commands and menu reference](docs/smartcast.md) for keys, pairing, picture controls, inputs, audio and the TV and soundbar menu inventories. It explains how live device flags affect the controls Lumo offers.

## Roadmap

- **Custom TV web player** — Explore using Lumo Remote to control the browser and media
  player being developed for older SmartCast TVs in the separate Lumo TV project.
- **Phone-rendered websites** — Check native Cast mirroring on more TV receivers and sites.
  See [Cast implementation and verification](docs/casting.md) for current coverage.

## Build and verify

Lumo requires Android 17 (API 37) or newer for installation and testing. Build with the Gradle wrapper, Android SDK platform 37.1 and JDK 21. Set the SDK directory in your local Android Studio configuration or in an untracked local.properties file.

```sh
./gradlew testDebugUnitTest lintDebug assembleRelease
git diff --check
```

Local verification builds an unsigned release APK. To sign for distribution, supply the dedicated external keystore through `REMOTE_RELEASE_STORE_FILE`, `REMOTE_RELEASE_STORE_PASSWORD`, `REMOTE_RELEASE_KEY_ALIAS`, and `REMOTE_RELEASE_KEY_PASSWORD` in the build environment. The build validates the key and rejects Android debug credentials. Keep the keystore and passwords in private storage.

The setup wizard, device remotes, app catalog and settings are native Jetpack Compose Material 3 screens. Kotlin ViewModels call the device domains on background workers. Navigation keys and live typing share an ordered worker independent of launches, Wi-Fi scans and downloads. Paired devices, saved shortcuts and cached artwork keep their existing on-disk formats. The release uses Android’s code and resource shrinker and supports every device architecture with one APK.

Catalog and icon downloads require HTTPS. Jellyfin also supports HTTP for RFC 1918 IPv4 addresses, IPv6 unique-local or link-local addresses, and .local names that resolve only to those addresses. Phone shortcuts and the optional [Google Privacy Policy](https://policies.google.com/privacy) open in the phone browser. The policy link opens only when tapped and contains no pairing information. A TV mode via Cast page loads in Lumo’s own browser view over HTTPS only, and its documents stay on the saved site. Catalog requests and redirects are restricted to the catalog host, artwork to the artwork host, and custom icon requests to the saved site's origin. See [the privacy policy](PRIVACY.md) for destinations and local data retention.

Use a physical Android 17 phone for device checks. Keep test data and pairings separate from the installed app. The [Cast verification notes](docs/casting.md#verification-and-limits) describe the phone-only audio and video checks. The [read-only audit](docs/smartcast.md#optional-read-only-audit) compares menu permissions on individually paired devices.

<details>
<summary>Archived desktop simulator notes</summary>

The legacy smoke harness is outside the current test workflow. Never point it at a physical phone. It assumes a disposable virtual device and can clear app data.

It used simulated SmartCast and Jellyfin servers for setup, device controls, settings, backups, network changes and recovery. The desktop panel and its test Wi-Fi networks were confined to that environment.

The emulator opens Lumo at first-time setup with two factory-reset devices, both powered on with Ethernet unplugged and Wi-Fi enabled. Select **Add a TV** or **Add a soundbar** and allow nearby access if prompted. Each device has its own cable, Wi-Fi radio, and remembered password.

| Simulated device configuration while powered on | What the device does |
|---|---|
| Ethernet plugged in | Connects to the home LAN. A previously saved Wi-Fi password survives. |
| Ethernet unplugged, Wi-Fi on, password saved | Automatically joins **Test Wi-Fi**. |
| Ethernet unplugged, Wi-Fi on, no saved password | Broadcasts its own setup hotspot. |
| Ethernet unplugged, Wi-Fi off | Goes offline and keeps its saved password. |

On either device card, change **Ethernet cable plugged in** or **Wi-Fi radio on** to test a connection change. **Saved password for Test Wi-Fi** lets you preload or forget that device’s test credentials. Completing Wi-Fi setup in Lumo checks the password and updates this same control automatically. Search again in Lumo to refresh the list of devices on the home network.

Android’s Wi-Fi settings and the desktop panel use the same three network names. Only **Test Wi-Fi** provides internet access. The simulator disables mobile data and blocks Ethernet and IPv6 fallback inside the disposable emulator. Your computer’s network settings stay unchanged.

| Wi-Fi name | What the emulated phone can reach |
|---|---|
| **Test Wi-Fi** | Internet and the simulated devices that have joined the home network |
| **VIZIO TV Setup** | The simulated TV only |
| **VIZIO Soundbar Setup** | The simulated soundbar only |

The three networks exist only inside the emulator. Android can join them without a password. When Lumo asks for the home Wi-Fi password during device setup, enter `fixture-only`. Both simulated devices check it and reject an incorrect password.

For hotspot setup, use **Connect to TV** or **Connect to soundbar** and choose the matching network in Android’s picker. You can also choose **Use Wi-Fi settings instead** and switch networks in Android settings or the desktop panel. Stay connected when Android reports no internet. A setup network appears while its device is broadcasting. Android may briefly cache older scan results.

The TV shows the pairing PIN in its card. If its language screen hides the PIN, open **Button combinations…** and click **Input + Volume Up**. **Hold Input** exits store demo. Once the device joins home Wi-Fi, it closes its hotspot and the simulated phone reconnects to **Test Wi-Fi**.

To try the terms guide on the simulated TV, open **Review terms on TV** in setup or **Apps**. Tap **Show SmartCast**, then **Menu**. Press **OK** twice to reach the simulated choice. The simulator starts on **Skip**. Use the arrows and **OK** to choose, then tap **Check again**. A simulated TV reset clears the choice.

To try the simulated tuner, select **Antenna** in the TV input picker and enable **Settings → Show channel controls**. The desktop TV shows the channel and any digits you enter. Try **7‑2**, **OK** and **Previous channel**. The simulated channel list is for testing. Physical tuner behavior depends on the model and available stations.

The power, input, volume, soundbar Bluetooth and **Button combinations…** controls work offline. **Factory reset TV** and **Factory reset soundbar** restore the selected device’s defaults, forget its home Wi-Fi, and keep its Ethernet cable in place. The physical button sequences and the factory-reset action in Lumo’s device settings perform the same reset. **Restart wizard** clears the emulator’s Lumo data and preserves both devices. Closing either main window ends the disposable session.

</details>

## Website

`site/` is the static source of <https://lumoremote.app>, hosted on Cloudflare Pages: the landing page,
the public privacy policy (`site/privacy/index.html`, kept in step with `PRIVACY.md`) and response
headers (`site/_headers`). It loads no scripts or third-party resources. `lumoremote.com` redirects to it.

Deploy with `tools/deploy-site.sh`. Without arguments it is a dry run that checks credentials and lists the
files. `--apply` deploys `site/` exactly as committed, after it has been pushed to `origin/main`, then checks
the live pages against it. The script needs a Cloudflare API token that can edit Pages on the owning account.
