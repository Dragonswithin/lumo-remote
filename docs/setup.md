# Connect a TV or soundbar

[Back to Lumo Remote](../README.md) · [Remote controls](settings.md) · [Apps and Home](apps.md) · [Backups](backups.md)

Lumo connects to the device over your home network. Use an Android 17 or newer phone on Wi-Fi.
Your SmartCast TV or soundbar can connect to the same router over Wi-Fi or Ethernet.

- **Already connected to the router?** [Add the device](#add-a-device).
- **New or factory-reset device?** [Use its setup Wi-Fi](#use-the-devices-setup-wi-fi).
- **Already paired?** [Change Wi-Fi](#change-wi-fi) or [get the remote working again](#if-the-remote-stops-responding).

## Add a device

1. Turn on the TV or soundbar. Open Lumo and choose **Add a TV** or **Add a soundbar**.
   If you already have a remote, start in **Settings → Paired devices**.
2. Allow **Nearby devices** so Lumo can find and control devices on your network.
   If you previously denied access, tap **Open app settings → Permissions → Nearby devices → Allow**.
3. Choose your device. If it’s missing, tap **Search again** or use **Enter IP address** with the
   address shown in the device’s network settings or your router’s list of connected devices.
4. For a TV, enter the four digits shown on its screen. Pairing starts with the fourth digit.
   For a soundbar, tap **Save soundbar remote**.
5. Open the remote or choose **Add another device**. You can skip **Review terms on TV** and
   still use HDMI, volume and the regular remote buttons.

To switch remotes, tap the device name or swipe left or right. If two devices have the same model name,
check the address beside each one.

### What changes on the TV

During pairing, Lumo tries to turn on **Quick Start** so the phone can wake the TV.
To change it later, hold **Menu** and choose **System → Power Mode**.

The first time you pair a TV, Lumo also asks it to turn **Viewing Data** and **Ad Replacement** off
and **Limit Ad Tracking** on. The setup summary shows which changes the TV confirmed. Pairing a TV
that’s still saved on this phone checks those choices and leaves them in place.

Open **Settings → TV privacy** to review the values, change an individual setting or tap
**Apply private settings**. **Reset advertising ID** is a separate action.
Apps on the TV have their own privacy settings. See [Lumo’s privacy policy](../PRIVACY.md).

### Review SmartCast terms on a TV

If the TV says its terms are pending, Lumo pauses TV apps, TV web pages and your custom Home app.
It keeps your pins in **Apps → On the Remote** and restores them in order when the TV is ready.
Phone links, HDMI, volume and your other TVs still work.

1. In setup or **Apps**, tap **Review terms on TV**.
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

## Use the device’s setup Wi-Fi

A new TV or soundbar may broadcast its own temporary network. Use this connection to set up home Wi-Fi. If you can connect an Ethernet cable to the router, you can also [add it directly](#add-a-device).

1. Choose **Add a TV** or **Add a soundbar**, then **Connect using the TV’s setup Wi-Fi** or
   **Connect using the soundbar’s setup Wi-Fi**. You can do this while Lumo is searching.
2. Turn on the TV or put the soundbar in Wi-Fi setup mode. Tap **Connect to TV** or
   **Connect to soundbar** as soon as the setup screen or lights appear.
3. Select the matching network in Android’s prompt. A TV’s network name may start with
   **VIZIOCastDisplay**. Stay connected if Android says there’s no internet. Enter the PIN for a TV.
4. Pick your home network, enter its password if required and tap **Join network**. Lumo sends the
   password directly to the device and never saves it.
5. After your phone returns to home Wi-Fi, Lumo looks for the device for up to three minutes.
   Let any SmartCast update finish. Tap **Check again** or **Enter IP address** if the search stops.

**No network in the prompt?** Try **Use Wi-Fi settings instead**. Join the temporary network in
Android settings, then return to Lumo. For a soundbar, tap **I’m on the soundbar’s Wi-Fi**. After
**Join network**, reconnect the phone to your home Wi-Fi.

**Missing PIN?** Tap **No PIN on the TV?** for help. If the language screen is visible and
your TV has rear **INPUT** and **VOL +** buttons, hold both for about ten seconds. Release when
the screen changes. To leave a store demo, hold the rear **INPUT** button. Tap **Request new PIN**.
If setup Wi-Fi disappears, restart the TV and connect as soon as its setup screen appears.

**No lights on the soundbar?** Press Power on the bar, then Volume up. If it still doesn’t respond,
unplug it for 30 seconds, plug it back in and turn it on.

## Change Wi-Fi

Open the device’s remote while Lumo can still reach it. On a TV, hold **Menu** and choose **Network**.
On a soundbar, tap **Soundbar settings → Network**.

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

Hold **Menu** on a TV remote or open **Soundbar settings** on a soundbar remote.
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
