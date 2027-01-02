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

### Saved remote data

Starting in 1.12.0, DeviceStore encrypts the complete contents of `remote.json` using
[Android Keystore](https://developer.android.com/privacy-and-security/keystore).
[RemoteEncryption](../app/src/main/java/app/lumoremote/RemoteEncryption.kt) uses
[AES-256-GCM](https://developer.android.com/privacy-and-security/cryptography), a fresh 12-byte IV
from the provider and a 128-bit authentication tag. The format header is authenticated.
The key stays on the device. This covers saved pairings and Jellyfin keys. Manual [settings
exports](backups.md), the separate settings archives, artwork and the app catalog remain separate.

On first open, DeviceStore validates the legacy JSON, migrates any legacy preferences and includes
the random installation ID. It reloads the Keystore key and checks the staged file against the
intended record before an atomic rename. Only a successful upgrade can clear old credentials
and the ID from preferences. A failed read or authentication check stops startup with a retry option.
No replacement key is generated for encrypted data. Avoid downgrades because old versions read only JSON.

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
- For Android 17 device checks, use the [published release](#one-public-build) on the
  designated physical phone. Verify the target before running any device command.
  Keep debug builds and instrumentation packages off this phone.
- Android 10 to 16 are checked on emulators, which the phone cannot stand in for. After
  `./gradlew assembleDebug assembleDebugAndroidTest`, run
  `node tools/smoke/emulator.mjs AVD_NAME app/build/outputs/apk/debug/app-debug.apk`. It boots a
  read-only AVD without a window, cuts the app off from the internet and drives it against
  loopback SmartCast, Samsung and Jellyfin simulators. The script's first lines list its options. It can
  erase app data, so never run it against a phone, and never point an emulator at a real TV,
  soundbar or Jellyfin server.
- Keep the emulator's system images and AVDs in scratch under `/var/tmp` by setting `ANDROID_HOME`
  and `ANDROID_AVD_HOME`, and delete them after the last check. Each run uses ports 7345 and 9000
  on the host's loopback. To run two at once, use separate network namespaces and bring each
  loopback up first. For example, run `unshare -Urn` and use `ip link set lo up` inside it.
  Such a run is offline, and Android 10 then stops rejoining Wi-Fi that has no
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
  the same on every version. Of those, `keys`, `apps`, `players`, `placement` and `samsung` match
  the current screens. Others may need updating.
- `LUMO_SMOKE_QUICK=1 LUMO_SMOKE_ONLY=keys,apps` skips the setup flow and starts with a paired TV and
  soundbar. Use it while working on a closing section. A run without it is still needed for setup,
  pairing and groups. The `players` section needs an emulator image with root access, because the
  simulated Jellyfin server uses HTTPS and its certificate has to be trusted first.
- `LUMO_SMOKE_ONLY=pairOnly` checks a fresh PIN pairing, Eco Mode, all three TV privacy settings
  and a restart. The full setup flow opts into adjustments, requests another PIN, checks that the
  choice resets and then verifies the changes on the simulated TV.
- `LUMO_SMOKE_QUICK=1 LUMO_SMOKE_ONLY=privacy` checks the export warning, feedback defaults,
  publisher, package ID and offline policy. It never saves an export or shares a report.
- `LUMO_SMOKE_ONLY=upgrade LUMO_SMOKE_UPGRADE_FROM=/path/to/previous.apk` pairs both TV types on
  1.11.0 before updating in place to the APK passed to the runner. Both files need the same signer.
  In disposable storage, sign copies with one disposable emulator key. The check exercises
  a failed first write, byte-for-byte preservation of the old file, retry, encrypted storage,
  saved approvals and an older automatic wake preference.
- The offline casting check also runs on an emulator: install both APKs, then
  `adb shell am instrument -w app.lumoremote.test/app.lumoremote.testing.TvPageCheck`. It needs a
  WebView that can mute a page. The Android 15, 16 and 17 images have one. Older images stop at
  Lumo's request to update Android System WebView, as an outdated phone would. The check counts
  audio frames in real time, so a busy host can miss its thresholds. Run it again by itself.
- The [read-only menu audit](smartcast.md#optional-read-only-audit) and
  [picture comparison](picture-compatibility.md#repeat-the-comparison) document earlier
  debug-only checks. Both require instrumentation and are excluded from public phone testing.
- The [Cast test notes](cast-reference.md#verification-and-limits) cover both isolated receivers
  and a [physical TV and soundbar check](cast-reference.md#physical-receiver-test).

### Upgrading from 1.11.0 to 1.12.0

The [upgrade check](../tools/smoke/upgrade.mjs) passed on Android 10, 11, 12, 12L, 13, 14, 15,
16 and 17 emulators. Each test paired a SmartCast TV and a Samsung TV on 1.11.0 and installed
the minified update over it. Both copies used the same disposable emulator key. Only local
simulators were reachable. On Android 15 the first attempt timed out during the original
SmartCast pairing. A fresh run completed every step.

On every version the first write was deliberately blocked. The previous file stayed byte-for-byte
intact and the installation ID remained available. Retry completed the upgrade. Both TVs still
accepted commands after a restart without a new PIN or approval. An older automatic wake choice
stayed paused and the listener received no wake packet. The check also tried unreadable records
in both formats and verified recovery. These tests do not exercise a physical phone’s Keystore.

On Android 17, **Pair only** preserved Eco Mode and all three simulated SmartCast privacy settings
across a restart. A mixed group delivered one volume command per device. After wake permission
was revoked, **Power on all** still reached both SmartCast devices without broadcasting the Samsung
address. Switching to SmartCast and Lumo TV hid the Samsung controls and pins. Samsung playback
left Lumo Player paused. The separate debug-only Bluetooth code setup check passed all 20 steps.

The key timing check on Android 17 missed its two-second limit once under heavy host load.
With fewer simultaneous emulators, setup, volume sync and all four timing checks passed
at the original limit. While the simulated TV held its current input reply, the three
arrow keys arrived 28, 38 and 56 ms after the ADB input command started. These timings
describe one emulator run. They do not measure the response time of a physical TV.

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
Use a fresh Git clone with release tags for a reproducible release. A linked worktree can omit the revision from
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

### One public build

Publish the APK and Play bundle from the same clean revision. The upload key and
delivery formats differ, but each channel ships the same features. Never personalize
a build for one phone. Pairings, server settings and shortcuts come from setup on
the phone. Keep test builds in disposable storage. Check the changes and commit
messages for personal data and private session links before pushing.

For a physical phone, install from Google Play or download the published GitHub APK.
Before a direct install, run `node tools/check-public-apk.mjs /path/to/Lumo-Remote.apk`
on the build host. It uses GitHub CLI to read the latest public release, compares
the file size and SHA-256 digest, and verifies the pinned certificate with Android
SDK Build Tools 37.0.0. It also compares the signed APK’s embedded Git revision with the public
tag’s commit. This binds the revision to the APK signer. Independently rebuilding the tag
also checks what the source produces. The tool never sends the APK or connects to a phone. A different
APK can share the same version number and signer. If verification fails, stop the
install and check the release.

The APK signer authenticates the revision recorded by the Android build. A Git signature
on the tag is a separate check. For a signed tag, use the maintainer’s established Git
signing identity and verify it with `git verify-tag vX.Y.Z` against the published key.
Keep the Android signing key dedicated to Android releases. Preserve published tags.

Review the [Google Play privacy and local network declarations](play-privacy.md) with every release.

### Build verification

Use only the APK listed in `app/build/outputs/apk/release/output-metadata.json`. Old files in
`dist/historical/` can have the same version and a different app ID. Keep them out of distribution.

Install Node.js and `unzip`, and set `ANDROID_HOME` to an SDK with Build Tools 37.0.0. Run
`node tools/release-record.mjs` for an unsigned build. For a signed build, pass the expected
release certificate’s SHA-256 fingerprint as the sole argument (64 hex digits without separators).
Before signing, the verifier requires a clean checkout and refuses a version whose local
release tag points to another revision. Fetch the public tags before building. The command
builds the release and checks its metadata, package, launcher, SDKs and signature.
It checks the compiled manifest for the expected permissions, private services and disabled backup.
The camera is only expected while `codeSetupInReleases` in `app/build.gradle.kts` is `true`.
It follows the packaged network configuration and rejects cleartext exceptions. It writes a local
record under `app/build/reports/release/` named for the APK’s SHA-256 digest.

The verifier also checks the APK for private files and common signs of embedded personal data.
Before uploading, run `node tools/check-release-privacy.mjs PATH_TO_BUNDLE PATH_TO_APK`.
Both checks look for every paragraph of this revision’s privacy policy in the packaged resources.
The second argument also checks that the Play bundle matches the verified GitHub APK’s compiled
code, app assets and embedded Git revision. Packaging, generated optimization profiles and signing
can differ. The check covers the submitted bundle, before Google’s processing.
Review the actual changes as well. A pattern check cannot identify every possible private value.
Check for `app.lumoremote`, **Lumo Remote**, the intended version and revision, a clean working
tree and a verified signer before distributing any APK. Test the verifier with
`node --test tools/*.test.mjs`.

## Roadmap

The Samsung preview has passed simulator checks. The first hardware checks remain open.

### Samsung TVs over the home network

Lumo Remote supports two TV protocols. The paired device’s maker selects the transport,
handset, guide and Apps page. A missing maker means SmartCast, including TVs running Lumo TV.
The preview uses no SmartThings cloud, Samsung account, new library or internet destination.
No Samsung TV has been tested on hardware.

**Finding a TV.** Android DNS-SD looks for SmartCast displays, the
[`_samsungmsf._tcp` service used to find Tizen TVs](https://github.com/xbmc/xbmc/blob/master/docs/README.Tizen.md)
and [AirPlay listings with a Samsung manufacturer](https://github.com/home-assistant/core/blob/dev/homeassistant/components/samsungtv/manifest.json).
Two services for one maker and address produce one row. A listing supplies a name and a hint
about which protocol to try. Its port is never used for a Samsung connection. Entering an
address also works if the TV advertises neither service.

**Pairing.** [SamsungSetup](../app/src/main/java/app/lumoremote/SamsungSetup.kt) reads
the TV description over HTTPS on port 8002 and checks its type and model before the Allow step.
The WebSocket handshake pins the certificate seen during setup. A refusal, an expired prompt,
cancellation or a changed certificate leaves the saved remote alone. DeviceStore saves the token,
pin, model and, when supplied, hardware address. A move to another address requires a unique
match for the saved certificate and hardware address. Search uses no TV token.
Some descriptions omit `TokenAuthSupport`. Lumo still tries the pinned channel. That flag
only changes the explanation if the TV ends the request without granting access. Choosing
**Deny** and accepting the connection without issuing a token each have their own message.

**Controls.** [SamsungProtocol](../app/src/main/java/app/lumoremote/SamsungProtocol.kt)
maps Lumo keys to the TV’s commands. The remote sends one click or a press and release on the
same open channel. Changing remotes ends the hold. Power has its own action and holding it opens
Power options. The number pad offers the TV’s channel list. Source opens the TV’s input picker.
The handset shares the SmartCast navigation disc and uses two columns when the screen is wide enough.
The keyboard sends the full UTF-8 field and waits for outstanding edits before an explicit Done.
The initial channel notification contains no text. These messages follow the
[published remote client](https://github.com/xchwarze/samsung-tv-ws-api/blob/master/samsungtvws/remote.py).
An unanswered key is never replayed.

**Apps.** [SamsungApps](../app/src/main/java/app/lumoremote/SamsungApps.kt) first asks the TV for
its list. If the TV stays silent, Lumo checks a built-in set of IDs over pinned HTTPS and uses the
whole set if the TV supplies no useful answers. A launch starts over HTTPS. If the app is not
confirmed visible, Lumo also tries the remote channel while the same TV is selected.
The optional `samsung_pins` array in that TV’s existing private device row holds app IDs, labels
and the native or deep-link launch choice. SmartCast shortcuts, catalog and backups stay separate.

**Power and groups.** A wake request broadcasts the TV’s hardware address in a Wake-on-LAN packet.
The device row needs an explicit boolean `samsung_wake_allowed` before direct, linked, automatic
or group wake can send a packet. Upgrades start with permission off. Settings exports carry neither
the permission nor the address. Disabling wake pauses any existing automatic power-on choice.
If the TV supplies no usable address, the owner can [enter one](settings.md#samsung-power-and-network-wake).
DeviceStore keeps it in the optional `samsung_wake_mac` field. Only wake packets use this field,
including linked and group wakes. Matching and automatic address changes still require the TV’s
own `mac`. A new pairing that supplies a valid address removes the manual one.

A TV that answers without `PowerState` can still take keys and app requests. Tapping **Power**
offers a choice, since even a sleeping TV can answer HTTPS. Groups send one volume step to
each member. Group power-off sends the Samsung toggle only after a fresh reading says the TV
is on. A successful send does not confirm the resulting state. The group keeps SmartCast
Eco Mode checks and individual failure messages.

**Offline checks.** Build `assembleDebug` and `assembleDebugAndroidTest` in the same private
scratch checkout. Run the Samsung section twice on an [isolated Android emulator](#verification).
Use a local checkout of Lumo TV Emulator with the Samsung remote lab, its Python and Qt
requirements and OpenSSL for the second run.

```sh
LUMO_SMOKE_QUICK=1 LUMO_SMOKE_ONLY=samsung \
node tools/smoke/emulator.mjs AVD_NAME app/build/outputs/apk/debug/app-debug.apk

LUMO_SMOKE_SAMSUNG_LAB=/path/to/lumo-tv-emulator LUMO_SMOKE_ONLY=samsung \
node tools/smoke/emulator.mjs AVD_NAME app/build/outputs/apk/debug/app-debug.apk
```

Both runs exercise a blocked request, Deny, Allow and reconnecting after a restart. The first
adds a Samsung TV beside an existing SmartCast TV and soundbar. [The network fixture](../tools/smoke/samsung.mjs)
checks the exact commands, pins, renewed approval, mixed groups and address recovery.
After a successful wake it revokes permission on that TV and tries **Power on all** with
the TV in standby. Both SmartCast devices should still respond. The Samsung TV should
stay in standby without a wake packet.
It also omits the token capability flag, first connecting without a token and then issuing
one after approval. Only the second attempt may save the TV.
It previews a voluntary TV report for the selected model without opening email or sharing it.
It also gives the paired display Lumo Hub, pauses Lumo Player and switches to Samsung.
Pressing Play on the Samsung remote must leave Lumo Player paused.
The test APK advertises two services and an unrelated speaker.
The Android emulator redirects the app’s wake packet to a loopback listener and blocks real broadcasts.

The second starts with no remotes and connects directly to [the Samsung lab’s receiver](../tools/smoke/samsungLab.py)
on loopback port 8002. [The check](../tools/smoke/samsungLab.mjs) reads the virtual screen after
navigation, a held volume key, typing in Search, tuning a channel, choosing HDMI, launching apps,
seeking, stopping playback and entering standby. It uses all three app-list and launch modes.
It also revokes the phone’s approval, checks that re-pairing keeps the same remote and pins, and
removes the pairing from the phone without changing approvals on the TV.
The virtual TV discards the approval and certificate when the test ends. Neither run verifies
Samsung firmware or wake from physical standby.

For 1.10.0 both checks passed on Android 10, 11, 12, 12L, 13, 14, 15, 16 and 17 emulators.
The first-device check used the minified release build on every version. The mixed-device
check also ran with that build on Android 10 and 17. Each release APK used for testing
was a copy signed with a disposable emulator key. No physical phone or TV was used.

On some Android versions, the shell can crop the last column at the system bars. In that case
the test APK reads the original button bounds from the same accessibility tree.

#### Samsung model profiles

The combined checks cover 166 Samsung model descriptions in Lumo TV Emulator. The
[model list](tv-models.csv) links to the public examples used to build each reply.
These examples describe the fields a TV can send. They do not confirm that Lumo Remote
works on that physical TV. The emulator also has separate startup tests for TV software.
Only the phone replies are counted below. The first two digits of the reported `device.model`
give the software group year, which can differ from the TV’s model year. The last two
columns count profiles that offer pairing and can overlap.

| Software group | Total | Offer pairing | No power reading | No usable MAC |
| --- | ---: | ---: | ---: | ---: |
| 2015 | 18 | 0 | 0 | 0 |
| 2016 | 14 | 0 | 0 | 0 |
| 2017 | 30 | 29 | 29 | 9 |
| 2018 | 16 | 16 | 16 | 2 |
| 2019 | 18 | 18 | 0 | 0 |
| 2020 | 21 | 21 | 0 | 1 |
| 2021 | 16 | 16 | 1 | 0 |
| 2022 | 15 | 15 | 0 | 3 |
| 2023 | 6 | 6 | 0 | 0 |
| 2024 | 6 | 6 | 0 | 0 |
| 2025 | 5 | 5 | 0 | 0 |
| 2026 | 1 | 1 | 0 | 0 |
| **Total** | **166** | **133** | **46** | **15** |

The [50 profiles missing one or both fields](settings.md#samsung-models-with-missing-power-or-wake-information)
include 11 that supply neither power status nor a usable address. The lab restricts
[33 other profiles](setup.md#discovery-only-samsung-profiles) to discovery. The phone must recognize the TV
but save nothing. On actual TVs, the result of the encrypted handshake decides whether pairing succeeds.

Run `python3 -BEP tools/smoke/samsungLab.py /path/to/lumo-tv-emulator --check-guide` to flag
new profiles or changes to pairing, power readings or wake addresses in the model list.
This reads only the built-in descriptions. To exercise them on Android, run this third check.
Replace `all` with comma-separated model codes to run a subset.

```sh
LUMO_SMOKE_SAMSUNG_LAB=/path/to/lumo-tv-emulator LUMO_SMOKE_ONLY=samsung \
LUMO_SMOKE_SAMSUNG_MODELS=all \
node tools/smoke/emulator.mjs AVD_NAME app/build/outputs/apk/debug/app-debug.apk
```

Each profile gets a new certificate and empty approvals. The app starts with no TV and connects
by address. Discovery-only profiles must leave no pairing. For the rest, the test approves the
phone, restarts the app, changes volume, opens Source and an app, and switches to standby. It
checks the whole wake packet on loopback. With a TV-supplied address, the test allows,
revokes and grants wake permission again, checking availability of automatic wake at each step.
When the TV gives no usable address, the test saves, forgets and replaces an address
and checks that automatic wake stays off.
The lab has no Wake-on-LAN receiver. All profiles share the same virtual remote and app behavior.
These checks exercise the reported fields and the phone’s choices. They cannot verify TV firmware.

In the first 145 checks for 1.11.0 on an Android 17 emulator, 117 profiles paired,
reconnected and passed the control, app, standby and wake-packet checks.
Lumo recognized the other 28 without saving a pairing or
sending a key. We ran 134 profiles in three batches on minified preview builds signed with
disposable keys. The signed 1.11.0 release APK passed 11 more profiles, including eight that
paired and three that only answered discovery. The extra results change no on-device
confirmations. The app reads only confirmed model codes from the list at build time.

For 1.12.0 we repeated the original 145 profiles and checked 21 more. All 166 passed on
Android 17 emulators with minified builds signed using disposable keys. Of these, 133 paired
and reconnected. The remaining 33 stopped at discovery. No physical Samsung TV was used.
One QE55LS03RAUXZG run stopped after volume up when Android reported an unresponsive app
under heavy host load. The same profile passed twice on fresh emulators with fewer running at once.

Of the 21 additional profiles, 16 paired and reconnected.
UE40JU6510, UE32K5579, UE32K5600, UE65KS8090 and
UE55MU6172 stopped at discovery without a saved pairing or a key press. UE55MU6120
paired even though it reported the same 2017 platform as UE55MU6172. For a quick check
that covers every combination of missing power status and missing MAC address, run
UE55MU7000, UN55NU7100, QN43LS03BDFXZA and QN65Q90TAFXZA.
The first three passed on both Android 10 and Android 17 emulators.

The following five cases also passed for 1.11.0 on Android 10, 11, 12, 12L, 13, 14, 15 and 16 emulators.

| Model | What the check exercised |
| --- | --- |
| UN40KU6300 | Recognize the TV without saving a pairing |
| UE55LS003 | Choose power and enter a wake address |
| QN55QN90AAFXZA | Choose power and use the supplied address |
| QN43LS03BDFXZA | Read power and enter a wake address |
| QN65S95HAFXZA | Read power and use the supplied address |

Android 10 also passed UE43KS7590 (discovery only), QA65Q7FAM (both fields missing)
and QE75Q800TALXXN (8K profile with both fields present).
The mixed-device run passed on Android 10 and 17. Switching to SmartCast or Lumo TV hid
Samsung power options and pins. Samsung playback commands left Lumo Player paused. Android 17
also passed the linked TV and soundbar power tests. These checks used no physical phone or TV.

To test a model outside the list, use a Lumo TV Emulator checkout that supports
`--samsung-reply`. In the same isolated setup, replace `LUMO_SMOKE_SAMSUNG_MODELS=all`
with `LUMO_SMOKE_SAMSUNG_REPLY=/path/to/redacted-reply.json`. The emulator reads one local
`/api/v2/` description of up to 64 KiB. It uses the model fields to simulate the reply and
generates the device name and any usable address. A missing token flag selects its
discovery-only behavior. This simulation cannot determine what a real TV would grant.

Use synthetic or redacted data. Omit personal names, serial numbers, device IDs, network
addresses and credentials. To preserve a usable `wifiMac` field, substitute a dummy address.
Keep the file out of version control and test logs. No description file goes to the phone.
An Android 17 emulator also passed the pairing, controls and wake checks with a synthetic
reply outside the built-in list. This case is excluded from the model counts.

In a separate check, a minified 1.11.0 preview build on an Android 17 emulator paired with the
**UE55LS003** reply, which omits both power and the MAC address. After an app restart, pressing
**Right** moved the offline **TV-3.0-32** Tizen development menu to Settings. **Left** returned
to the menu. The check compared the guest display after each key. Lumo TV Emulator handled phone
approval and forwarded the keys. Pairing with the retail TV remains unverified.

#### Samsung apps and hardware reports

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

On the first real Samsung TV, verify discovery, Allow, saved pairing after restart, key holds,
typing, apps, standby and network wake. Check the reported power state and hardware address,
whether the token and certificate survive a software update and how often the TV asks for Allow.

Pairing without the TV’s own remote and setting up Wi-Fi on a new TV would require a Samsung
image that runs those services. Samsung's app has been
studied. It reaches a TV over Bluetooth, where the phone waits and the TV connects to it, and it
sets up a new TV's Wi-Fi through a Samsung account. What the TV expects on its side can only be
learned from a TV image. A Samsung setup flow would require its own permission review under the
[Bluetooth setup rules](proximity-pairing.md#requirements-for-any-future-bluetooth-setup).
Until then a Samsung TV must already be on the home network, and its owner confirms the Allow
prompt with the TV's remote.

Use [the model guide](setup.md#which-samsung-tvs-to-try) as a starting point. Model year alone
cannot establish support. A [2017 MU7000](https://github.com/Gathin23/cleanyourtv/blob/main/docs/devices/samsung-tizen.md)
report describes remote pairing with a token. A [2016 KU6290](https://github.com/home-assistant/core/issues/177252)
report describes legacy PIN pairing. Lumo requires HTTPS and a token over the encrypted remote
channel on port 8002. Cleartext control, legacy pairing, Art Mode and UPnP volume readings are
outside this preview.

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
