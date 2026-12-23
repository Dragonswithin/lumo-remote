# Apps, shortcuts and the Home button

[Back to Lumo Remote](../README.md) · [Remote controls](settings.md) · [Jellyfin](jellyfin.md) · [Casting](casting.md)

Select a TV and tap the **grid** at the top left of the remote. It opens **Apps** even when you
haven’t pinned anything yet. Each TV has its own buttons, labels, order and Home choice.

If you haven’t saved a pin list for a TV, its remote starts with **YouTube**, **Prime Video**,
**Netflix** and **Tubi**, in that order. Lumo keeps your saved choices, even if you’ve unpinned
every app. [Jellyfin](jellyfin.md) is optional and only gets a button when you pin it.

## Put a favorite on the remote

1. Tap **Search**. Enter the name of a TV app, suggested site or saved shortcut. Search also finds custom
   button names and built-in [Chromecast suggestions](casting.md#suggested-sites).
2. For a TV app, tap **Pin**. For a suggested site, tap **Add**, review the address and leave
   **Pin to Remote** on when saving.
3. Return to the remote and tap the new button to open it.

Open **Apps → On the Remote** to change a button’s name or unpin it. Choose **Reorder pins** and
drag the handles or use **Move up** and **Move down**, then tap **Done**. Extra pins add rows.
Swipe up if the lower controls move off the screen.

## App downloads

Set up apps entirely on your phone. Search 167 built-in TV apps and pin them without
downloading anything. The default YouTube, Prime Video, Netflix and Tubi buttons use built-in launch commands.
Support varies by TV and firmware. The TV may need internet access to stream.

For more apps, choose **Apps → Download full app list → Download once**. This downloads the U.S.
SmartCast directory from Vizio. It does not check which apps are installed on your TV. The list
is shared across TVs on this phone. Choose **Update app list** to request a new copy. Lumo asks
each time, keeps the last working copy if an update fails and never schedules a retry.

After you download the full app list, **Apps → App download settings** appears below it. There you
can separately allow TV app icons and website icons. Without a downloaded list, both stay off.
Both start off, including after an upgrade. When enabled, displaying a pin or browsing a list
can fetch missing or stale artwork. Website icons can also involve loading the saved page.
Turning downloads off keeps existing icons. TV app icons need the downloaded app list, because
the built-in list has no artwork. Until an icon arrives, a pin shows just the app's name.

**Clear downloads** removes the downloaded list and artwork and turns both icon options off.
Your pins, shortcuts and Home choices stay saved. A pin or Home app that needs the full list
may stop working until you download that list again.

## Add a website

Open **Apps → Shortcuts → Add shortcut**. Give the button a name and choose where the page opens.
The badge in the corner of the button shows the destination.

| Badge | Choose | What happens |
| --- | --- | --- |
| Screen in your theme’s accent color | **TV web page** | The TV opens the link directly. TV apps also use this badge. |
| Amber screen with waves | **TV mode via Cast** | The phone loads the page and [sends it to the TV](casting.md#cast-a-website). This is experimental. |
| Blue phone | **Phone browser** | The link opens on your phone, even when the TV is off. |

Enter the domain and path or paste a full address. **Web address** starts with `https://`.
TV pages, phone links and Cast pages require HTTPS. Edit any older HTTP links before opening them.
Leave passwords and API keys out of links. Choose whether to pin the button, then tap **Save shortcut**.

Shortcuts are saved on this phone and can be used on several TVs. Unpinning removes the button
from one remote. Deleting a shared shortcut also removes its pins and Home references on other TVs.

For a playback timeline and seeking, use [Jellyfin setup](jellyfin.md). To share an Android app
instead of a website, choose [Cast an app](casting.md#sharing-an-android-app) on Android 17 or newer.

## Choose what Home opens

Hold **Home** on the selected TV’s remote to open **Home app**. Choose a TV app, TV web shortcut or visible
input and tap **Apply**. Inputs appear above apps while the TV is on.
To undo the change, choose **Use SmartCast Home** and tap **Apply**.

For example, choose the HDMI port for your game console. Pressing **Home** now switches to that port.
While Lumo is open, it also returns there when the TV reaches the SmartCast Home screen.
You can still watch an app on SmartCast without being switched away mid-show.

Hiding the chosen port pauses the return. Make it [visible again](settings.md#inputs-and-hdmi)
to resume. Lumo keeps each port’s Full UHD Color setting.

### If you see Home input instead

**Allow TV apps in Lumo** starts on for each TV. Turn it off to hide TV pins and prevent Lumo
from launching TV apps and web pages on that TV. Your shortcuts and Home app stay saved.
The switch leaves the TV’s own SmartCast preferences alone.

With TV apps off or [SmartCast terms pending](setup.md#review-smartcast-terms-on-a-tv),
holding **Home** opens **Home input** instead of **Home app**. Lumo starts with the current input if it qualifies.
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
