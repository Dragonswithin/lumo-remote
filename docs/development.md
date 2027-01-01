# Developing Lumo Remote

[Build and verify](../README.md#build-and-verify) · [SmartCast API](smartcast.md) · [Cast implementation](cast-reference.md) · [Privacy policy](../PRIVACY.md)

The Android app lives in one [Gradle module](../app/build.gradle.kts). Use the repository’s Gradle
wrapper with JDK 21 and Android SDK Platform 37.1. The minimum phone version is Android 10 (API 29).

## Where to look in the code

| Area | Start here |
| --- | --- |
| Screens and navigation | [MainActivity](../app/src/main/java/app/lumoremote/MainActivity.kt) hosts Jetpack Compose Material 3 screens. ViewModels validate input and schedule work. |
| Responsiveness | [RemoteWorkers](../app/src/main/java/app/lumoremote/RemoteWorkers.kt) keeps button presses and typing in order while setup, app launches, backups and downloads run separately. |
| Automatic checks | [RemoteMonitor](../app/src/main/java/app/lumoremote/RemoteMonitor.kt) tracks the active screen and optional background service. [MonitorSession](../app/src/main/java/app/lumoremote/MonitorSession.kt) schedules the next check and backs off unreachable devices. |
| Pairing and discovery | [DeviceSetup](../app/src/main/java/app/lumoremote/DeviceSetup.kt) handles pairing. [DeviceNetwork](../app/src/main/java/app/lumoremote/DeviceNetwork.kt) selects the local network. [SmartCastClient](../app/src/main/java/app/lumoremote/SmartCastClient.kt) checks the paired certificate during the TLS handshake. |
| Bluetooth control | [BluetoothRoute](../app/src/main/java/app/lumoremote/BluetoothRoute.kt) selects Wi-Fi or Bluetooth for the open TV. [BluetoothChannel](../app/src/main/java/app/lumoremote/BluetoothChannel.kt) owns a single encrypted connection and its deadlines. |
| Settings | [DeviceMenus](../app/src/main/java/app/lumoremote/DeviceMenus.kt) reads menu data. [SettingsPlacement](../app/src/main/java/app/lumoremote/SettingsPlacement.kt) maps it to screens while preserving the device paths used for reads and writes. |
| Saved data | [DeviceStore](../app/src/main/java/app/lumoremote/DeviceStore.kt) owns `remote.json` and pairing migration. [SettingsArchive](../app/src/main/java/app/lumoremote/SettingsArchive.kt) manages TV and soundbar copies. |
| Playback | [Jellyfin](../app/src/main/java/app/lumoremote/Jellyfin.kt) connects to the user’s server. [CastReceiver](../app/src/main/java/app/lumoremote/CastReceiver.kt) matches a Cast receiver to the paired TV. |

The [privacy policy](../PRIVACY.md) lists network destinations and local data. The build packages
that policy and the [license](../LICENSE) for offline reading. Keep credentials, addresses, raw
device reports and local configuration out of commits and public issues.

## Supporting another TV

- Add advice specific to a model in [TvSetupGuide](../app/src/main/java/app/lumoremote/TvSetupGuide.kt).
  Setup uses the TV’s reported model number first and the discovery model as a fallback.
  A friendly name or a guide chosen offline cannot enable a feature or identify a pairing.
- Use live controls from the selected device for feature availability.
  [TvHandsetFeatures](../app/src/main/java/app/lumoremote/TvHandsetFeatures.kt) supplies both
  the optional TV keys and their guide. Test a missing control, a locked control, a working one
  and a switch between devices or inputs. Keep status values readable when a switch is locked.
- Do not add stock SmartCast Bluetooth pairing. The [proximity pairing research](proximity-pairing.md)
  records why. A model number or a general Bluetooth flag cannot establish pairing support.

## Verification

Start with the [host checks](../README.md#build-and-verify). They run the
[JVM tests](../app/src/test/java/app/lumoremote), Android lint and the release build.
They require no paired hardware.

- [Monitor tests](../app/src/test/java/app/lumoremote/MonitorSessionTest.kt) use a simulated clock
  to count passes and requests, stop between reads, and check recovery after a connection failure.
  [Input tests](../app/src/test/java/app/lumoremote/InputOrderingTest.kt) cover closing and reopening
  the app during a pending return. These checks measure scheduling and traffic.
- [Menu placement tests](../app/src/test/java/app/lumoremote/SettingsPlacementTest.kt) read the
  [TV](reference/tv.tsv) and [soundbar](reference/soundbar.tsv) inventories. The release APK excludes
  these files.
- [Picture backup tests](../app/src/test/java/app/lumoremote/PictureBackupsTest.kt) cover named modes.
  [Soundbar tests](../app/src/test/java/app/lumoremote/SoundbarBackupsTest.kt) cover the separate
  soundbar archive. [Group tests](../app/src/test/java/app/lumoremote/DeviceGroupsTest.kt) cover
  membership and selection.
- For device checks on Android 17, use the designated physical phone. Verify the target before
  running any device command.
- Android 10 to 16 are checked on emulators, which the phone cannot stand in for. After
  `./gradlew assembleDebug assembleDebugAndroidTest`, run
  `node tools/smoke/emulator.mjs AVD_NAME app/build/outputs/apk/debug/app-debug.apk`. It boots a
  read-only AVD without a window, cuts the app off from the internet and drives it against
  loopback SmartCast and Jellyfin simulators. The script's first lines list its options. It can
  erase app data, so never run it against a phone, and never point an emulator at a real TV,
  soundbar or Jellyfin server.
- Keep the emulator's system images and AVDs in scratch under `/var/tmp` by setting `ANDROID_HOME`
  and `ANDROID_AVD_HOME`, and delete them after the last check. Each run uses ports 7345 and 9000
  on the host's loopback. To run two at once, start each one inside `unshare -Urn` and bring its
  loopback up first. Such a run is offline, and Android 10 then stops rejoining Wi-Fi that has no
  internet. The script turns that check off after boot. Saving
  `settings put global captive_portal_mode 0` in the AVD beforehand avoids the race.
- The emulator draws in software. On a busy host its renderer can time out
  (`dequeueBuffer failed` in the log), and Android 10 then stops drawing the app until it is
  reopened. The script notes that line after a failure. Run that Android version again by itself.
  The same goes for a timing check that fails on a busy host, such as the wait after phone Home.
  A host that runs Node at idle priority, as ananicy-cpp does, passes that priority on to the
  emulator the script starts. `chrt -a -o -p 0 PID` puts the emulator back in the normal class.
- `LUMO_SMOKE_ONLY=inputs,keyboard,fullScreen,home,moved` covers what differs between Android
  versions: the input picker, the keyboard and Back key, system bars, background controls with
  their notification, and device search. The other closing sections check features that behave
  the same on every version. Of those, `keys`, `apps`, `players`, `placement` and `samsung` match the current
  screens. Others may need updating.
- `LUMO_SMOKE_QUICK=1 LUMO_SMOKE_ONLY=keys,apps` skips the setup flow and starts with a paired TV and
  soundbar. Use it while working on a closing section. A run without it is still needed for setup,
  pairing and groups. The `players` section needs an emulator image with root access, because the
  simulated Jellyfin server uses HTTPS and its certificate has to be trusted first.
- The offline casting check also runs on an emulator: install both APKs, then
  `adb shell am instrument -w app.lumoremote.test/app.lumoremote.testing.TvPageCheck`. It needs a
  WebView that can mute a page. The Android 15, 16 and 17 images have one. Older images stop at
  Lumo's request to update Android System WebView, as an outdated phone would. The check counts
  audio frames in real time, so a busy host can miss its thresholds. Run it again by itself.
- The [read-only menu audit](smartcast.md#optional-read-only-audit) compares device permissions.
  The [picture comparison](picture-compatibility.md#repeat-the-comparison) has an optional active
  test that changes inputs and picture settings. Review its warnings first.
- The [Cast test notes](cast-reference.md#verification-and-limits) cover both isolated receivers
  and a [physical TV and soundbar check](cast-reference.md#physical-receiver-test).

### Setup coverage

[Lumo TV v1](../app/src/test/java/app/lumoremote/LumoTvContractTest.kt) runs against
[synthetic replies](../app/src/test/resources/lumo-tv-v1.json) from the open firmware's Rust tests.
It exercises PIN cancellation, pairing, saved controls, unsupported stock settings and HDMI changes.
The service data check covers the Lumo UUID and dynamic channel number without a radio connection.
With both projects side by side, run
`make check-remote` in the firmware project to compare its current replies with this fixture.

[Proximity pairing research](proximity-pairing.md) covers the original phone setup flow, the
TV’s Bluetooth role and the physical trials. Current pairing uses Wi-Fi or the home LAN.

| Check | Result |
| --- | --- |
| Ethernet discovery | Lumo found both a wired TV and a wired soundbar on the home network. |
| Wi-Fi setup after a reset | After exiting setup with the rear buttons, the TV showed a PIN and joined home Wi-Fi. |
| [Automated pairing tests](../app/src/test/java/app/lumoremote/PortParityTest.kt) | Lumo verified the device on the home network before saving the remote. |

The first two observations come from hardware checks. The last uses a simulated TV.
The earliest wizard screen that accepts a PIN request remains unverified. It may vary by model and firmware.

### Bluetooth control for a paired Lumo TV

[Control without Wi-Fi](setup.md#control-without-wi-fi-on-lumo-tv) needs Android 14 (API 34)
or newer. The phone requests `BLUETOOTH_CONNECT` when the user enables the feature. Phones without
Bluetooth Low Energy (BLE) can still install the app and use Wi-Fi. The app requests no scan,
advertising or location permission.

The phone reads `GET /lumo/bluetooth` over the paired LAN connection. A missing endpoint
on a Lumo TV is checked again once per Settings visit. A stock TV receives no such request.
After opt-in,
[DeviceStore](../app/src/main/java/app/lumoremote/DeviceStore.kt) saves the TV’s static random
address and dynamic channel number (PSM) with that pairing. [BluetoothOffer](../app/src/main/java/app/lumoremote/BluetoothAddress.kt)
checks the version, address type and PSM range of 128–255. Disabling the feature removes this entry.

While Lumo is open with that TV selected, it tries Wi-Fi first and checks for its return during
Bluetooth use. A failed read can move to Bluetooth. A write with a missing reply is never replayed.
The LE L2CAP channel needs no Bluetooth bond. [PinnedStream](../app/src/main/java/app/lumoremote/PinnedStream.kt)
runs TLS directly over it, with writes of at most 512 bytes. [PinnedTls](../app/src/main/java/app/lumoremote/PinnedTls.kt)
checks the saved leaf certificate before any HTTP request carries the TV token. A single channel
serializes requests and closes on timeout, cancellation or transport failure.

On each new Bluetooth stream and at the ordinary four-second status interval,
[BluetoothVolume](../app/src/main/java/app/lumoremote/BluetoothVolume.kt) reads
`GET /lumo/volume`. Version 1 reports `TV`, `SOUNDBAR` or `NONE`. It supplies no level.
The meter uses the TV’s audio settings. Adjustable outputs take the same relative TV keys.
An HDMI bar may accept keys without returning a level or mute flag. Ignore each disabled
field separately since its value may belong to the TV speakers.
The TV chooses the destination when a key arrives. Only `URI_NOT_FOUND` permits the older
speaker check. A saved bar-only route, an automatic or disabled speaker setting, or an
unreadable reply leaves the keys disabled on an older TV.

The temporary output stays in memory. When it changes, discard the previous readback,
pending display estimates and Android volume provider. Linked adjustments and automatic
sync stay on the LAN. A change of transport between steps cancels the remaining work.

The [route tests](../app/src/test/java/app/lumoremote/BluetoothRouteTest.kt) use a simulated
clock and scripted connections. The [channel tests](../app/src/test/java/app/lumoremote/BluetoothChannelTest.kt)
use two TLS engines and in-memory pipes. The [HTTP tests](../app/src/test/java/app/lumoremote/BluetoothHttpTest.kt)
cover message boundaries and limits. The [virtual radio check](../tools/smoke/bluetooth_hci.md)
runs on an isolated Android 17 emulator. A direct L2CAP open used a public address type there.
Holding a GATT connection to the saved random address first produced type 1 in the controller trace.
L2CAP used that same link without a scan or GATT service discovery. The first Back reply arrived
482 ms after opening, including a power read. Its own round trip was 40 ms. When the fixture
dropped the first link, the first Back reply took 588 ms. No application data reached that first
link. The app allows one new GATT attempt within the original deadline, before opening L2CAP.
The virtual advertiser is faster than a standby TV. The [version tests and Android source
review](bluetooth-versions.md) explain why Android 13 and earlier use Wi-Fi only.
One physical Android 17 phone has set up and controlled a real TV with its Wi-Fi off. Android 15 remains
unverified.

The app requests high priority while sending keys and balanced priority after ten quiet seconds.
The TV switch is checked again while Settings is visible. Turning it off removes the saved details
once Wi-Fi confirms the change. Loss of radio contact alone preserves them. The foreground route
ends on screen off, activity stop, device switch or loss of pairing.

In the Android 17 walk with live volume replies, the peer counted twelve Back presses and
one relative Volume Up on LE plus five Back presses on reused HTTPS connections. All arrived
once. The first Back after Wi-Fi loss took 275–371 ms across five trips. While Wi-Fi was
rejoining, Back took 21–27 ms on LE, then 4–11 ms on Wi-Fi. The app closed its channel
639 ms after the screen-off request and 430 ms after activity finish. Android’s controller
reported the physical link gone about 4.03 seconds after each channel close.

### Scan Code

First pairing with a Lumo TV without Wi-Fi, by a code on its screen. [The contract](bluetooth-setup.md) lists
the messages, the texts and what each failure does. It needs Android 14, a camera and Bluetooth LE.

| Part | Owner |
| --- | --- |
| Code, proof and number | [SetupCode](../app/src/main/java/app/lumoremote/SetupCode.kt) |
| Camera and reader | [CodeCamera](../app/src/main/java/app/lumoremote/CodeCamera.kt), [CodeReader](../app/src/main/java/app/lumoremote/CodeReader.kt) with ZXing |
| One TLS 1.3 connection | [SetupChannel](../app/src/main/java/app/lumoremote/SetupChannel.kt) |
| Exchange, retries and saving | [CodePairing](../app/src/main/java/app/lumoremote/CodePairing.kt) |
| Pages | [CodeSetupModel](../app/src/main/java/app/lumoremote/CodeSetupModel.kt), [CodeSetupScreen](../app/src/main/java/app/lumoremote/CodeSetupScreen.kt) |

`codeSetupInReleases` in [app/build.gradle.kts](../app/build.gradle.kts) decides whether release builds have it.
Debug builds always do. While it is off, a release has no camera permission, no ZXing code and no privacy text
about it. Those live in [app/src/codeSetup](../app/src/codeSetup).

The first pairing with a real TV has passed. The switch stays off until the project owner decides to release it.
Then:

1. In `app/build.gradle.kts`, set `codeSetupInReleases` to `true`, correct its comment and drop the `codeSetup` input
   of the privacy task. Raise both `versionCode` and `versionName`. A test build before that also needs its own pair,
   and the public build a higher `versionCode` than any test build.
2. In [PRIVACY.md](../PRIVACY.md), put the text of `app/src/codeSetup/PRIVACY.md` before “Network destinations” and
   delete that file. Change the date. “Control without Wi-Fi” says that the address comes over the home network, and
   “Bluetooth control” that it needs an opt-in for that TV. With Scan Code the address comes from the code, and a
   finished setup turns Bluetooth control on.
3. Bring `site/remote/privacy/index.html` in the `lumo-tv` repository to the same text and date.
4. In the [README](../README.md) and [docs/setup.md](setup.md), “Pair over Wi-Fi first” and “Control without Wi-Fi” need
   Scan Code as a second way.
5. In [the contract](bluetooth-setup.md), the introduction and “Agreed” say that release builds leave it out. Correct
   both, and this section.

[BluetoothPause](../app/src/main/java/app/lumoremote/BluetoothRoute.kt) keeps a phone that already controls the TV
away for 30 s while the TV sets up another one, and for 30 s after the TV refused a key that it has removed. A key
press still tries. The TV offers the feature by showing a code, so the phone needs no other sign of support.

When a TV refuses the saved key twice in a row, over Wi-Fi or Bluetooth, the remote shows “Pair this device again to
restore access.” in place of its keys. The line opens Add a TV. Being off, out of reach or busy does not count.
[RemovedPhone](../app/src/main/java/app/lumoremote/RemovedPhone.kt) decides this from the power readings.

A TV saved by its code has the host `0.0.0.0` until the app finds its certificate and serial number on the home network.
Never save a blank host. Earlier versions would then refuse the whole file and show no saved remotes.
`networkAddress` in [DeviceNetwork](../app/src/main/java/app/lumoremote/DeviceNetwork.kt) refuses that host for every
connection over the network, because Android would connect to the phone itself.

ZXing core is pinned by version in the [catalog](../gradle/libs.versions.toml) and by SHA-256 in
[verification-metadata.xml](../gradle/verification-metadata.xml). An update has to change both.

`node --test tools/smoke/setupTv.test.mjs` checks the simulated TV’s rules on the host.
[codeSetup.mjs](../tools/smoke/codeSetup.mjs) then runs every row of the contract’s failure table on an
[isolated emulator](../tools/smoke/bluetooth_hci.md#scan-code) with a virtual camera and radio.

### Touchpad for a paired TV

The paired remote shows the touchpad button when `GET /lumo/pointer` reports version 1, even
on HDMI. A missing path or another version hides it. After discovery the closed pad makes no
requests. Opening it checks `AVAILABLE` for the current screen. An unavailable pad keeps its
place with a single accessibility notice and checks again after two seconds on Wi-Fi or
three on Bluetooth. A remote key or input change prompts an immediate check while open.
A screen change during a drag ends the hold before reading. A refused write discards queued
gestures, releases the pointer and checks once. The next usable screen starts a fresh visit.

The TV controls the pointer. The phone sends relative motion, wheel deltas in 120ths of
a step, button changes (Select and Back) and a release-all event. In Lumo Desktop the second button is
a right-click. The pad takes that label while `/app/current` reports `web.desktop`, so it can be one
status poll late. The events stay the same.
Text uses the existing typing queue. The app saves no touch history and asks for no new permission.

[PointerStream](../app/src/main/java/app/lumoremote/PointerStream.kt) allows one outstanding PUT.
It combines adjacent motion of the same kind and sends at most 32 events per request.
Movement and continuing scroll batches leave at least 17 ms apart, one 60 Hz frame rounded up
to whole milliseconds. Slow replies already cover this interval. A button change, the first
wheel event or a release flushes earlier motion immediately once the outstanding request ends.
Each opening has a fresh 32-bit visit and sequences starting at one. After a lost answer the next
visit begins with a release. The phone never repeats an uncertain click. With a button held
and no movement, the phone schedules an empty request 350 ms after the previous send.
The receiver’s one-second release covers a disconnected or killed sender.

The pad uses the same pinned Wi-Fi and optional Bluetooth connection as keys. It requests high
priority for the entire time the pad is open. Closing the pad sends a release before restoring
balanced priority or closing the link. The [virtual radio check](../tools/smoke/bluetooth_hci.md#virtual-touchpad)
uses a simulated TV. A separate [Wi-Fi guest check](../tools/smoke/guest-remote.md)
verified the 1.8 preview with the released Lumo TV programs, including the
transition from HDMI to Hub and back. Physical phone and TV behavior remains unverified.

[TouchpadGestures](../app/src/main/java/app/lumoremote/TouchpadGestures.kt) estimates finger speed
across three intervals. One smooth curve scales both axes from two to ten TV pixels per dp.
Motion beyond 5 dp starts a slide even with Android's 400 ms long press. This leaves room for a
slow adjustment without making ordinary taps move the pointer. Wheel speed stays constant.

The isolated Android 17 check supplied motion about every 4 ms for five seconds on each
virtual link. The simulated TV acknowledged the full movement on both links. Times measure
the round trip for a PUT, including channel contention. They exclude the wait for the next
batch and the time to draw the pointer on a TV.

| Virtual link | Motion samples | Movement requests | Updates/s | Median | 95th percentile |
| --- | ---: | ---: | ---: | ---: | ---: |
| Wi-Fi | 1,137 | 288 | 57.5 | 5.44 ms | 6.93 ms |
| Bluetooth LE | 1,138 | 89 | 17.6 | 49.78 ms | 99.95 ms |

The receiver counted four idle heartbeats per link, at most 353 ms apart, and a release when
the app went into the background. The Bluetooth controller reported a 15 ms interval during
use and 50 ms after. A separate slow swipe delivered 108 updates in 6.1 seconds over Bluetooth.

## Release builds

The release uses R8 and resource shrinking. With no signing variables set, `assembleRelease` produces
an unsigned APK. Distribution requires a dedicated keystore outside the repository.
Use a fresh Git clone for a reproducible release. A linked worktree can omit the revision from
the APK, and incremental Compose compilation can change the resulting bytecode. Compare the APK
from a second fresh clone of the same commit before publishing.
Direct APKs omit the optional [Google Play dependency metadata](https://developer.android.com/build/dependencies#dependency-info-play)
so independent builds with the same key and toolchain can be compared byte for byte. App bundles
keep the default metadata.

Set all four variables in the private build environment.

- `REMOTE_RELEASE_STORE_FILE`
- `REMOTE_RELEASE_STORE_PASSWORD`
- `REMOTE_RELEASE_KEY_ALIAS`
- `REMOTE_RELEASE_KEY_PASSWORD`

The build rejects Android debug credentials. Keep keystores, signing passwords, APKs, build output
and `local.properties` out of Git. A local build does not create a public release.

Use only the APK listed in `app/build/outputs/apk/release/output-metadata.json`. Old files in
`dist/historical/` can have the same version and a different app ID. Keep them out of distribution.

With Node.js and Android SDK Build Tools 37.0.0 under `ANDROID_HOME`, run
`node tools/release-record.mjs` for an unsigned build. For a signed build, pass the expected
release certificate’s SHA-256 fingerprint as the sole argument (64 hex digits without separators).
The command builds the release and checks its metadata, package, launcher, SDKs and signature.
It checks the compiled manifest for the expected permissions, private services and disabled backup.
The camera is only expected while `codeSetupInReleases` in `app/build.gradle.kts` is `true`.
It follows the packaged network configuration and rejects cleartext exceptions. It writes a local
record under `app/build/reports/release/` named for the APK’s SHA-256 digest.
Check for `app.lumoremote`, **Lumo Remote**, the intended version and revision, a clean working
tree and a verified signer before distributing any APK. Test the verifier with
`node --test tools/release-record.test.mjs`.

## Roadmap

Samsung TV support is planned below. Nothing else is scheduled, and the backlog waits for Lumo TV.

### Samsung TVs over the home network

Lumo Remote would control Samsung TVs as a second kind of device, beside SmartCast TVs and
soundbars. These choices are fixed:

- **Home network only.** No SmartThings cloud, no Samsung account and no new internet
  destination. Samsung's own app controls TVs through its cloud, which Lumo does not use.
- **Encrypted route first.** Samsung TVs from about 2018 accept a WebSocket connection on port
  8002. The TV shows an Allow prompt once and gives the phone a token for later connections.
- **No new library.** Lumo gets a small WebSocket client of its own on top of its pinned TLS
  connection.
- **No Samsung TV has been tested.** Everything here comes from published open-source projects
  such as [samsung-tv-ws-api](https://github.com/xchwarze/samsung-tv-ws-api). Lumo takes protocol
  facts from them and no code. A real TV must still confirm each fact.

What the TV offers on this route, and what it does not:

| Offered | Not offered |
| --- | --- |
| Every remote key, including holds | Picture modes and picture settings |
| Typing into the TV's text fields | An input list with names |
| App launch, and on older TVs the installed app list | Settings backups and privacy settings |
| Model, name and network address | The current volume level |
| Power on with a wake-up packet | Anything while the TV refuses phone remotes |

A Samsung remote in Lumo therefore has fewer controls than a SmartCast one, and hides the ones
its TV cannot answer.

Stages, each ending with the [canonical check](../README.md#build-and-verify):

1. **Transport.** A WebSocket client limited to what the TV needs: the opening handshake, masked
   text frames, ping and pong, close, a frame size limit and timeouts. A Samsung client that pins
   the TV's certificate at first contact, as SmartCast pairing does, and never accepts a changed
   one. A sender for the wake-up packet, which is a broadcast on the home network. JVM tests with
   recorded frames.
2. **Device and storage.** A Samsung TV kind in `remote.json`, owned by `DeviceStore`, with its
   token, certificate pin, hardware address and model. Existing installs keep loading unchanged.
   A typed map from Lumo's keys to Samsung's key names. The TV's own app list is used when it
   sends one. Other TVs get a built-in list of common apps. There is no catalog download.
3. **Setup.** Add a Samsung TV by address, then by search once the search method is confirmed.
   Lumo explains the Allow prompt and what to do when the TV has phone remotes turned off.
4. **Remote.** Keys, typing, apps and power. Controls that need SmartCast stay hidden for a
   Samsung TV: the input picker, picture mode, sleep timer, settings backups, TV privacy and the
   return to the last input.
5. **Simulated TV.** A Samsung simulator for the [emulator checks](#verification), with the Allow
   prompt, a token, keys and apps, so Android 10 to 17 can be checked without hardware.
6. **Rules and words.** `AGENTS.md` and the store text describe a remote for SmartCast devices
   only, so both change with the project owner's approval. Samsung is named as a compatibility
   note, never as part of the brand, and the docs say Samsung does not endorse Lumo. The privacy
   policy gains the token and the wake-up packet.
7. **Real TV.** At least one Samsung TV must pass setup, keys, typing, apps and power on. The
   Lumo TV Emulator comes first, once it can run a Samsung TV image. Version 1.5.0 includes the
   unfinished support, so its release notes call it an untested preview.

Done so far:

- Stage 1, the transport.
- Stage 2 in part: a saved TV carries its maker, and a SmartCast request to a Samsung TV is
  refused in two places.
- Stage 3 by address: **Add a TV** recognises a Samsung TV at an address that gives no SmartCast
  answer, shows the Allow step and saves the pairing. A Samsung TV is not found by search yet.
- Stage 4 in part: a paired Samsung TV has its own remote with power, menu keys, the direction
  disc, volume, Back, Home, playback keys, optional channel keys and typing. Power on is the
  wake-up packet.
- Apps, also stage 4: the Apps page shows the TV's own list when it sends one. Otherwise
  [SamsungApps](../app/src/main/java/app/lumoremote/SamsungApps.kt) asks the TV about each common
  app and shows the ones it has. To open one, Lumo asks over HTTPS, checks whether the TV shows the
  app, and then asks over the remote channel.
- Stage 5 in part: [samsung.mjs](../tools/smoke/samsung.mjs) plays an older and a newer TV. The
  emulator script's `samsung` section adds it through the app, presses keys, types and opens apps.

Still missing for a Samsung TV: key holds, apps pinned to the remote, a place in device groups (a
group key shows that it needs a SmartCast device), and search. The button that submits a TV's
address still says **Show PIN on TV**, which is wrong for a Samsung TV. The wake-up packet has not
been sent on any network, because the emulator check blocks it.

To add a common app, look its number up in Samsung's app store first. The
[store page](https://www.samsung.com/us/tvs/smart-tv/samsung-tv-apps-detail/?appId=111299001912)
names the app behind the `appId` in its address. An ID that is not a number has no such page, so
take it only from a list that a real TV sent.

Owners report these through published projects. None is confirmed with Lumo:

- Keys work on [2020](https://github.com/xchwarze/samsung-tv-ws-api/issues/23), [2021](https://github.com/xchwarze/samsung-tv-ws-api/issues/30) and [2022](https://github.com/xchwarze/samsung-tv-ws-api/issues/193) TVs. Starting an app by
  its ID works on a [2022 TV](https://github.com/xchwarze/samsung-tv-ws-api/issues/108).
- TVs since about 2020 do not answer the request for their app list, which is why Lumo needs a
  built-in one.
- TVs differ in which request opens an app. A
  [2021 Frame](https://github.com/Seagey/couch-tv/blob/main/bridge/samsung.py) ignores the remote
  channel and obeys the web request, and
  [many TVs since 2022](https://github.com/TheFab21/ha-samsungtv-smart#app-launch-method-an-option--app-launching-only)
  do the opposite. These reports used the unencrypted port, and Lumo uses the encrypted one.
- A Samsung monitor [stopped taking phone remotes](https://github.com/xchwarze/samsung-tv-ws-api/issues/184) after a firmware update in 2026. It
  ends the request and shows no Allow prompt. Setup says that the TV may not accept phone remotes.
- Newer TVs [ask on every connection](https://www.home-assistant.io/integrations/samsungtv/#samsung-tv-keeps-asking-for-permission)
  until **Access Notification** is set to **First Time Only** in the TV's **Device Connection
  Manager**. Lumo connects again after its remote was closed, and its message names that setting.
- A Frame TV in art mode [reports standby](https://github.com/xchwarze/samsung-tv-ws-api/issues/185), so Lumo would show it as off.

Open questions for the first real TV: how phones find the TV on the network, whether its
certificate changes after an update, whether the token survives one, how often it asks for Allow
again, whether it reports its power state, and whether it answers about its apps on the encrypted
port.

Later, after the Lumo TV Emulator can run a Samsung TV image: pairing without Samsung's app and
without the TV's own remote, including the first Wi-Fi setup of a new TV. Samsung's app has been
studied. It reaches a TV over Bluetooth, where the phone waits and the TV connects to it, and it
sets up a new TV's Wi-Fi through a Samsung account. What the TV expects on its side can only be
learned from a TV image. A Samsung setup flow would require its own permission review under the
[Bluetooth setup rules](proximity-pairing.md#requirements-for-any-future-bluetooth-setup).
Until then a Samsung TV must already be on the home network, and its owner confirms the Allow
prompt with the TV's remote.

Not planned: TVs from 2016 and 2017, which use the same commands without encryption and would need
an exception to Lumo's HTTPS rule. TVs from 2015 and earlier, which use older protocols. Frame TV
art mode. Reading the volume level, which may be possible through UPnP.

## Backlog

The first item waits until Lumo TV is installed on a TV to test with.

- Explore controlling the separate Lumo TV project’s browser and media player on older SmartCast TVs.
- First-time Bluetooth pairing with Lumo TV. The phone half is [built](#scan-code) and stays out of release
  builds until the owner decides to release it.
- Soundbar settings such as equalizer, bass and subwoofer without a home network. The phone should reach the bar
  directly, not through the TV. Two ways are open, and neither has worked yet:
  - **The bar’s own Wi-Fi.** On December 30, 2026 one bar with an Ethernet cable offered `cast/start_soft_ap` and
    `cast/stop_soft_ap`, and its open network was on within a second. A computer joined at the second attempt but got
    no address in about 29 s. Whether the bar answers settings there, with or without its cable, is unknown.
  - **Bluetooth.** Not tried. That bar’s manual describes Bluetooth as an input for music. Changing the input
    disconnects the phone, so sound from the TV over the optical cable probably stops while the phone is connected.
    The manual names no settings over Bluetooth except the volume.
- Media controls for what another app casts to a Chromecast, whether it is plugged into the TV or built in. On
  December 31, 2026 a film cast from Streamyfin to a Chromecast showed no controls on the remote. `JellyfinTarget`
  looks only for a player at the TV's own address or for the TV's own browser, and a Chromecast is neither. Jellyfin
  can show what plays there, but it marked that session as not remotely controllable. Two parts are open:
  - **Control.** Ask the Chromecast itself over the home network: its Cast status names the running app, and the media
    channel of that app has the title, the position, pause, seek and stop. That should work for any app that uses the
    standard media channel, without a Jellyfin key. `CastReceiver` already finds receivers and `CastSession` already
    speaks to them, so far only for Lumo's own casts. Joining another app's session is not tried yet.
  - **Which Chromecast belongs to which TV.** Nothing on the network says so. The owner could pick it once for a TV
    input, and the remote would show its controls while that input is selected. Never guess between two receivers.

## Website

Lumo Remote's website is [lumotv.org/remote](https://lumotv.org/remote/), with the
[privacy policy](https://lumotv.org/remote/privacy/) beside it. Its source lives under `site/remote/`
in the [Lumo TV repository](https://github.com/Dragonswithin/lumo-tv), which also deploys it.
`lumoremote.app` and `lumoremote.com` redirect there with the path kept. When
[PRIVACY.md](../PRIVACY.md) changes, update the published privacy page to match.

The [TV model guide](https://lumotv.org/remote/compatibility/) uses the
[model list and evidence](tv-models.csv). Keep third-party results separate from Lumo tests.
Review compatibility emails before updating the list. Keep the sender address, comments and
diagnostics out of public files. Each build reads the model codes marked **Tested and confirmed**
in the CSV to skip repeat questions offline. The app never downloads a list of confirmations.
After editing the list, run `python3 tools/remote-models.py` in the sibling Lumo TV checkout.
Use `--check` to compare the page with the list without writing changes.

The [GitHub Pages mirror](https://dragonswithin.github.io/lumo-remote/) serves the same
`index.html`, `guide.css`, `lumo-remote-logo.svg`, `lumo-remote.svg` and `lumo-remote.png`
from the root of the `gh-pages` branch. When publishing the guide, copy those files from the committed
`site/remote/compatibility/` directory in Lumo TV and keep the empty `.nojekyll` file.

The First Light icon pairs a [handset](../app/src/main/res/drawable/remote_icon.xml)
with the [default theme’s landscape](../app/src/main/res/drawable/remote_landscape.xml).
The central 1000 units of each 1500-unit Android layer match the website icon. The extra
space lets the launcher move and mask the artwork. Keep the foreground inside the central
66 dp circle and check the [monochrome icon](../app/src/main/res/drawable/remote_monochrome.xml)
on its own when changing the artwork.
