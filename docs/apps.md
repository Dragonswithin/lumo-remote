# Apps, shortcuts and the Home button

[Back to Lumo Remote](../README.md) · [Remote controls](settings.md) · [Jellyfin](jellyfin.md) · [Casting](casting.md)

Select a SmartCast or Lumo TV and tap the **grid** at the top of the remote. It opens **Shortcuts**, with every
button on this remote, followed by saved websites and servers that aren’t pinned. Apps
reported by the TV appear below them. **Add shortcut** also offers websites and casting.
Each TV has its own buttons, labels, order and Home choice.

If you haven’t changed a stock SmartCast TV’s buttons, its remote starts with **YouTube**, **Prime Video**,
**Netflix** and **Tubi**, in that order. They appear once [TV apps are allowed](#allow-tv-apps).
Lumo keeps your saved choices, even if you’ve removed every button.

On Lumo TV, use **Add shortcut → Installed apps** for Player, Hub packages and installed Web apps.
Only apps the TV reports as enabled and unlocked are offered. Stock buttons stay saved under
**Hidden from the remote for now** and return on stock firmware. **Phone browser** and
**TV mode via Cast** still run on the phone.

## Samsung TV apps

On the [Samsung TV preview](setup.md#samsung-tv-preview), tap the grid to open **Apps**.
Lumo asks the TV for its apps. If the TV gives no list, Lumo checks a built-in list of
common apps. When the TV can’t confirm what’s installed, some choices may be unavailable.
Use **Home** on the TV for anything missing.

Tap an app to open it. If Lumo can’t confirm that it opened, check the TV before trying again.
Choose **Pin** to put a button below **Keyboard** on that TV’s remote. Return to **Apps** and
choose **Unpin** to remove it, even if the TV no longer lists the app. Each Samsung TV starts
with no pins. The phone keeps these choices separate from SmartCast shortcuts and backups.

## Browse Player on Lumo TV

On a TV that offers library browsing, open the grid on the remote and choose
**Player library** beneath **Add shortcut**. TV apps must be allowed. If the TV
is on another input, tap **Open Player** to switch to Player on the named TV.
Leave the page open and the library will appear when the TV allows it.

Pairing lets a phone control the TV. Browsing requires a separate **Allow** on the TV
for that phone, including for photos. While a video plays, grant access in Player
settings. You can also revoke access there. After two **Not Now** replies, the TV
accepts permission changes only through those settings.

Choose a source and browse its folders. Sources with search show a search field.
USB supports folders. Scroll to load more results. **Back** returns to your
place in the parent folder or list. Choose an item, then tap **Play** or **Resume** for the
named TV. When playback starts, the remote shows its usual playback controls.
If the phone misses the confirmation, check the TV before pressing Play again.

Server sign-ins stay on the TV. The remote keeps up to 200 rows in memory,
reloads earlier rows as you scroll back and clears the view when you leave.
Over Wi-Fi it asks for up to 20 rows at a time and loads small cover images.
With **Control without Wi-Fi** it asks for up to eight rows at a time over
Bluetooth and skips cover images.
For a list longer than 5,000 items, the last row explains the limit.
If the source offers search, use it to find items beyond the first 5,000.

This feature has been tested with a simulated TV only.

## Edit the buttons on the remote

Hold any shortcut button. The buttons start to wiggle and the other keys switch off.

- **Move:** drag a button to its new place.
- **Remove:** tap **×**. **Undo** puts it back.
- **Rename:** tap the pencil. The name changes on this remote only. For your own shortcuts,
  **Edit shortcut** opens the address and type.
- **Add:** tap **Add shortcut** below the buttons.

Tap **Done** or anywhere outside the buttons to finish. With TalkBack, the same changes are in each
button’s actions menu.

A remote without buttons shows one **Add shortcut** box. Tap **×** if you don’t want it. The grid
always leads to the same place.

## Allow TV apps

**Allow TV apps in Lumo** is at the top of **Add shortcut**. It starts off for a TV you pair now. TVs
paired with an earlier version keep their setting. While it’s off, only **Phone browser** is
offered, and TV buttons stay hidden on the remote. **Shortcuts** lists those hidden buttons so
you can still remove them. The switch leaves the TV’s own SmartCast preferences alone.

If the TV hasn’t accepted its SmartCast terms, **Review terms on TV** appears here.
See [Review SmartCast terms](setup.md#review-smartcast-terms-on-a-tv).

## What you can add

The badge in the corner of a button shows its type. **Shortcuts → What the symbols mean** explains them too.

| Type | Where to add it | What happens |
| --- | --- | --- |
| Installed app | **Installed apps** | Open a program reported by this TV, including Lumo Player. |
| Web app | **Web apps**, by category | The TV’s browser opens a streaming site made for TVs. |
| Website | **TV web page** | The TV’s browser opens a page you enter. |
| Phone | **Phone browser** | The link opens on your phone, even when the TV is off. |
| Cast | **TV mode via Cast** | The phone runs the page and [sends it to the TV](casting.md#cast-a-website). This is experimental. |

Tap **Pin** beside an app to put it on the remote, or its name to open it.

### Find apps on this TV

Tap the grid. In **Shortcuts**, scroll past your saved buttons to **On this TV**.
Tap a name to open it or **Pin** to put it on the remote. A saved button stays
in its place with your label. Unpin it and the app returns to the TV list.

For a separate list that also includes pinned apps, open **Add shortcut → Installed apps**.
The **Installed apps** row previews up to three names from the selected TV. SmartCast
catalog suggestions appear only in the full list.

The three pages share one read and refresh ten seconds after each successful response
while visible. If the TV is busy or the connection drops, Lumo tries again after
20 seconds, then every 30 seconds until the TV answers. Tap **Retry** on Shortcuts
or Installed apps to check sooner. Leaving these pages or putting Lumo in the
background stops the checks. Changing TVs starts a fresh list. App discovery
works without a catalog download.

The remote checks saved Lumo TV buttons when you open it, when the TV wakes and after
the TV refuses to open a program. Otherwise it checks at most once a minute while the TV
is awake and the buttons are visible. A check over Bluetooth waits behind queued keys.
You can tap a saved program even while the first check is pending. If a later check fails,
the last report stays in effect until you leave the remote.

- **On this TV** shows programs reported by the TV. With a current Lumo TV build, this
  includes Lumo Player, installed Hub packages and installed Web apps, even before first
  launch. A saved button turns grey if the TV reports the app as disabled, locked
  or missing from a complete list. The TV checks each launch. A partial list updates
  only the buttons it mentions. A missing list never brings in SmartCast suggestions.
  Tap **Retry** to look for a missing entry right away.
  If an installed Web app is still opening when the TV reports busy, the remote checks
  for its first picture for up to four more seconds. It sends the launch only once.
  Another app or a different input cannot confirm the shortcut.
- Stock SmartCast can report app inputs and a running app. App inputs stay visible if
  the TV lacks a current-app report. If the TV lists AirPlay or WatchFree+ as a visible
  app input, it appears here without Open or Pin. **Seen running on this TV**
  lists native apps and recognized streaming services opened during this session.
  A streaming service uses its existing catalog button. Seeing it run doesn’t mean the TV
  has it installed. On TVs that list SmartCast as an app input, the remote checks the selected
  row during normal status reads. The short input name can stay on HDMI after an app opens.
  Lumo remembers only numeric app IDs for this pairing in memory. Browser pages and unknown
  sites stay out of the list. Renaming an input to match an app keeps both
  entries. Use **On this TV** for the input and **Seen running on this TV** for the app.
  Some models cannot supply a complete list.
- **SmartCast suggestions** come from the catalog. Some may be unavailable on this model.

Pins stay with the selected TV. Buttons for TV-specific identifiers are local to this phone
and are omitted from exported settings. No sign-in, service address or launch message is
copied from the TV. Removing a pin leaves the app on the TV.

**TV mode via Cast** needs [Google’s privacy opt-in](casting.md#google-privacy-choice) on the TV. Until
then, **Review and opt in** appears in its place. A TV that doesn’t report the choice can still try.

## App downloads

Lumo comes with its own list of 167 TV apps, so you can pin them without downloading anything.
The TV may need internet access to stream.

For more apps, choose **Add shortcut → Web apps → Download full app list → Download once**. This downloads the U.S.
SmartCast directory from Vizio. It does not check which apps are installed on your TV. The list
is shared across TVs on this phone. Choose **Update app list** to request a new copy. Lumo asks
each time, keeps the last working copy if an update fails and never schedules a retry.

After you download the full app list, **App download settings** appears below it. There you
can separately allow TV app icons and website icons. Without a downloaded list, both stay off.
Both start off, including after an upgrade. When enabled, displaying a pin or browsing a list
can fetch missing or stale artwork. Website icons can also involve loading the saved page.
Turning downloads off keeps existing icons. TV app icons need the downloaded app list, because
Lumo’s own list has no artwork. Until an icon arrives, a pin shows just the app's name.

**Clear downloads** removes the downloaded list and artwork and turns both icon options off.
Your pins, shortcuts and Home choices stay saved. A pin or Home app that needs the full list
may stop working until you download that list again.

## Add a website

Open **Add shortcut** and choose **TV web page**, **Phone browser** or **TV mode via Cast**.
Enter a name, then the domain and path, or paste a full address. **Web address** starts with `https://`.
TV pages, phone links and Cast pages require HTTPS. Edit any older HTTP links before opening them.
[Settings exports](backups.md#keep-copies-outside-lumo) include the full link in readable text.
Leave out passwords, API keys, sign-in links and private invitations.
Choose whether to pin the button, then tap **Save shortcut**.

Lumo TV can open its installed Web apps. It cannot yet open an arbitrary web address.
On a Lumo TV remote, saved TV pages say **Not on Lumo TV yet** and **TV web page** is
absent from **Add shortcut**. Your saved pages stay on the phone. You can still edit them
and use them with a compatible stock SmartCast TV. Phone links and Cast keep their own controls.

To change or remove a shortcut later, tap its pencil in **Shortcuts**.

Shortcuts are saved on this phone and can be used on several TVs. Unpinning removes the button
from one remote. Removing a shared shortcut also removes its pins and Home references on other TVs.

For a playback timeline and seeking, use [Jellyfin setup](jellyfin.md). To share an Android app
instead of a website, choose [Cast an app](casting.md#sharing-an-android-app) on Android 17 or newer.

## Choose what Home opens

Hold **Home** on the selected TV’s remote to open **Home app**. On Lumo TV choose an input
or **Use TV Home**. On stock SmartCast choose a TV app, TV web shortcut or visible
input and tap **Apply**. Inputs appear above apps while the TV is on.
To undo the change, choose **Use SmartCast Home** and tap **Apply**.

For example, choose the HDMI port for your game console. Pressing **Home** now switches to that port.
While Lumo is open, it also returns there when the TV reaches the SmartCast Home screen.
You can still watch an app on SmartCast without being switched away mid-show.

Hiding the chosen port pauses the return. Make it [visible again](settings.md#inputs-and-hdmi)
to resume. Lumo keeps each port’s Full UHD Color setting.

### If you see Home input instead

A TV you just paired opens SmartCast Home until you [allow TV apps](#allow-tv-apps) or choose a Home input.

With TV apps off or [SmartCast terms pending](setup.md#review-smartcast-terms-on-a-tv),
holding **Home** opens **Home input** instead of **Home app**. If you turn TV apps off yourself or the terms
are pending, Lumo starts with the current input if it qualifies.
If you’re on SmartCast with no input saved, choose one first. This fallback is separate from the
usual Home choice. Changing or disabling it leaves your usual input or app saved.

- Choose an input and tap **Apply**. **Home** goes there, and Lumo returns there whenever
  SmartCast opens while Lumo is active.
- Choose **Don’t switch inputs** to stop that return.
- Once TV apps are allowed and the terms are accepted, the usual Home choice applies again.
  An input chosen through **Home app** while apps were allowed stays your Home choice.

Automatic return pauses during a terms review or Cast session.

## Background controls

To keep Home, [volume sync](settings.md#keep-tv-volume-in-sync-with-a-soundbar) or the
[return to the last input](settings.md#return-to-the-last-input) active while you use other apps,
open **Settings → Background controls** and turn on **Keep controls active in the background**.

Select the individual TV. Home also works in a group containing exactly one TV. Volume sync pauses
on the group remote. Background controls pause when there’s nothing to do.

If a device stops answering, Lumo gradually spaces out automatic checks, up to 30 seconds
between attempts. You can still press a button immediately. Checks return to their usual
pace when the device responds.

Turn the switch off or tap **Stop** in the notification to end background controls.
If notifications are off, use the switch. If Android can’t save a switch, your choice still applies
for this session. Tap **Retry** in Background controls to keep the change after a restart.

### Phone volume buttons

Turn on **Phone volume buttons control the TV** in **Settings → Background controls** to adjust the
TV with your phone’s volume buttons, even when the phone is locked. The buttons follow the TV only
while it is on and showing a SmartCast app or cast. On an HDMI input they control the phone. Lumo
checks the TV about every six seconds, so the buttons can take a few seconds to switch over. They
use the TV’s [volume output](settings.md#volume-and-power), so a linked soundbar changes instead.
SmartCast can’t report whether an app is actually playing, so the buttons stay with the TV while an
app is open, even when it is paused. Also turn on **Keep controls active in the background** to keep
this working after you leave Lumo.

In a group, the phone buttons need exactly one TV. If that TV uses a soundbar, include the bar in
the group too. Otherwise the buttons stay with the phone. With **Both** selected, a press steps
both outputs while group volume sync is paused.

You can also hold the Lumo Remote icon on your Android home screen to jump straight to
**Paired devices** or **Apps**.
