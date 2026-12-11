# Lumo Remote

> **Status: in development.** Lumo Remote has not been released, and there is no
> download yet. So far it has been tested only with unit tests and simulated devices
> in an emulator, not on real TVs or soundbars. Expect bugs and breaking changes.

A free, open-source phone remote for Vizio SmartCast TVs and soundbars, with no ads
and no trackers. Lumo Remote is an independent project, not made or endorsed by Vizio.
Website: <https://lumoremote.app>.

Control multiple Vizio SmartCast TVs and network-capable soundbars directly from a phone on the same home network. The APK contains the Remote, Apps and Settings screens and the device-control code. Pairing and remote controls work directly over the LAN, including when the internet is disconnected.

This Android app controls compatible devices over their local SmartCast API.

The app's source code is licensed under the [Apache License, Version 2.0](LICENSE).

## First use

1. Install the APK on a phone running Android 10 or newer. Join your home Wi-Fi. The TV and soundbar can use Wi-Fi or Ethernet.
2. The setup wizard opens on first use. On Android 17 or newer, tap **Allow nearby devices** and grant access.
3. Choose **Add a TV**, select the TV or enter its IP address, then tap **Show PIN on TV**. Enter its four digits to save the remote. For each newly added TV, setup turns Viewing Data off, Limit Ad Tracking on, and Ad Replacement off. The setup summary reports what the TV verified. You can review or change the live values under **Settings → Privacy**. For a soundbar, choose **Add a soundbar → On my home network**, select it or enter its IP, then tap **Save soundbar remote**. The wizard also supports soundbars broadcasting their setup hotspot.
4. Add another device or tap **Open remote**. Later, open **Settings → Paired devices** to add or remove equipment. Installing over a previous version keeps saved devices, preferences, and downloaded artwork and apps.

Each device has a separate remote labeled with its model. Swipe left or right on the Remote tab, use the arrows, or choose a remote from the list. The list includes the IP address when two models have the same name. Select **All devices** to send power on, power off, volume up, or volume down to all paired devices concurrently. The group shows which devices received the command. Network wake requires the device to stay reachable in standby. Some TVs require Quick Start power mode.

## Controls

- **TV remote** includes navigation, power, input and picture-mode selection, live typing, playback keys, sleep and screen controls. The app sends SmartCast commands directly and checks the values reported by the device.
- **Soundbar remote** includes power, volume, mute, input selection and the tuning controls the bar reports.
- **Apps** includes the searchable catalog, custom TV and phone shortcuts, and editable pinned buttons. Pairing the first TV starts a background download of the current U.S. catalog from Vizio. The app checks for changes daily while in use and caches icons as they are displayed. **Update app list** checks immediately. With no internet, the remote works over the LAN and Apps uses the last successful download. A soundbar-only setup skips the catalog. Streaming apps and web shortcuts need access to their own destinations.
- **Settings** includes picture presets, custom modes, calibration, TV and soundbar audio, equalizers, privacy, and device menus. Individual remotes adjust their own device. When exactly one TV and one soundbar are paired, **All devices → Maintain TV volume share** can keep the TV at a chosen share of the bar’s normalized level while the group is selected.
- **Jellyfin playback** can connect to an existing Jellyfin server for the timeline and seeking. Enter its server address and API key on the phone. The ordinary playback keys work without configuring a server.
- **Background controls** can launch your Jellyfin shortcut when the TV returns to SmartCast Home and a switch to keep it and linked volume active after leaving the app. Both switches start off. The background service can be stopped from its Android notification.
- Long-press the launcher icon for **Paired devices** or **Apps**. New installations have no custom sites or servers.

## Build and verify

Use the Gradle wrapper, an Android SDK with platform 37.1, and a compatible JDK. The development build was verified with JDK 25. Set the SDK directory in your local Android Studio configuration or in an untracked local.properties file.

```sh
./gradlew testDebugUnitTest lintDebug assembleRelease
git diff --check
```

Local verification builds an unsigned release APK. To sign for distribution, supply the dedicated external keystore through `REMOTE_RELEASE_STORE_FILE`, `REMOTE_RELEASE_STORE_PASSWORD`, `REMOTE_RELEASE_KEY_ALIAS`, and `REMOTE_RELEASE_KEY_PASSWORD` in the build environment. The build validates the key and rejects Android debug credentials. Keep the keystore and passwords in private storage.

The setup wizard, device remotes, app catalog and settings are native Jetpack Compose Material 3 screens. Kotlin ViewModels call the device domains on background workers. Navigation keys and live typing share an ordered worker independent of launches, Wi-Fi scans and downloads. Paired devices, saved shortcuts and cached artwork keep their existing on-disk formats. The release uses Android’s code and resource shrinker and supports every device architecture with one APK.

Catalog and icon downloads require HTTPS. Jellyfin also supports HTTP for RFC 1918 IPv4 addresses, IPv6 unique-local or link-local addresses, and .local names that resolve only to those addresses. A user-saved phone shortcut opens in the user's browser. Catalog requests and redirects are restricted to the catalog host, artwork to the artwork host, and custom icon requests to the saved site's origin. See [the privacy policy](PRIVACY.md) for destinations and local data retention.

For Jellyfin playback, create a key for the remote under **Dashboard → API Keys** on your own server. HTTP sends your API key unencrypted, so use it only on a trusted LAN. Internet servers require HTTPS. Enter your server address and key under **Settings → Jellyfin playback**, use **Test connection**, then save. The playback timeline works with an existing TV session. The optional SmartCast Home automation also requires a TV-compatible web player hosted on your server. Add its address in Apps as a TV shortcut named **Jellyfin**, then enable the automation.

Tap **TV helper setup guide on GitHub** on the Jellyfin screen for the optional server-side file and installation steps. The link opens in your phone’s browser or GitHub app and contains no server address or API key. [Jellyfin TV helper setup guide](docs/jellyfin-tv-helper.md)

The emulator smoke test starts a read-only Android Virtual Device and uses loopback SmartCast HTTPS and Jellyfin HTTP fixtures. It checks TV pairing, privacy readback, soundbar setup, swipe navigation, individual keys, and group power and volume. Pass an APK signed for testing to exercise live typing, creating and launching a pinned shortcut offline, picture adjustments, privacy changes, authenticated Jellyfin access and background preferences. The test restricts the app’s connections to the fixtures. Omitting the APK runs the device-control checks against the app already installed on the test AVD.

```sh
./gradlew assembleDebug
node tools/smoke/emulator.mjs TEST_AVD_NAME app/build/outputs/apk/debug/app-debug.apk
```

## Website

`site/` is the static source of <https://lumoremote.app>, hosted on Cloudflare Pages: the landing page,
the public privacy policy (`site/privacy/index.html`, kept in step with `PRIVACY.md`) and response
headers (`site/_headers`). It loads no scripts or third-party resources. `lumoremote.com` redirects to it.

Deploy with `tools/deploy-site.sh`. Without arguments it is a dry run that checks credentials and lists the
files. `--apply` deploys `site/` exactly as committed, after it has been pushed to `origin/main`, then checks
the live pages against it. The script needs a Cloudflare API token that can edit Pages on the owning account.
