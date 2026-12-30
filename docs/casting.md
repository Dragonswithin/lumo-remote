# Cast a website or an Android app

[Back to Lumo Remote](../README.md) · [Apps and Home](apps.md) · [Connection help](#check-the-cast-connection)

Select one TV and make sure **Allow TV apps in Lumo** is on. Both ways to share need a working
Google Cast video receiver that supports mirroring. Anyone watching the TV can see what you enter.

| What you want to share | How to start | Where sound plays |
| --- | --- | --- |
| One Android app, on Android 17 or newer | [Cast an app](#sharing-an-android-app) | On your phone and, if allowed, on the TV |
| A website running on your phone | [TV mode via Cast](#cast-a-website) | On the TV when the site and receiver support it |

**Current input → Chromecast** opens the built-in wallpaper. It can take a few seconds to appear.
Lumo leaves an existing cast alone. Choose **SmartCast** to open the TV’s usual home screen.

## Picture quality

Both websites and shared apps normally use 720p at up to 30 frames per second. A TV running Lumo TV can
request up to 1080p at 30 or 60 frames per second. The phone also checks its encoder and connection.
If the receiver declines Full HD or the phone cannot start the larger encoder, Lumo tries 720p once.

If the phone gets busy, Lumo can lower the frame rate and switch to 720p without reopening the page.
It waits for ten steady seconds before raising the quality one step. A brief gap in
the TV’s replies can clear by itself. After seven seconds without video confirmation, Lumo stops the cast
and shows a connection message. Once the connection returns, tap **Retry** to reopen a website
from its saved address. The site may start over. For an Android app, tap **Cast an app** and
approve sharing again.

## Sharing an Android app

**Cast an app** needs Android 17 or newer. Only there can Android’s prompt offer a single app and
nothing else, so earlier versions don’t show the option.

1. Open **Add shortcut → TV mode via Cast** and find **Cast an app**. Tap **Pin** if you want it on this remote.
2. Tap **Cast an app**. Read the sound notice and choose **Allow sound** or **Picture only**.
   The first time you allow sound, Android asks for audio recording permission. Lumo uses it
   to read playback and never uses your microphone.
3. Pick one app in Android’s prompt and approve sharing. Android asks each time. Canceling
   leaves the TV alone. Portrait apps can have borders. Protected video may appear blank.
4. Stop from Android’s sharing indicator, the notification’s **Stop** action or **Stop casting** in Lumo.
   Switching TVs or closing Lumo from Recents also ends sharing.

**The TV plays all music, video and game sound from your phone while you share.** This applies
when you allow sound. It includes other apps in the same Android profile, even ones you start
later. Your phone keeps playing too, at its current volume. Turn your phone's volume down to
hear it only on the TV. Pause other apps before sharing.
Lumo excludes calls and notifications. Some apps keep their sound private. You can still share
their picture if they allow it.

If you choose **Picture only** or deny Android’s permission, Lumo skips the sound prompt next
time. To bring it back, turn on **Settings → App → Offer sound when casting an app**.
Lumo sends your chosen app’s picture and any approved audio only to the selected TV on your
home network. The stream ends with the share. Lumo saves no recording.

## Cast a website

**TV mode via Cast** is experimental. It can help when a site is too demanding for the TV’s own
browser. The phone loads the page and sends the picture and supported audio to the TV.

Lumo offers casting once the TV has accepted its Cast terms and
[Google’s privacy opt-in](#google-privacy-choice). A TV that doesn’t report the opt-in can still try.

1. Tap the grid on the remote, then **Add shortcut → TV mode via Cast**. Choose a
   [suggested site](#suggested-sites) or **Cast your own website** for your own HTTPS link.
   Sites with keyboard navigation work best.
2. Save the shortcut and open it. Lumo checks the selected receiver before loading the site.
   The remote stays on the phone. Use the arrows, **OK**, **Back** and the keyboard.
   **Tab** moves forward and **Shift+Tab** moves back.
3. Keep Lumo open. Tap the page name above the pins or its highlighted pin, then choose
   **Close page** to stop. Leaving Lumo, switching TVs or losing the receiver also ends direct casting.

Lumo sends the page’s picture and supported sound only to the selected TV on your home network.
It buffers them briefly in memory and saves no recordings. Lumo mutes just the cast page on the phone.
It leaves other apps and phone volume alone. It doesn’t
capture your screen, notifications or microphone when casting a website. The page can save cookies
and sign-ins on this phone. Leave passwords and keys out of shortcuts. See the
[privacy policy](../PRIVACY.md#network-destinations).

### If the page is silent

Some receivers accept video only. Protected media, embedded players and videos hosted on other sites
may be silent or blank. On Spelunkr, press **OK** to start watching from a muted preview.
If Lumo can’t mute the page on your phone, it asks you to update Android System WebView before loading it.

## Check the Cast connection

Hold **Menu** on the TV remote and open **Cast Settings → Check Cast connection**. This asks the
selected receiver for its status and leaves the input and playback alone. You can run the check
without opting in to Google’s privacy setting.

- **The receiver answers but won’t start a session.** Check whether another screen is already being
  mirrored. Confirm the TV’s internet connection and software updates. A working remote connection
  alone doesn’t guarantee that the Cast receiver can play a stream.
- **Setup is incomplete.** Tap **Review Cast setup on TV**. Open **Menu → Network** on the TV.
  If necessary, tap **Show SmartCast** and try **Menu** again. The TV decides whether to show a
  prompt. Tap **Check again** to read its response and **Current input** to return to HDMI.
- **Direct website casting fails.** If offered, choose **Use Android’s display picker (picture only)**.
  In **Android Cast settings**, select your display and share Lumo Remote only. Return to Lumo,
  verify the display and tap **Show page on TV**. Disconnect through Android when done.

See [Vizio’s Cast troubleshooting guide](https://www.vizio.com/en/blogs/2025/apr/google-cast-update)
and [Google’s Cast setup guide](https://support.google.com/googlecast/answer/7020323).

### Google privacy choice

**Google privacy opt-in** is separate from the TV’s Cast terms. Seeing **Off** doesn’t explain a
connection failure. **Opting in may share data with Google and may not fix Cast. Lumo can’t undo it.**
See [Google’s privacy guide](https://support.google.com/googlecast/answer/6076570).

If you decide to opt in, tap **Review and opt in** under **Add shortcut**, or hold **Menu** and open
**Cast Settings** on the selected TV.

1. Tap **Review Google’s Privacy Policy** to open [the policy](https://policies.google.com/privacy)
   in the phone browser. Returning leaves the choice unchanged.
2. If the TV reports accepted terms and allows the change, tap **Opt in on this TV…**.
   Check the TV model and address. Tap **Cancel** to leave the choice off.
3. To proceed, check **I’ve read Google’s Privacy Policy** and tap **I agree and opt in**.
   Lumo sends the choice to that TV and reads the result. If necessary, **Check result** reads
   the status again without sending another request.

## Suggested sites

Open **Add shortcut → TV mode via Cast**. Tap **Add**, review the shortcut, then save it. A saved Cast link takes the place of its suggestion and moves to **Shortcuts**.

These sites loaded in desktop browser checks. Playback, sound and controls can vary on your phone and by region. For interactive sites, try **Tab** or **Shift+Tab** to move focus, then **OK** to select.

| Site | First thing to try |
| --- | --- |
| [Spelunkr](https://spelunkr.tv/) | Press **OK** to start an archive channel. |
| [Random TV Time](https://randomtvtime.com/) | Press **OK**, then try the arrows to browse vintage shows. |
| [Vidiyo](https://vidiyo.com/watch) | Use **Up** and **Down** to change channels. |
| [Plex Live TV](https://watch.plex.tv/live-tv) | Use **Tab** to reach the guide and player controls. |
| [CBS News 24/7](https://www.cbsnews.com/live/) | Tab to Unmute or captions and press **OK**. |
| [PBS KIDS Live](https://pbskids.org/videos/watch/live) | Tab to Play and press **OK**. |
| [NASA+ Earth from Space](https://plus.nasa.gov/video/earth-from-space-in-4k/) | Tab to Play Video and press **OK**. |
| [NASA Eyes on Earth](https://eyes.nasa.gov/apps/earth/) | Follow satellites over Earth. |
| [NASA Eyes on the Solar System](https://eyes.nasa.gov/apps/solar-system/) | Watch the planets move in their orbits. |
| [Stellarium](https://stellarium.com/sky/) | Explore the night sky. |
| [Earth Wind Map](https://earth.nullschool.net/) | Watch wind patterns across the globe. |
| [WebGL Aquarium](https://webglsamples.org/aquarium/aquarium.html) | Leave a virtual aquarium on the TV. |
| [Clock Tab](https://www.clocktab.com/) | Display a large clock. |
| [2048](https://play2048.co/) | Use the arrows to slide matching numbers together. |

## How the destination is chosen

For direct casting, Lumo matches the selected TV’s network address and Cast ID with a video receiver
on the same network. It skips speakers and groups. If the receiver can’t be verified, it stops
without sending the page to the TV browser or trying another display.

## Verification and limits

In a physical test, the M60-D1 showed a test page and played all eight tones through the
linked soundbar while the page stayed muted on the phone. The sound appeared to lag the
picture. Timing and playback can vary by site and receiver. Direct website casting remains
experimental. See the [Cast implementation and test notes](cast-reference.md#physical-receiver-test).
