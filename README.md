# <img src="https://lumotv.org/remote/compatibility/lumo-remote-logo.svg" alt="Lumo Remote" width="360">

**Full control. No ads, no trackers, open source.**

Lumo Remote is a free Android app for Vizio SmartCast TVs, TVs running Lumo TV and compatible
soundbars. You can also try the [Samsung TV preview](docs/setup.md#samsung-tv-preview).
Pick a TV to see its own remote. The remote buttons work over your home network.

**[Join the Google Play test](https://lumotv.org/remote/test/)** · Needs Android 10 or newer and a Google Play account in the United States

**[Download Lumo Remote for Android 10 or newer](https://github.com/Dragonswithin/lumo-remote/releases/latest/download/Lumo-Remote.apk)** · [Release notes and checksum](https://github.com/Dragonswithin/lumo-remote/releases/latest)

Look for **Lumo TV Labs** on Google Play and `app.lumoremote` in **Settings → About Lumo Remote**.
The Play app and the APK from **Dragonswithin/lumo-remote** use the [same signing certificate](#build-and-verify).

**[Check your TV model](https://dragonswithin.github.io/lumo-remote/)** · [Samsung guide](https://lumotv.org/remote/compatibility/#samsung) · [Model list and sources](docs/tv-models.csv)

- **Vizio** — The M60-D1 and V555-H1 are confirmed. A tester reported partial support on the
  M75Q6-L4 with version 1.4.0. The other 228 Vizio models in the list are untested.
- **Samsung** — Try a Tizen TV that offers encrypted phone control, including 2017 M, MU, Q7F,
  Q8C, Q9F and Frame LS003 sets. [Check the model and firmware](docs/setup.md#which-samsung-tvs-to-try)
  before pairing. The [166 emulator profiles](docs/development.md#samsung-model-profiles)
  cover TV software groups from 2015 through 2026. In the emulator, 133 paired and
  [33 were discovered only](docs/setup.md#discovery-only-samsung-profiles).
  We’re looking for the first reports from physical Samsung TVs.

**Does Lumo work with your TV?** Open **Settings → Feedback** or **? → Give feedback** to
[report your model and what worked](docs/settings.md#feedback). You can also report a failed pairing.

[Google Play test](#google-play-test) · [Install](#install) · [Setup](#first-use) · [Controls](#controls) · [Jellyfin](#jellyfin-setup) · [New in 1.12.0](#new-in-version-1120) · [Privacy](#privacy) · [Website](https://lumotv.org/remote/)

## TV remote

Choose a theme in **Settings → Appearance**. Lumo TV is the default. You can also choose
Aurora, Moonrise, Daylight or Evergreen and use a true black background with any theme.
For one-handed use, **Appearance** can also [flip the controls or align the remote to the bottom](docs/settings.md#phone-preferences).

<p align="center">
  <a href="docs/screenshots/remote.png"><img src="docs/screenshots/remote.png" width="160" alt="TV remote with the current input, six shortcut buttons, soundbar volume, direction pad and keyboard"></a>
  <a href="docs/screenshots/shortcuts.png"><img src="docs/screenshots/shortcuts.png" width="160" alt="Shortcuts page listing an installed app, a website and web apps, each with an Unpin button"></a>
  <a href="docs/screenshots/settings.png"><img src="docs/screenshots/settings.png" width="160" alt="Settings for power, TV privacy, backups, paired devices, appearance and background controls"></a>
  <a href="docs/screenshots/soundbar.png"><img src="docs/screenshots/soundbar.png" width="160" alt="Soundbar remote with volume, surround sound, loudness, tuning and settings"></a>
</p>

The remote, shortcuts, settings and the soundbar’s remote in version 1.9.0.
The pictures on this page show a simulated TV and soundbar.

## Google Play test

**[Follow the tester steps](https://lumotv.org/remote/test/)** to install Lumo Remote from Google Play.
Google asks for at least 12 testers who stay for 14 days in a row before the app can open to
everyone there. You need a phone with Android 10 or newer and a Google Play account in the United
States. The group’s owners and managers can see your email address.
[Google shares some test data](https://support.google.com/googleplay/answer/7003180?hl=en)
with the developer. Installing just the GitHub APK does not enroll you in the Play test.

## Install

Download `Lumo-Remote.apk` from [GitHub Releases](https://github.com/Dragonswithin/lumo-remote/releases/latest)
on your Android 10 or newer phone. Open the APK and follow Android’s installation prompts.
The same link provides updates. Install over an existing GitHub release to keep your pairings,
shortcuts and saved settings. You can also [build from source](#build-and-verify).

SmartCast control has been tested on a physical phone running Android 17. Checks on Android 10
through 16 used emulators with simulated TVs and soundbars. Of those versions, only Android 15
and 16 have been checked for casting a site. **Cast an app** needs Android 17 and **Full screen**
needs Android 11. Please [report what you see](docs/settings.md#feedback).

**Switching from a debug build?** Android checks the signing certificate when installing an update.
Before removing a build signed with a different key, [save your settings copies to a file](docs/backups.md#keep-copies-outside-lumo).
Removing the app deletes its private data. After installing the release, re-pair your devices,
load your saved copies and reconnect any shortcuts or Jellyfin servers you used.

## First use

Connect a phone running **Android 10 or newer** to your home Wi-Fi. Your TV or soundbar can use
Wi-Fi or Ethernet on the same network.
If a SmartCast TV is stuck on the language screen after a reset,
[start here without a remote](docs/setup.md#set-up-a-tv-without-a-remote).

1. Open Lumo and choose **Add a TV** or **Add a soundbar**. Allow **Nearby devices** if Android asks.
2. Tap your TV. On a SmartCast TV or Lumo TV, review the choice above the PIN field.
   **Pair only** keeps the TV’s power and privacy settings. Entering digit four submits the PIN.
   On a compatible Samsung TV, choose **Allow** with the TV’s own remote.
   For a soundbar, tap **Save soundbar remote**.
3. Tap **?** for the button guide. To add another device, open **Settings → Paired devices**.

If you choose **Pair and adjust**, Lumo tries **Quick Start** on the new TV and asks it to
[limit ad tracking and turn off viewing data collection](docs/setup.md#what-changes-on-the-tv).
Quick Start can increase standby power. Check what the TV confirmed in **Settings → TV privacy**.
Google’s privacy opt-in is separate.

[Pairing, Wi-Fi setup and connection help](docs/setup.md)

## Controls

The table covers SmartCast and Lumo TV. Selecting a [Samsung TV](docs/settings.md#samsung-tv-preview)
opens its own handset. **Source** opens the input menu on the TV. The grid opens **Apps**, where
you can pin buttons to just that TV.

| Task | Start here |
| --- | --- |
| [Switch inputs](docs/settings.md#inputs-and-hdmi) | Tap **Current input** to switch. Hold it to rename or hide a port. |
| [Link a soundbar](docs/settings.md#volume-and-power) | Hold the volume meter and choose **TV**, **Soundbar** or **Both**. |
| [Turn devices on and off together](docs/settings.md#power-options) | Hold **Power** to link a TV and soundbar or turn them on when Lumo opens. |
| [Add or edit shortcut buttons](docs/apps.md) | Tap the grid at the top of the remote to add. Hold a button to move, rename or remove it. |
| [Adjust the picture](docs/settings.md#picture-and-sleep-timer) | Tap **PIC** to pick a mode. Hold it for adjustments. |
| [Back up settings](docs/backups.md) | Open **Settings** on the device’s remote and select its backups. |
| [Group devices](docs/settings.md#optional-group-remote) | Turn on **Show All devices remote** in **Settings**. |
| [Cast a site or app](docs/casting.md) | Open **Add shortcut → TV mode via Cast**. |

See the [button and settings guide](docs/settings.md) for channel keys, typing and sleep timers.

## Jellyfin setup

- **Use the TV keys** — Add a [TV web page shortcut](docs/jellyfin.md#open-jellyfin-with-the-tv-keys) to Jellyfin Web. No API key is needed.
- **See what’s playing and seek from your phone** — Open **Add shortcut → Web apps → Streaming services → Jellyfin** and [connect your server](docs/jellyfin.md#connect-playback-controls).

<p align="center">
  <a href="docs/screenshots/playing.png"><img src="docs/screenshots/playing.png" width="160" alt="Remote with a bar for the episode playing in Jellyfin, with its title, time, seek and pause buttons"></a>
</p>

## New in version 1.12.0

- **SmartCast setup** starts with **Pair only**. You decide whether Lumo changes the TV’s power
  and privacy settings. Pairing a saved TV again keeps its choices.
- **Samsung network wake** needs your permission on each TV, including ones paired before the update.
  Hold **Power** and review [how network wake works](docs/settings.md#samsung-power-and-network-wake).
  Normal buttons and turning the TV off still work without it.
- **Samsung compatibility** has 21 more emulator results. The UE55MU6120 profile paired and
  the UE55MU6172 profile stopped at discovery, even though both report the same 2017 platform.
- **Saved remotes** now use Android Keystore encryption. Update in place to keep your pairings.
  [Exported settings](docs/backups.md) are still readable. Keep them private and out of feedback.

## New in version 1.11.0

- **Samsung power controls.** If a TV leaves out its power status, you can still use the
  remote and **Apps**. Tap **Power** to choose what to do. Choose **Turn off** only when
  the screen is on. Turning off a group skips TVs whose power status is unknown.
- **Network wake.** If the TV leaves out its MAC address, hold **Power** to
  [add a wake address](docs/settings.md#samsung-power-and-network-wake). Your TV must
  support waking over the network. You can change or forget the address at any time.
- **More models to try.** Check the [Samsung list](docs/setup.md#which-samsung-tvs-to-try),
  including 2017 MU, QLED and Frame models. Setup explains when a TV answers but doesn’t
  offer encrypted pairing. Samsung controls appear only on that TV’s remote.

Please try pairing, reopening Lumo, using **Source** and launching an app. In
**Settings → Feedback**, choose **TV report** and tell us your model and what worked.
Reports of failed pairings help too. Leave out network addresses, serial numbers and codes.

## New in version 1.10.0

- **Try a Samsung TV.** Choose **Add a TV**, select it or enter its address, then choose
  **Allow** on the TV. You can use the remote without SmartThings or a Samsung account.
- **Try the controls.** With that TV selected, use [Source, the channel list, the keyboard
  and Apps](docs/settings.md#samsung-tv-preview). Pin apps you use often. App launches,
  typing and waking the TV depend on its firmware. Switch back to a SmartCast or Lumo TV
  to get your usual buttons, shortcuts and settings.
- **Longer app lists.** Lumo can read a longer list of streaming apps from a TV running Lumo TV.

Please [send feedback](docs/settings.md#feedback) with your full model code and what
happened when you paired, pressed a key and reopened the remote. Failed pairings help too.

## New in version 1.9.0

These features apply to SmartCast and Lumo TV.

- **Apps on this TV** — [Shortcuts lists the apps the TV reports](docs/apps.md#find-apps-on-this-tv). SmartCast TVs may report only some of them.
- **Sound when casting an app** — [Allow sound or send only the picture](docs/casting.md#sharing-an-android-app). This needs Android 17.
- **Steadier casting** — Lumo [lowers and raises the picture quality](docs/casting.md#picture-quality) to suit your phone and network.
- **Interrupted typing** — If the TV stops answering, the unsent part of your text stays on the phone.

The rest needs a TV that runs [Lumo TV](https://lumotv.org/), which has no public installer yet.

<p align="center">
  <a href="docs/screenshots/lumo-playing.png"><img src="docs/screenshots/lumo-playing.png" width="160" alt="Remote with a bar for the film playing in Lumo Player and a Bluetooth symbol on the Settings button"></a>
  <a href="docs/screenshots/lumo-touchpad.png"><img src="docs/screenshots/lumo-touchpad.png" width="160" alt="Remote with a touchpad in place of the direction pad"></a>
  <a href="docs/screenshots/lumo-desktop.png"><img src="docs/screenshots/lumo-desktop.png" width="160" alt="Touchpad, a row of computer keys and the phone keyboard for Lumo Desktop"></a>
  <a href="docs/screenshots/lumo-bluetooth.png"><img src="docs/screenshots/lumo-bluetooth.png" width="160" alt="Settings with Control without Wi-Fi turned on and using Bluetooth"></a>
</p>

The bar for what’s playing in Lumo Player, the touchpad, the keyboard for Lumo Desktop and Control without Wi-Fi.

- **Lumo Player** — See what’s playing, pause and seek. You can also [browse the player’s library](docs/apps.md#browse-player-on-lumo-tv) after allowing it on the TV.
- **Touchpad** — [Move a pointer](docs/settings.md#channels-keyboard-and-playback) in Lumo Hub and the TV’s menus.
- **Lumo Desktop** — Use the touchpad together with a [keyboard that has Ctrl, Alt and function keys](docs/desktop-keys.md).
- **Control without Wi-Fi** — Lumo [switches to Bluetooth](docs/setup.md#control-without-wi-fi-on-lumo-tv) when Wi-Fi stops working. This needs Android 14 or newer.
- **Chromecast terms** — Accept or withdraw Google’s terms in **Settings → TV privacy**.

Most of this has been tried only with simulated TVs. Setting up a TV by scanning a code is turned off in
public versions.

## Privacy

Pairing and remote buttons work over your home network without internet access or a Lumo account.
Google Play adds an [installer check](https://support.google.com/googleplay/android-developer/answer/10183279?hl=en)
that may require a connection after a long time offline. The direct GitHub APK has no Play installer check.
The built-in TV app list works offline. Lumo asks before each optional U.S. catalog download.
TV app and website icon downloads are separate [opt-in settings](docs/apps.md#app-downloads).
Optional feedback opens a draft to **support@lumotv.org** in your email app. You review the
report first and decide whether to send it. Diagnostics are off by default. Lumo never uploads logs.
Links to the TV helper guide and the Lumo TV project open on GitHub only when you tap them.
The [privacy policy](PRIVACY.md) explains what stays on your phone and which services Lumo contacts.

## Build and verify

To check the download on a computer, put the APK and `Lumo-Remote.apk.sha256` from the same
release in one folder and run `sha256sum -c Lumo-Remote.apk.sha256` there.
With Android SDK Build Tools, run `apksigner verify --print-certs Lumo-Remote.apk`.
The release signing certificate’s SHA-256 fingerprint is
`48a0b6ccda6a341b38a09485e068f0195a97651b401db983f804853761e1b106`.

For the latest public APK, `node tools/check-public-apk.mjs /path/to/Lumo-Remote.apk` checks
the GitHub release digest, the signing certificate and the source commit inside the signed APK
against the public tag. It needs GitHub CLI, Node.js, unzip and Android SDK Build Tools 37.0.0.
Set `ANDROID_HOME` to the SDK directory. It does not install or upload the APK.

Use JDK 21 and Android SDK Platform 37.1. Set the SDK location in Android Studio or in an untracked `local.properties`.
From the repository root, build a debug APK with the included Gradle wrapper.

```sh
./gradlew assembleDebug
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`. It requires Android 10 (API 29) or newer.

Run the unit tests, Android lint and release build, then check the diff.

```sh
./gradlew testDebugUnitTest lintDebug assembleRelease
git diff --check
```

Lumo uses Kotlin and Jetpack Compose. A separate queue keeps remote keys responsive during app launches and downloads.
See the [developer guide](docs/development.md) and [SmartCast reference](docs/smartcast.md).

## Help and license

For help, open **Settings → Feedback** or email **support@lumotv.org**. You can also
[open a public issue](https://github.com/Dragonswithin/lumo-remote/issues) with steps to reproduce
the problem. Leave out passwords, pairing codes, API keys and private network details.

Lumo Remote is an independent project under the [Apache License 2.0](LICENSE).
Neither Vizio nor Samsung is affiliated with the project or endorses it.
