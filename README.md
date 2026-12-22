# <img src="https://lumotv.org/remote/compatibility/lumo-remote-logo.svg" alt="Lumo Remote" width="360">

**Full control. No ads, no trackers, open source.**

Lumo Remote is a free Android app for Vizio SmartCast TVs and compatible soundbars.
Switch to a game console, open Jellyfin or turn down the soundbar from one screen.

**[Download Lumo Remote for Android 17 or newer](https://github.com/Dragonswithin/lumo-remote/releases/latest/download/Lumo-Remote.apk)** · [Release notes and checksum](https://github.com/Dragonswithin/lumo-remote/releases/latest)

**[Check your Vizio TV model](https://dragonswithin.github.io/lumo-remote/)** · [Model guide on lumotv.org](https://lumotv.org/remote/compatibility/) · [Model list and sources](docs/tv-models.csv)

**The Vizio M60-D1 is the only TV tested and confirmed with Lumo Remote.**
The other 220 models in the guide are untested. Features can vary by model and firmware.

**Does Lumo work with your TV?** Open **Settings → Feedback** or **? → Give feedback** to
[report your model and what worked](docs/settings.md#feedback). You can also report a failed pairing.

[Install](#install) · [Google Play test](#google-play-test) · [Setup](#first-use) · [Controls](#controls) · [Jellyfin](#jellyfin-setup) · [Privacy](#privacy) · [Website](https://lumotv.org/remote/)

## TV remote

Choose a theme in **Settings → Appearance**. Lumo TV is the default. You can also choose
Aurora, Moonrise, Daylight or Evergreen and use a true black background with any theme.

<p align="center">
  <a href="docs/screenshots/remote.png">
    <img src="docs/screenshots/remote.png" width="320" alt="Lumo Remote with three rows of app shortcuts, soundbar volume, channel buttons and a Jellyfin playback timeline">
  </a>
</p>

## Install

Download `Lumo-Remote.apk` from [GitHub Releases](https://github.com/Dragonswithin/lumo-remote/releases/latest)
on your Android 17 or newer phone. Open the APK and follow Android’s installation prompts.
The same link provides updates. Install over an existing GitHub release to keep your pairings,
shortcuts and saved settings. You can also [build from source](#build-and-verify).

**Switching from a debug build?** Android checks the signing certificate when installing an update.
Before removing a build signed with a different key, [save your settings copies to a file](docs/backups.md#keep-copies-outside-lumo).
Removing the app deletes its private data. After installing the release, re-pair your devices,
load your saved copies and reconnect any shortcuts or Jellyfin servers you used.

## Google Play test

You can help bring Lumo Remote to Google Play. Google asks for at least 12 testers who stay in the
test for 14 days in a row. You need a phone with Android 17 or newer and a Google Play account in
the United States.

1. Open the [testers group](https://groups.google.com/g/lumo-remote-testers) with the Google
   account you use in Google Play and choose **Join group**.
2. Open the [test page](https://play.google.com/apps/testing/app.lumoremote) with the same
   account and choose **Become a tester**.
3. Install Lumo Remote from the Google Play link on that page.

Already using Lumo Remote from GitHub? Keep it. Google Play uses the same signing key, so it can
update the app and keep your pairings.

Send feedback to **support@lumotv.org**, because the group doesn’t accept messages. The group’s
managers can see your email address. Other testers can’t.

## First use

Connect a phone running **Android 17 or newer** to your home Wi-Fi. Your TV or soundbar can use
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
| [Pin apps or set Home](docs/apps.md) | Tap the grid at the top left to open **Apps**. |
| [Adjust the picture](docs/settings.md#picture-and-sleep-timer) | Tap **PIC** to pick a mode. Hold it for adjustments. |
| [Back up settings](docs/backups.md) | Open **Settings** on the device’s remote and select its backups. |
| [Group devices](docs/settings.md#optional-group-remote) | Turn on **Show All devices remote** in **Settings**. |
| [Cast a site or app](docs/casting.md) | Open **Apps → Chromecast**. |

See the [button and settings guide](docs/settings.md) for channel keys, typing and sleep timers.

## Jellyfin setup

- **Use the TV keys** — Add a [TV web page shortcut](docs/jellyfin.md#open-jellyfin-with-the-tv-keys) to Jellyfin Web. No API key is needed.
- **See what’s playing and seek from your phone** — Open **Apps → Streaming services → Jellyfin** and [connect your server](docs/jellyfin.md#connect-playback-controls).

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

The APK is at `app/build/outputs/apk/debug/app-debug.apk`. It requires Android 17 (API 37) or newer.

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
