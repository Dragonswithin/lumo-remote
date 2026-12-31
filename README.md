# <img src="https://lumotv.org/remote/compatibility/lumo-remote-logo.svg" alt="Lumo Remote" width="360">

**Full control. No ads, no trackers, open source.**

Lumo Remote is a free Android app for Vizio SmartCast TVs and compatible soundbars.
Switch to a game console, open Jellyfin or turn down the soundbar from one screen.

**[Join the Google Play test](https://lumotv.org/remote/test/)** · Needs Android 10 or newer and a Google Play account in the United States

**[Download Lumo Remote for Android 10 or newer](https://github.com/Dragonswithin/lumo-remote/releases/latest/download/Lumo-Remote.apk)** · [Release notes and checksum](https://github.com/Dragonswithin/lumo-remote/releases/latest)

**[Check your Vizio TV model](https://dragonswithin.github.io/lumo-remote/)** · [Model guide on lumotv.org](https://lumotv.org/remote/compatibility/) · [Model list and sources](docs/tv-models.csv)

**The Vizio M60-D1 and V555-H1 are confirmed with Lumo Remote.** A tester reported that the V555-H1 works.
The other 229 models in the list are untested. Features can vary by model and firmware.

**Does Lumo work with your TV?** Open **Settings → Feedback** or **? → Give feedback** to
[report your model and what worked](docs/settings.md#feedback). You can also report a failed pairing.

[Google Play test](#google-play-test) · [Install](#install) · [Setup](#first-use) · [Controls](#controls) · [Jellyfin](#jellyfin-setup) · [Next version](#in-the-next-version) · [Privacy](#privacy) · [Website](https://lumotv.org/remote/)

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

The remote, shortcuts, settings and the soundbar’s remote in version 1.7.0, the current download.
The pictures on this page show a simulated TV and soundbar.

## Google Play test

**[Follow the tester steps](https://lumotv.org/remote/test/)** to install Lumo Remote from Google Play.
Google asks for at least 12 testers who stay for 14 days in a row before the app can open to
everyone there. You need a phone with Android 10 or newer and a Google Play account in the United
States.

## Install

Download `Lumo-Remote.apk` from [GitHub Releases](https://github.com/Dragonswithin/lumo-remote/releases/latest)
on your Android 10 or newer phone. Open the APK and follow Android’s installation prompts.
The same link provides updates. Install over an existing GitHub release to keep your pairings,
shortcuts and saved settings. You can also [build from source](#build-and-verify).

Lumo Remote is tested on a phone with Android 17. On Android 10 to 16 it has been checked only on
emulators with simulated TVs and soundbars, and casting a site only on Android 15 and 16, so please
[report what you see](docs/settings.md#feedback). **Cast an app** needs Android 17 and
**Full screen** needs Android 11.

**Switching from a debug build?** Android checks the signing certificate when installing an update.
Before removing a build signed with a different key, [save your settings copies to a file](docs/backups.md#keep-copies-outside-lumo).
Removing the app deletes its private data. After installing the release, re-pair your devices,
load your saved copies and reconnect any shortcuts or Jellyfin servers you used.

## First use

Connect a phone running **Android 10 or newer** to your home Wi-Fi. Your TV or soundbar can use
Wi-Fi or Ethernet on the same network.
If the TV is stuck on the language screen after a reset,
[start here without a remote](docs/setup.md#set-up-a-tv-without-a-remote).

1. Open Lumo and choose **Add a TV** or **Add a soundbar**. Allow **Nearby devices** if Android asks.
2. Tap your TV to request a PIN, then enter the four digits from the TV screen in Lumo.
   For a soundbar, tap **Save soundbar remote**.
3. Tap **?** for the button guide. To add another device, open **Settings → Paired devices**.

After saving a new TV and confirming it is on, Lumo tries **Quick Start** for network wake and
asks the TV to [limit ad tracking and turn off viewing data collection](docs/setup.md#what-changes-on-the-tv).
Check what the TV confirmed in **Settings → TV privacy**. Google’s privacy opt-in is separate.

[Pairing, Wi-Fi setup and connection help](docs/setup.md)

## Controls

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

## In the next version

**None of this is in the 1.7.0 download.** The guides in `docs/` already describe it. Most of it is for
TVs that run [Lumo TV](https://lumotv.org/), and most of it has been tried only with simulated TVs.

<p align="center">
  <a href="docs/screenshots/next-playing.png"><img src="docs/screenshots/next-playing.png" width="160" alt="Next version: remote with a bar for the film playing in Lumo Player and a Bluetooth symbol on the Settings button"></a>
  <a href="docs/screenshots/next-touchpad.png"><img src="docs/screenshots/next-touchpad.png" width="160" alt="Next version: remote with a touchpad in place of the direction pad"></a>
  <a href="docs/screenshots/next-desktop.png"><img src="docs/screenshots/next-desktop.png" width="160" alt="Next version: touchpad, a row of computer keys and the phone keyboard for Lumo Desktop"></a>
  <a href="docs/screenshots/next-bluetooth.png"><img src="docs/screenshots/next-bluetooth.png" width="160" alt="Next version: Settings with Control without Wi-Fi turned on and using Bluetooth"></a>
</p>

The bar for what’s playing in Lumo Player, the touchpad, the keyboard for Lumo Desktop and Control without Wi-Fi.

On any supported TV:

- **Apps on this TV** — [Shortcuts lists the apps the TV reports](docs/apps.md#find-apps-on-this-tv). SmartCast TVs may report only some of them.
- **Sound when casting an app** — [Allow sound or send only the picture](docs/casting.md#sharing-an-android-app). This needs Android 17.
- **Steadier casting** — Lumo [lowers and raises the picture quality](docs/casting.md#picture-quality) to suit your phone and network.
- **Interrupted typing** — If the TV stops answering, the unsent part of your text stays on the phone.

On a TV that runs Lumo TV:

- **Lumo Player** — See what’s playing, pause and seek. You can also [browse the player’s library](docs/apps.md#browse-player-on-lumo-tv) after allowing it on the TV.
- **Touchpad** — [Move a pointer](docs/settings.md#channels-keyboard-and-playback) in Lumo Hub and the TV’s menus.
- **Lumo Desktop** — Use the touchpad together with a [keyboard that has Ctrl, Alt and function keys](docs/desktop-keys.md).
- **Control without Wi-Fi** — Lumo [switches to Bluetooth](docs/setup.md#control-without-wi-fi-on-lumo-tv) when Wi-Fi stops working. This needs Android 14 or newer.
- **Chromecast terms** — Accept or withdraw Google’s terms in **Settings → TV privacy**.

Control without Wi-Fi works only with Lumo TV, which has no public installer yet, and setting up a TV by
scanning a code is turned off in public versions.

## Privacy

Pairing and remote buttons work over your home network without internet access or a Lumo account.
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
Vizio has no affiliation with the project and does not endorse it.
