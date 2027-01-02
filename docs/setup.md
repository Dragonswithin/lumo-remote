# Connect a TV or soundbar

[Back to Lumo Remote](../README.md) · [Remote controls](settings.md) · [Apps and Home](apps.md) · [Backups](backups.md)

Pair over Wi-Fi first. Use a phone running Android 10 or newer.
Your TV or soundbar can connect to the same router over Wi-Fi or Ethernet.

[Check your TV model](https://lumotv.org/remote/compatibility/).
The Vizio **M60-D1** and **V555-H1** are confirmed. A tester reported partial support
on the **M75Q6-L4** with version 1.4.0. Samsung testing is open.

- **Already connected to the router?** [Add the device](#add-a-device).
- **Samsung TV?** [Pair with the TV’s Allow prompt](#samsung-tv-preview).
- **Connected but missing the code?** [Get the pairing PIN](#get-the-pairing-pin).
- **Stuck on the language screen without a remote?** [Start with the buttons on the TV](#set-up-a-tv-without-a-remote).
- **New or factory-reset device?** [Use its setup Wi-Fi](#use-the-devices-setup-wi-fi).
- **Already paired?** [Change Wi-Fi](#change-wi-fi) or [get the remote working again](#if-the-remote-stops-responding).
- **TV running Lumo TV?** [Set up Bluetooth control](#control-without-wi-fi-on-lumo-tv) while Wi-Fi is available.

## Add a device

1. Turn on the TV or soundbar. Open Lumo and choose **Add a TV** or **Add a soundbar**.
   If you already have a remote, start in **Settings → Paired devices**.
2. On Android 17 or newer, allow **Nearby devices** so Lumo can find and control devices on your
   network. Earlier Android versions don’t ask during network setup. If you previously denied
   access, tap **Open app settings → Permissions → Nearby devices → Allow**.
3. Lumo searches for about 15 seconds. Tap your device’s name. If it’s missing, tap **Search again**
   or **Enter IP address**. Use the address from your router and tap **Connect by address**.
4. For a SmartCast or Lumo TV, review [the setup choice](#what-changes-on-the-tv) before entering
   the PIN from the TV. The fourth digit submits it. For a [Samsung TV](#samsung-tv-preview), choose **Allow** on the TV.
   For a soundbar, tap **Save soundbar remote**.
5. Open the remote or choose **Add another device**. If **Review terms on TV** appears, you
   can skip it and still use HDMI, volume and the regular remote buttons.

To switch remotes, tap the device name or swipe left or right. If two devices have the same model name,
check the address beside each one.

### Updating a phone with saved remotes

Install the update over your existing app. When you first open version 1.12.0, Lumo encrypts your
saved remote file using Android Keystore. It checks a copy before replacing the original.
Your pairings, Jellyfin connections and shortcuts should carry over without asking for new keys.
Once the upgrade succeeds, older versions can’t read the file.

If Lumo can’t open your remotes, unlock the phone, make sure it has free space and tap **Try again**.
Keep the app installed. Clearing storage or uninstalling erases your local data. If Android permanently
loses the encryption key, Lumo TV Labs cannot recover it. You would need to pair again and set up
any Jellyfin connections again. [Settings exports](backups.md) leave out pairing tokens and API keys.

### Samsung TV preview

Start with the TV on and already connected to your home network. Have its remote ready.
The TV must accept [encrypted phone control](#which-samsung-tvs-to-try) on port 8002. Lumo uses no SmartThings cloud
or Samsung account. [Samsung testing](development.md#samsung-tvs-over-the-home-network)
used Android 10 through 17 emulators and simulated TVs. Physical phones and Samsung TVs
remain unverified for this preview.

In **Add a TV**, select the TV or enter its address as above. Check the model Lumo shows.
Choose **Allow** on that TV when it asks about **Lumo Remote**. Lumo saves the pairing
on this phone after approval. You can now use the [Samsung handset](settings.md#samsung-tv-preview).

If the prompt disappears, tap **Try again**. A TV that never shows a prompt may have blocked
the phone or may lack support for this connection. If it asks on every connection, look for
**Device Connection Manager → Access Notification → First Time Only** on the TV.

Lumo explains when a TV responds but never offers this pairing method.
Finding the TV is only the first step. Lumo still needs a token from the encrypted connection.
If pairing succeeds but the TV omits power or its MAC address, see
[Samsung power and network wake](settings.md#samsung-power-and-network-wake).

If the TV forgets this phone, tap **Pair this device again to restore access** on the remote
or in **Apps**, then choose **Allow** on the TV. This keeps your pinned apps.

When the TV changes addresses, Lumo can find it again while its remote is open if it advertises
a compatible service and reports the same certificate and hardware address. Otherwise, enter its
new address in **Add a TV**. Lumo refuses a changed certificate. Check which TV you’re connecting
to before removing the old pairing and adding it again.

#### Which Samsung TVs to try

Look for the full model code and software version under **Settings → Support → About This TV**.
You can also find the model code on the TV’s label. [Find the model year](https://www.samsung.com/au/support/tv-audio-video/what-model-year-is-your-samsung-tv/)
and [check the model list](https://lumotv.org/remote/compatibility/#samsung).
No physical Samsung TV is confirmed with Lumo yet. In the
[emulator tests](development.md#samsung-model-profiles), 133 of 166 profiles paired and
reconnected. Your TV must offer encrypted pairing and approve this phone.
If your TV pairs but tapping **Power** opens a choice or asks for a MAC address, check
[which models showed these options](settings.md#samsung-models-with-missing-power-or-wake-information).

| TV | What to expect |
| --- | --- |
| 2017 | Try M, MU, Q7F, Q8C, Q9F and first-generation Frame LS003 sets that offer **Allow**. They may leave out power status or the MAC address. |
| 2018–2023 Tizen TVs | Good first candidates include the N, NU, RU, TU, AU, BU and CU series, QLED and The Frame. Try pairing and keys first. |
| 2024 and newer | The lab includes OLED, QLED and Frame examples through 2026. Some firmware versions refuse the encrypted connection. |
| 2016 | Mixed. A TV that requires a legacy PIN or only offers port 8001 cannot pair. |
| 2015 and older, or non-smart TVs | Expect no support. Lumo does not use the older remote protocols or infrared. |

The [33 discovery-only profiles](#discovery-only-samsung-profiles) below identify themselves
without approving a remote. Even two TVs on the same platform can differ. In the 2017 examples,
[UE55MU6120](https://community.home-assistant.io/t/samsung-smart-tv-no-control/32914?page=9)
paired in the emulator and [UE55MU6172](https://community.home-assistant.io/t/control-newer-samsung-tvs/29895?page=2)
stopped at discovery. The [model list](tv-models.csv) includes the evidence for each example.
Firmware and region matter even if the model number matches.

Lumo reads the TV’s description over HTTPS, then asks for permission over an encrypted
WebSocket on the same port. The TV must return a pairing token after **Allow**. A TV showing
up in search or working with SmartThings alone does not establish compatibility. Never open
a port on your router. The Frame’s Art Mode is outside this preview.

Please [report](settings.md#feedback) your full model code, whether you saw **Allow**,
which keys worked and whether you could reconnect. Leave out serial numbers, network addresses
and pairing codes.

##### Discovery-only Samsung profiles

| Reported software group | Models that did not pair in the emulator |
| --- | --- |
| 2015 | UA75JU6400, UE32J6330, UE40JU6510, UE43J5500, UE48J5500, UE48J6200, UE48J6300, UE48JU6400, UE48JU6500, UE48JU7000, UE50J6200, UE55JU6410, UE55JU7000, UE65F9000, UE65J6200, UE65JU6000, UE65JU6500, UN55JS8000 |
| 2016 | UE32K5579, UE32K5600, UE40KU6075, UE43KS7590, UE43KU6079, UE49KS7000, UE55KS8005, UE55KS9000, UE55KU6072, UE65KS8005, UE65KS8090, UN40KU6300, UN55KU6290, UN65KU6300 |
| 2017 | UE55MU6172 |

The year describes the TV software in the example. For instance, the older
[UE65F9000](https://www.whathifi.com/samsung/ue65f9000/review) appears here because its
[sample reply](https://github.com/mmende/homebridge-samsungtv-control2/issues/38) reports the 2015 group.

### What changes on the TV

New SmartCast pairings start with **Pair only**, including when the TV is joining your Wi-Fi.
Lumo keeps the TV’s power mode and privacy settings. This is also what happens when you pair
a saved TV again. Samsung pairing leaves the TV’s settings alone.

Choose **Pair and adjust** before typing the PIN if you want Lumo to try these changes.

- **Quick Start** lets the phone wake the TV over the network and can increase standby power.
- On supported TVs, Lumo asks to turn **Viewing Data** and **Ad Replacement** off and
  **Limit Ad Tracking** on. The setup summary shows what the TV confirmed.

If the TV accepted the PIN but the phone could not finish saving, **Retry save** keeps the
choice made with that PIN. Requesting a new PIN starts again with **Pair only**.

Lumo saves the pairing and checks that the TV is on before applying the optional changes.
If power cannot be confirmed, turn on the TV and choose **Retry setup settings** on the setup
summary or under **Paired devices** for the active TV. Repeat pairing preserves Eco Mode.
To change it later, hold **Menu** and choose **System → Power Mode**.

If the TV is in Eco Mode when you turn it off from its remote page, Lumo warns that it may not be able
to turn the TV back on. You can turn Eco Mode off in that message. Turning off a group or
**All devices** shows one message that names the TVs in Eco Mode.

Open **Settings → TV privacy** to review the values, change an individual setting or tap
**Apply private settings**. **Reset advertising ID** is a separate action.
Apps on the TV have their own privacy settings. See [Lumo’s privacy policy](../PRIVACY.md).

### Review SmartCast terms on a TV

If the TV says its terms are pending, Lumo pauses TV apps, TV web pages and your custom Home app.
It lists your hidden pins under **Shortcuts** and restores them in order when the TV is ready.
Phone links, HDMI, volume and your other TVs still work.

1. In setup or **Shortcuts → Add shortcut**, tap **Review terms on TV**.
2. Tap **Show SmartCast**. When it loads, tap **Menu**, then use the arrows and **OK** to choose
   **Network** on the TV. Review the terms and privacy choices there. You decide what to accept.
3. Tap **Check again**. When the TV confirms acceptance and **Allow TV apps in Lumo** is on,
   you can open apps from the remote. Tap **Current input** to return to HDMI.

Check **Settings → TV privacy** afterward. Some TVs change their viewing or advertising settings
during this step. If the terms say **Couldn’t verify**, tap **Refresh**. Lumo keeps the last known
restriction until the TV replies.

Some TVs require a factory reset to clear acceptance. **A factory reset erases settings and pairings.**
[Save a copy of settings first](backups.md#before-and-after-a-factory-reset).
Google’s [Cast privacy choice](casting.md#google-privacy-choice) is separate.

## Set up a TV without a remote

Turn on the TV with its power button. In Lumo, choose **Add a TV → Connect using the TV’s setup Wi-Fi**.
After a reset, check the TV screen before tapping **Connect to TV**.

- **Stuck on the language screen?** If the TV has both **INPUT** and **VOL +** (Volume Up) on the back,
  hold them together for up to ten seconds. Release as soon as the screen changes. On supported TVs
  this exits the wizard. You may see an HDMI input or **No Signal**. Use only this combination
  and only on the language screen.
- **Can you navigate the wizard?** On some TVs, select a language, **Home Use** and your country
  to reach the list of nearby networks. Choose your home Wi-Fi and review any terms on the TV.
  Once the TV connects, go back one screen in Lumo and [select your TV](#add-a-device).

**TV still offline?** Look on your phone for [the TV’s own setup Wi-Fi](#use-the-devices-setup-wi-fi).
The list on the TV shows networks the TV can join. It doesn’t tell you whether the TV is broadcasting
its own network. If the TV offers setup Wi-Fi and allows pairing, your phone can request a PIN
directly without an Ethernet cable or internet connection.
If your TV has different buttons and the wizard blocks pairing, you may need a compatible remote.

### Bluetooth proximity pairing on the VIZIO M60-D1

Stock M60-D1 firmware disables the Bluetooth proximity service, and Lumo Remote does not pair
with stock firmware over Bluetooth. When Lumo recognizes this TV, it shows **Pair with Bluetooth**
turned off, with a **Lumo TV on GitHub** link. [Lumo TV](https://github.com/Dragonswithin/lumo-tv)
is separate open-source TV software. Its optional [Bluetooth controls](#control-without-wi-fi-on-lumo-tv)
require an existing pairing. Pair over Wi-Fi using the four-digit PIN on the TV.
The [proximity pairing research](proximity-pairing.md) explains this decision.

Lumo shows model-specific help when it recognizes your TV. If the TV is still offline, tap
**Setup help by TV model** on the setup Wi-Fi screen and choose **M60-D1**. Selecting a guide
only changes the instructions. You can choose **Other model or unsure** to return to the
standard steps.

## Use the device’s setup Wi-Fi

A new TV or soundbar may broadcast its own temporary network. Use this connection to set up home Wi-Fi. If you can connect an Ethernet cable to the router, you can also [add it directly](#add-a-device).

A device that has already finished setup, including one you're pairing again, stays on your
network and doesn't show setup Wi-Fi. [Add it from your network](#add-a-device) instead: tap it in
the search results, or choose **Enter IP address** and use its address from your router's list of
connected devices.

1. Choose **Add a TV** or **Add a soundbar**, then **Connect using the TV’s setup Wi-Fi** or
   **Connect using the soundbar’s setup Wi-Fi**. You can do this while Lumo is searching.
2. On a TV, [get past the language screen](#set-up-a-tv-without-a-remote). If the TV is still
   offline, tap **Connect to TV**. For a soundbar, put it in Wi-Fi setup mode and
   tap **Connect to soundbar** when the lights appear.
3. Select the matching network in Android’s prompt. A TV’s network name may start with
   **VIZIOCastDisplay**. Stay connected if Android says there’s no internet. Lumo asks the TV
   for a PIN. Enter the four digits when they appear on the TV.
4. Pick your home network, enter its password if required and tap **Join network**. Lumo sends the
   password directly to the device and never saves it.
5. After your phone returns to home Wi-Fi, Lumo looks for the device for up to three minutes.
   Let any SmartCast update finish. Tap **Check again** or **Enter IP address** if the search stops.

**No network in the prompt?** Tap **Use Wi-Fi settings instead → Open Wi-Fi settings**.
Join the temporary network, stay connected without internet and return to Lumo. For a soundbar,
tap **I’m on the soundbar’s Wi-Fi**. After **Join network**, reconnect the phone to home Wi-Fi.

**No lights on the soundbar?** Press Power on the bar, then Volume up. If it still doesn’t respond,
unplug it for 30 seconds, plug it back in and turn it on.

### Get the pairing PIN

Lumo asks the TV to show a temporary four-digit code. You don’t need to open a menu on the TV.

| What you see | What to do in Lumo |
| --- | --- |
| Your phone is already on the TV’s setup Wi-Fi and Lumo is still on the connection step | Tap **Show PIN on TV** below **Connect to TV**. This also works while Lumo waits for a change in Android Wi-Fi settings. |
| The **TV pairing PIN** field is open | Enter the four digits on the TV screen. If no code appears or it expires, tap **Request new PIN** below the field. |
| The TV blocks the new request | Wait about a minute for the previous request to clear, then try again. |
| Your phone lost the TV’s setup Wi-Fi | Tap **Connect to TV** and reselect the TV’s network. |
| The TV has joined your home network using its own wizard | Connect your phone to home Wi-Fi. In **Add a TV**, select the TV to request the code. |

If the [language screen](#set-up-a-tv-without-a-remote) or a store demo is still showing,
tap **No PIN on the TV?** for help. To leave a store demo, hold the rear **INPUT** button.

## Control without Wi-Fi on Lumo TV

It needs Android 14 or newer, Bluetooth Low Energy on your phone
and a TV running Lumo TV that offers **Control Without Wi-Fi**. Stock SmartCast TVs, Samsung TVs
and soundbars do not offer this connection. On Android 13 and earlier, the remote continues
to work over Wi-Fi. It never asks for Bluetooth access on those phones.
One Android 17 phone has controlled a real TV this way. Android 14 and 16 were tested on
emulators only, and Android 15 not at all.

1. [Pair the TV](#add-a-device) using the PIN on its screen. Keep the phone on home Wi-Fi and
   the TV on the same network.
2. On the TV, turn on **System → Phones → Control Without Wi-Fi**. Keep **Phone Control**
   and **Quick Start** on if you want the phone to wake the TV from standby.
3. On the phone, open that TV’s remote and tap **Settings**. Leave Settings open while
   Lumo checks the TV. The switch appears only for TVs that offer this feature. After a TV
   update, close and reopen Settings to check again.
4. Turn on **Control without Wi-Fi**. Allow **Nearby devices** if Android asks.
   If Bluetooth is off, tap the message below the switch to open the phone’s Bluetooth settings.

Lumo tries Wi-Fi first. If it loses contact with the TV, it tries Bluetooth and shows
a small Bluetooth symbol on the Settings button while using it. It switches back automatically
when Wi-Fi works again.
If a key press times out, check the TV before tapping again. Lumo won’t repeat the press.

Keep Lumo open with that one TV selected. Power controls that TV. Casting, large pictures and
soundbar settings are marked **Needs Wi-Fi**. Background controls and the **All devices** remote
also need the home network. Leaving the app, turning off the screen or choosing another remote
closes the link.

**Volume and mute** follow the TV’s active output over Bluetooth. The label beside the pad
shows **TV** for the TV speakers or variable output and **Soundbar** when the TV controls
an HDMI soundbar. A press sends one step to the TV. Lumo clears the old level when the output
changes. Your saved volume settings and any volume sync resume on Wi-Fi.

If the TV reports no adjustable output, the buttons turn grey. **Needs Wi-Fi** means you have
a paired soundbar you can control over the network. Without one, the remote says **Volume is
fixed on this output**. On older Lumo TVs, Bluetooth volume works only when the TV confirms its
speakers are on and the saved buttons include the TV.

If the connection fails, move closer to the TV. If you declined access earlier, tap the switch
again to open Android’s app settings. Choose **Permissions → Nearby devices → Allow**.
To check the TV’s Bluetooth details again, reconnect both devices to the home network.
To remove those details from the phone, turn off **Control without Wi-Fi**. The TV stays paired.

## Change Wi-Fi

Open the device’s remote while Lumo can still reach it. On a TV, hold **Menu** and choose **Network**.
On a soundbar, tap **Soundbar settings → Network**. Lumo shows **Change Wi-Fi network** for
a TV when the TV offers Wi-Fi search. If the option is missing, wake the TV and try **Refresh**.

1. Select **Change Wi-Fi network**. Choose a network the device can see and enter its password if needed.
2. Tap **Join network** and confirm the switch. The remote may disconnect immediately.
3. Connect the phone to the new Wi-Fi and return to Lumo. It checks the device’s identity before saving
   the new address. If Lumo can’t find a single match, enter the device’s new IP address.

Your pairing and soundbar volume links stay in place. If the device can’t join the network, you may
need its physical controls or an Ethernet cable to reconnect it.

### Turn off the setup access point

The access point is the temporary Wi-Fi network a device broadcasts during setup. A device connected
by Ethernet may still be broadcasting it. Open **Network** and check the reported status.

If you see **Wi-Fi access point is on**, tap **Turn off access point** if available and confirm.
Lumo sends one request and watches for three consecutive **Off** readings. Leave the page open to see
if the broadcast restarts. Some devices keep reporting **On**. Lumo leaves the Wi-Fi radio, saved
networks and Ethernet settings alone.

## If the remote stops responding

For a [Samsung TV](#samsung-tv-preview), check the TV’s own remote and network connection.
If the TV revoked phone access, pair again to keep your pins. **Remove from this phone** deletes
the pairing and its pinned buttons from Lumo. The TV may still list the phone as approved.

For SmartCast, Lumo TV and soundbars, start with the symptom below.

| Symptom | What to try |
| --- | --- |
| Lumo can’t wake the TV | Turn it on with its physical button. **Eco Mode** can disconnect a sleeping TV. Check **System → Power Mode**. |
| The soundbar goes offline in standby | Wake it on the bar and check **Soundbar settings → System → Eco Power**. |
| The device’s address changed | Leave the remote open on the same network. Lumo searches for the device and any linked soundbar. |
| The TV was reset | Reconnect it to the network and pair again with a new PIN. [Restore saved settings](backups.md) if available. |
| The TV responds but Cast doesn’t | [Check the Cast receiver](casting.md#check-the-cast-connection) separately. |

Lumo checks the saved certificate and serial number before using a new address. It verifies the
TV pairing or checks the soundbar’s power state. It keeps your shortcuts and settings copies and never
repeats a missed button press. For an older pairing, open the remote while the device is reachable
so Lumo can learn its serial number.

If Lumo can’t identify one matching device, it keeps the existing remote. If you know you reset the
device and its certificate changed, remove the old pairing from **Settings → Paired devices** and add
it again. Removing a pairing keeps backups on your phone. To remove the phone from the TV’s own
authorized list, open **Mobile Devices** on the TV.

### Network details

Hold **Menu** on a SmartCast or Lumo TV remote or open **Soundbar settings** on a soundbar remote.
Choose **Network → Network details**. Each device decides which options it offers.

- **Test Connection** runs the device’s own network test after confirmation. Tap **Refresh** if results
  are pending. The remote can still work locally when the device has no internet access.
- **IP settings → Automatic (DHCP)** lets the router assign the address.
- For **Manual**, first check the router for a free address. Enter the address, subnet mask, gateway
  and any DNS servers. Lumo can detect conflicts with this phone and paired devices only.

**Changing the address can disconnect the remote.** Keep the device’s physical controls handy.
Tap **Review changes** and check the destination and values. **Edit** takes you back.
**Apply** sends the change once. If the device doesn’t confirm, return to its remote and give Lumo
time to find the new address before trying again.
