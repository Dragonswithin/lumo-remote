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

## First use

1. Install the APK on a phone running Android 10 or newer. Join your home Wi-Fi. The TV and soundbar can use Wi-Fi or Ethernet.
2. The setup wizard opens on first use. On Android 17 or newer, tap **Allow nearby devices** and grant access.
3. Choose **Add a TV** and tap your TV in the list. Type the four-digit PIN the TV shows; Lumo pairs as soon as the fourth digit is in. For each newly added TV, setup turns Viewing Data off, Limit Ad Tracking on, and Ad Replacement off. The setup summary reports what the TV verified. You can review or change the live values under **Settings → Privacy**. Choose **Add a soundbar**, tap your soundbar, then **Save soundbar remote**. Devices connected by Ethernet or Wi-Fi appear in the same lists. If yours is missing, tap **Search again** or **Enter IP address**.
4. Add another device or tap **Open remote**. Later, open **Settings → Paired devices** to add or remove equipment. Installing over a previous version keeps saved devices, preferences, and downloaded artwork and apps.

### A TV or soundbar that is not on Wi-Fi yet

No physical remote is needed. Choose **Add a TV → New TV, or no remote?** (or **Add a soundbar → New soundbar?**), turn the device on, and tap **Connect to TV** (or **Connect to soundbar**). Android shows its own prompt listing the device's setup network, whose name starts with **VIZIO** (TVs often show **VIZIOCastDisplay…**). Pick it, and Lumo joins that network for itself, without changing your phone's Wi-Fi settings.

1. **TV only:** type the four-digit PIN the TV shows.
2. Choose your home Wi-Fi and enter its password, then tap **Join network**.
3. Lumo lets go of the device's setup network, so Android puts the phone back on home Wi-Fi by itself. Lumo then finds the device on home Wi-Fi and saves it automatically. If SmartCast is updating, setup continues after the update. If Lumo cannot find it, tap **Enter the TV’s IP address** (or the soundbar's).

If the TV is on the language screen and has rear **INPUT** and **VOL +** buttons, hold both together for about 10 seconds. Release them when the screen changes. If the TV shows no PIN, tap **No PIN on the TV?** for tips and **Request a new PIN**. If the store demo is playing, hold the TV’s rear INPUT button until the demo exits. If the TV blocks a fresh request, allow about a minute for the previous one to expire. If the TV’s setup Wi-Fi disappears, connect the TV to the router with Ethernet and choose **Choose another TV** to find it on the home network. A new soundbar can take several seconds to answer.

If the device's network does not appear in Android's prompt, tap **Use Wi-Fi settings instead**. Join the device's network in Android Wi-Fi settings and choose to stay connected without internet. Lumo asks a TV for its PIN as soon as the phone joins; for a soundbar, return to Lumo and tap **I’m on the soundbar’s Wi-Fi**. On this path, switch the phone back to home Wi-Fi yourself after **Join network**.

Each device has a separate remote labeled with its model. Swipe left or right on the Remote tab, use the arrows, or choose a remote from the list. The list includes the IP address when two models have the same name. Select **All devices** to send power on, power off, volume up, or volume down to all paired devices concurrently. The group shows which devices received the command. Network wake requires the device to stay reachable in standby. During pairing, Lumo enables **Quick Start** on TVs that offer it and checks the result. You can change it later under **Settings → TV settings → System → Power Mode**. **Eco Mode** can disconnect the TV in standby. Once disconnected, use the power button on the TV to turn it on.

## Controls

- **TV remote** includes navigation, power, input and picture-mode selection, live typing, playback keys, sleep and screen controls. With one TV and one soundbar paired, the volume buttons and meter use the soundbar. When the TV speakers are off, only the bar changes. With the speakers on, the TV follows its saved volume share. In setups with multiple TVs or soundbars, each remote adjusts its own device.
- **Soundbar remote** includes power, volume, mute, input selection and the tuning controls the bar reports.
- Until the selected TV confirms it is on, its remote buttons, app launches and TV settings are disabled. If the TV does not report its power state, the power button sends a power-on command when tapped. Power and phone shortcuts stay available, as do volume and mute when routed to a paired soundbar. TV controls return automatically when the TV reports that it is on.
- Tap **Current input** on the TV remote. HDMI ports that offer Full UHD Color have separate **UHD On** and **UHD Off** choices. Tap either to select the port and apply that setting. The picker highlights the active combination. Other inputs have a single entry.
- **Apps** includes the searchable catalog, custom TV and phone shortcuts, and editable pinned buttons. Pairing the first TV starts a background download of the current U.S. catalog from Vizio. The app checks for changes daily while in use and caches icons as they are displayed. **Update app list** checks immediately. With no internet, the remote works over the LAN and Apps uses the last successful download. A soundbar-only setup skips the catalog. Streaming apps and web shortcuts need access to their own destinations.
- To open a website on your phone, use **Apps → Custom shortcuts**, choose **Phone browser**, and leave **Pin to the Remote tab** checked. A pinned phone link shows ↗ and works while the TV is off. To change an existing shortcut’s destination, choose **Edit**.
- **Settings** includes picture presets, custom modes, calibration, TV and soundbar audio, equalizers, privacy, and device menus. When exactly one TV and one soundbar are paired, **All devices → Maintain TV volume share** can keep the TV at a chosen share of the bar’s normalized level while the group is selected.
- **Jellyfin** appears under **Apps → Streaming services**. Tap it to set up your first server. Each server gets a custom TV shortcut you can launch, pin, edit or remove. With several servers, tapping the catalog entry opens a chooser.
- **Settings → Background controls → When SmartCast Home opens** lets you choose a catalog app or any custom shortcut that opens on the TV. The default is **Use SmartCast Home**. Enable **Keep controls active in the background** if you want the phone to keep watching for Home after you leave Lumo Remote. You can stop background controls from the notification.
- Long-press the launcher icon for **Paired devices** or **Apps**. New installations have no custom sites or servers.

## Jellyfin setup

**Just want to open Jellyfin?** Choose **Apps → Shortcuts → Add shortcut → TV web page** and enter the full Jellyfin Web address. You can navigate with the TV keys without an API key.

**For a playback timeline, pause and seeking from Lumo**, use the Jellyfin shortcut. It requires a Jellyfin API key. The TV and phone can use different addresses for the same server.

1. Choose **Apps → Streaming services → Jellyfin**. Give the shortcut a name you’ll recognize on the remote.
2. In **Web address the TV opens**, enter the player page the TV can reach, such as `https://media.example.org/web/`. If the TV shows the desktop layout or loses focus, try the [optional lumo-remote.html helper](docs/jellyfin-tv-helper.md). The helper is independent of the API key.
3. In Jellyfin’s **Dashboard → API Keys**, create a key named **Lumo Remote**. The key grants server access. Lumo uses it to identify playback on this TV and send controls. Keep the key private.
4. In **Server address the phone uses**, enter the server’s base address without `/web/`. Keep any server prefix. For example, `https://media.example.org/jellyfin/web/` becomes `https://media.example.org/jellyfin`. The phone can also use a local address such as `http://jellyfin.local:8096`. On a phone, `localhost` means the phone itself.
5. Paste the key only into **API key**. HTTP sends it unencrypted. Use HTTP only on a trusted private network. Internet addresses require HTTPS. Tap **Test API connection** to check the phone’s access, choose **Pin to Remote** if desired and tap **Save**.
6. Open the shortcut and sign in on the TV. Start a video to check the timeline. If Lumo loses the player, tap **Check player** or choose **Use TV keys**. Under **Advanced options**, add only other addresses that Jellyfin sees for this same TV. Lumo already checks the paired TV address.

To change a server, choose **Apps → Shortcuts → Edit**. Leave the key blank to keep it for the same server address. Use **Add Jellyfin server** there to create a separate shortcut for another server. **Remove server from this phone** removes its shortcut and saved key. Revoke the key in Jellyfin to invalidate it.

**Advanced options → TV helper setup guide on GitHub** opens the [installation guide](docs/jellyfin-tv-helper.md) in an external app without sending server details or keys.

## Roadmap

- **Custom TV web player** — Explore using Lumo Remote to control the browser and media
  player being developed for older SmartCast TVs in the separate Lumo TV project.
- **Phone-rendered websites** — For sites the TV can’t open, explore streaming just the selected
  page from the Android phone to the paired TV over the home network. Lumo would stay on the
  phone as the remote, with no PC required.

## Build and verify

Use the Gradle wrapper, an Android SDK with platform 37.1, and a compatible JDK. The development build was verified with JDK 25. Set the SDK directory in your local Android Studio configuration or in an untracked local.properties file.

```sh
./gradlew testDebugUnitTest lintDebug assembleRelease
git diff --check
```

Local verification builds an unsigned release APK. To sign for distribution, supply the dedicated external keystore through `REMOTE_RELEASE_STORE_FILE`, `REMOTE_RELEASE_STORE_PASSWORD`, `REMOTE_RELEASE_KEY_ALIAS`, and `REMOTE_RELEASE_KEY_PASSWORD` in the build environment. The build validates the key and rejects Android debug credentials. Keep the keystore and passwords in private storage.

The setup wizard, device remotes, app catalog and settings are native Jetpack Compose Material 3 screens. Kotlin ViewModels call the device domains on background workers. Navigation keys and live typing share an ordered worker independent of launches, Wi-Fi scans and downloads. Paired devices, saved shortcuts and cached artwork keep their existing on-disk formats. The release uses Android’s code and resource shrinker and supports every device architecture with one APK.

Catalog and icon downloads require HTTPS. Jellyfin also supports HTTP for RFC 1918 IPv4 addresses, IPv6 unique-local or link-local addresses, and .local names that resolve only to those addresses. A user-saved phone shortcut opens in the user's browser. Catalog requests and redirects are restricted to the catalog host, artwork to the artwork host, and custom icon requests to the saved site's origin. See [the privacy policy](PRIVACY.md) for destinations and local data retention.

The emulator smoke test starts a read-only Android Virtual Device and uses loopback SmartCast HTTPS and Jellyfin HTTP fixtures. It checks TV pairing, privacy readback, soundbar setup, swipe navigation, soundbar volume and mute from the TV remote, individual keys, and group power and volume. Pass an APK signed for testing to exercise live typing, creating and launching a pinned shortcut offline, picture adjustments, privacy changes, two independent Jellyfin connections, separate TV player URLs and a catalog app replacing SmartCast Home. The test restricts the app’s connections to the fixtures. Omitting the APK runs the device-control checks against the app already installed on the test AVD.

```sh
node --test tools/smoke/devices.test.mjs
./gradlew assembleDebug
node tools/smoke/emulator.mjs TEST_AVD_NAME app/build/outputs/apk/debug/app-debug.apk
```

### Try the setup wizard on a desktop

Use a Linux desktop with Python 3, Tk and an API 34+ Google APIs test AVD that supports root shell commands. The interactive wizard uses the Netsim access-point API, verified with Android Emulator 37.3.10.

```sh
./gradlew assembleDebug assembleDebugAndroidTest
node tools/smoke/emulator.mjs TEST_AVD_NAME app/build/outputs/apk/debug/app-debug.apk --interactive
```

The emulator opens Lumo at first-time setup with two factory-reset devices, both powered on with Ethernet unplugged and Wi-Fi enabled. Allow nearby devices and select **Add a TV** or **Add a soundbar**. Each device has its own cable, Wi-Fi radio, and remembered password.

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

The power, input, volume, soundbar Bluetooth and **Button combinations…** controls work offline. **Factory reset TV** and **Factory reset soundbar** restore the selected device’s defaults, forget its home Wi-Fi, and keep its Ethernet cable in place. The physical button sequences and the factory-reset action in Lumo’s device settings perform the same reset. **Restart wizard** clears the emulator’s Lumo data and preserves both devices. Closing either main window ends the disposable session.

## Website

`site/` is the static source of <https://lumoremote.app>, hosted on Cloudflare Pages: the landing page,
the public privacy policy (`site/privacy/index.html`, kept in step with `PRIVACY.md`) and response
headers (`site/_headers`). It loads no scripts or third-party resources. `lumoremote.com` redirects to it.

Deploy with `tools/deploy-site.sh`. Without arguments it is a dry run that checks credentials and lists the
files. `--apply` deploys `site/` exactly as committed, after it has been pushed to `origin/main`, then checks
the live pages against it. The script needs a Cloudflare API token that can edit Pages on the owning account.
