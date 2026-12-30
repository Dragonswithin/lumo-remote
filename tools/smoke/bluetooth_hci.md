# Android virtual Bluetooth check

Run only on a fresh disposable emulator inside a loopback-only Linux network namespace.
Use API 37 except for the version checks below.
Use the scratch and isolation setup of `tools/smoke/cast-tv` under `project_step.py`, with no
USB devices or external bridge. Keep SDK copies, AVD, adb server and logs under the same
`/var/tmp` scratch. Use `-no-audio -no-window -netsim-args '--hci-port 39431'` and keep the
virtual Bluetooth radio enabled. The host peer connects only to netsim over loopback TCP.

Build `assembleDebug assembleDebugAndroidTest`. Before starting the AVD, check the test APK.
The Android Gradle plugin gives the first instrumentation entry the default runner’s name.

```bash
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
"$ANDROID_HOME/build-tools/37.0.0/aapt" dump xmltree "$test_apk" AndroidManifest.xml > "$TMPDIR/manifest"
for check in BluetoothPermissionCheck LanKeyCheck BluetoothCheck BluetoothWalkCheck PointerCheck LibraryScrollCheck; do
    grep -q "app.lumoremote.testing.$check" "$TMPDIR/manifest" || exit 1
done
```

Install both APKs on the guarded AVD without granting permissions. Use emulator port 5584.

## Version checks for 1.8

Start with virtual Wi-Fi on. The script pairs with the simulated TV and checks Back at the
receiving end. It verifies the transport of each press. Run once per image, with a fresh
AVD each time. The version check exits on completion. Use English and leave enough room
for the remote without scrolling (810 × 1800 at 320 dpi works).

```bash
LUMO_VERSION_CHECK=1 LUMO_LIBRARY=1 LUMO_POINTER=1 LUMO_PERMISSION_TEST=1 LUMO_LIBRARY_BT=1 \
    node tools/smoke/bluetooth_screens.mjs
```

API 29 and 33 skip the radio peer, check the Android 14 requirement in place of the switch,
click on the touchpad and open a Player folder. API 34 grants access and checks one
Bluetooth command. API 36 exercises denial, grant, radio, process and revocation cases.
A second tap after denial must open app settings. The test sets Android's `user-fixed`
permission flag for permanent denial because the app doesn't ask again.
Opening Android settings backgrounds the remote, so also revoke the permission through
Android's package manager while a confirmed Bluetooth connection is in use.
API 37 checks opt-in with local network access already granted, radio off and on, background
process death and Bluetooth control. Use a fresh AVD again for the separate checks below.

## Android 17 instrumentation

### Interrupted controls

On a fresh AVD with both APKs installed and virtual Wi-Fi enabled, run

```bash
echo TV > "$TMPDIR/bluetooth-volume-target"
LUMO_HANDOVER=1 LUMO_LIBRARY_BT=1 LUMO_POINTER=1 node tools/smoke/bluetooth_screens.mjs
```

The virtual TV holds one reply after accepting a held seek, a relative volume step,
the first text batch and a movement with the pointer button down. Each time the host
cuts virtual Wi-Fi. The Android test calls the same remote model as the UI, waits for
Bluetooth, sends a fresh Back, restores Wi-Fi and sends a separate Back over Wi-Fi.
Require four deliveries of each Back route, no replay, one volume step and a released
pointer. The phone must retain the two distinct unsent characters through both route
changes and deliver them once when the test calls Send. A timeout alone cannot pass.
If another network callback arrives before Back, wait for the route to settle. The peer
verifies where the command actually arrived.

On the Android 17 emulator the peer counted four Back commands on each path. The
measurements below run from starting the action to observing Bluetooth ready and from
enabling virtual Wi-Fi to observing Wi-Fi ready. They include the time to join the
network and poll the app state. The held-key check samples every 450 ms.

| Interrupted action | What happens on the remote and TV | Bluetooth ready | Wi-Fi ready |
| --- | --- | ---: | ---: |
| Hold fast-forward | One step lands. Repeating stops on the missing reply. Press again to continue. | 810 ms | 4,594 ms |
| Volume up | One step lands. The meter reads 19 after starting at 18 on both paths. | 564 ms | 4,632 ms |
| Type 18 characters | The TV keeps the first 16. The open field keeps the last two until the person taps Send or closes it. | 516 ms | 4,574 ms |
| Drag | The pointer moves once. The new visit releases the button before any further input. Start a new drag to continue. | 473 ms | 4,824 ms |

The peer observed one button down, one move and a release at the start of the next
visit. No timeout release was needed. The old visit lacked its closing release because
its reply was lost. The separate final release on closing the pad was harmless.

### Permission, HTTPS and radio checks

Start with a fresh AVD again.
The permission test uses the real settings screen with a synthetic ready TV.
It denies the system prompt, returns from app settings and opens the screen again. Require
one result, zero setting changes and no second prompt. Grant only local network access and
run the HTTPS test on the same AVD. Confirm that Bluetooth access is still denied. The server
reads Back and drops its reply. Cold, reused and stale connections must never deliver it twice.

```bash
set -eu
avd_adb() { "$ANDROID_HOME/platform-tools/adb" -s emulator-5584 "$@"; }
test "$(avd_adb shell getprop ro.kernel.qemu)" = 1
test "$(avd_adb shell getprop ro.build.version.sdk)" = 37
offline_check() {
    name=$1
    shift
    avd_adb shell am instrument -w -r "$@" "app.lumoremote.test/app.lumoremote.testing.$name" > "$TMPDIR/result"
    cat "$TMPDIR/result"
    grep -q '^INSTRUMENTATION_RESULT: result=PASS' "$TMPDIR/result"
    grep -q '^INSTRUMENTATION_CODE: -1' "$TMPDIR/result"
}
offline_check BluetoothPermissionCheck
avd_adb shell am force-stop app.lumoremote
avd_adb shell pm grant app.lumoremote android.permission.ACCESS_LOCAL_NETWORK
avd_adb shell dumpsys package app.lumoremote | grep 'BLUETOOTH_CONNECT: granted=false'
offline_check LanKeyCheck
avd_adb shell am force-stop app.lumoremote
avd_adb shell pm grant app.lumoremote android.permission.BLUETOOTH_CONNECT
virtual_tv() (
    check=$1
    shift
    python3 -I -B tools/smoke/bluetooth_hci.py "$@" &
    peer=$!
    trap 'kill "$peer" 2>/dev/null || true; wait "$peer" 2>/dev/null || true' EXIT
    for attempt in {1..200}; do
        test -s "$TMPDIR/bluetooth-ready" && break
        kill -0 "$peer"
        sleep 0.1
    done
    pin=$(cat "$TMPDIR/bluetooth-ready")
    offline_check "$check" -e pin "$pin"
    wait "$peer"
    trap - EXIT
)
virtual_tv BluetoothCheck --drop-first
virtual_tv BluetoothWalkCheck --walk
```

`BluetoothCheck` runs the production route, LE channel, pinned TLS and HTTP parser. The
virtual TV truncates a power reply on PSM 128. The read must finish over the scripted Wi-Fi
path. That path reports the TV switch off and then on with PSM 191. After explicit phone
opt-in the next channel must use 191. The TV takes one Back and cuts its reply short. Wi-Fi
must see zero keys. Require both Android PASS and the peer's two sessions, eight requests,
two keys and two partial replies.

`openMs` includes the first authenticated endpoint reply and `keyMs` times a warm Back.
Virtual advertising and software scheduling differ from the physical devices.

`--drop-first` closes the first LE link as soon as the controller reports it. Require two links,
one empty and no application payload on the first. Omit that flag for the ordinary startup.
The JVM tests independently inject status 133, a second error, cancellation, permission loss,
radio shutdown and expiry of the original deadline.

`--walk` adds a loopback Wi-Fi endpoint with the same temporary certificate as the LE stream.
Five times, the emulator disables Wi-Fi, sends Back over Bluetooth, enables Wi-Fi and sends Back
while Bluetooth still owns the route. Only after a pinned Wi-Fi reply does it send the next
Back on Wi-Fi. It then turns off the screen, wakes it, checks a fresh connection and finishes
the activity. The in-memory pairing disappears with the test.

On each Bluetooth channel the peer requires an authenticated `GET /lumo/bluetooth`, followed
by `GET /lumo/volume`. The seven replies report TV, SOUNDBAR, NONE, a missing endpoint, TV,
SOUNDBAR and NONE. On the fourth trip, `URI_NOT_FOUND` must lead to a read of
`/menu_native/dynamic/tv_settings/audio/tv_speakers`. The saved TV route and the reply
`On` should give TV control. On the second trip, the phone also sends one relative Volume Up
through the TV’s Bluetooth channel. The saved volume route must stay unchanged.

Require both Android and Python checks to pass. Expect seven channel closures, twelve Back
presses and one Volume Up on Bluetooth, and five Back presses on Wi-Fi. All five Wi-Fi keys
must reuse pooled connections (`pooledKeys=5`). The baseline is 28 Bluetooth requests, including
seven volume reads and one speaker read. A slow Wi-Fi return can add a four-second volume
refresh and, on trip four, another speaker read.

`screenOffMs` and `exitMs` measure the emulator event or finish request through the return from
the app’s close worker. `screenLeMs` and `exitLeMs` measure from the peer’s L2CAP disconnect to
the controller’s disconnection event. A single combined disconnect is reported as `combined`.
The emulator stays asleep and the sender process stays alive long enough for the peer to detect
a retained link. Do not attribute Android’s own waiting time to a running app session.

For screen review, restore virtual Wi-Fi, then run `node tools/smoke/bluetooth_screens.mjs`.
It uses an ordinary debug APK, ephemeral pairing and simulated TV for both paths. Wait for
`$TMPDIR/bluetooth-screens-ready`, record the Wi-Fi layout and disable virtual Wi-Fi. Check
the badge and the disabled Cast shortcut without moving the keyboard or navigation pad. Check
**Settings → Control without Wi-Fi** in both themes. The initial TV has no volume endpoint.
Write `TV`, `SOUNDBAR`, `UNREPORTED`, `NONE` or `MISSING` to `$TMPDIR/bluetooth-volume-target`
and wait for the next four-second read. The HDMI bar reports 35 and muted for `SOUNDBAR`.
For `UNREPORTED`, the same bar takes keys but the meter must show a dash and no mute mark,
even though the disabled fields still contain 18 and On. For the paired bar case, start the fixture with
`LUMO_BLUETOOTH_BAR=1`. Check for **Needs Wi-Fi** on a fixed output and on a missing
endpoint, then confirm the saved bar returns on Wi-Fi. Send SIGTERM to the launcher and
wait for it before disposing of the emulator.

For the tightest layout, use 720 × 1440 at 320 dpi with font scale 1.4 and bottom alignment.
Compare the bounds of Settings, Menu, Exit, Info, OK, the three volume buttons, Photos
and Keyboard on Wi-Fi, then over LE with `NONE`, `UNREPORTED` and `SOUNDBAR`. All should match.
Check both lines on the disabled Cast tile. With virtual Wi-Fi off, tap Player and
Photos in turn. The simulator should report each as the current TV app.

## Installed apps and the stock catalog

Start the screenshot TV with `LUMO_CATALOG=1` on virtual Wi-Fi. The remote shows Player,
Photos and Cast an app. The two saved stock pins only offer Unpin under hidden buttons.
**Add shortcut** omits Web apps and TV web page. **Installed apps** offers Lumo Player,
Photos and Notes. Neither disabled nor locked entries should appear.

Create `lock-photos` and `partial-report` under `$TMPDIR`. The next read drops Photos and
offers Retry. Create `missing-report` there to remove the whole list. Neither case may show
SmartCast suggestions. Remove those three flags, create `stock-software` and restart the
disposable app without clearing its data. Check for the two original stock buttons, Web apps,
TV web page and the usual suggestions on stock firmware.

For saved buttons, start with the same Lumo fixture and no stock flag. Create `hold-report`
and restart the disposable app. Tap Photos as soon as the remote appears. Expect one
`Program launched before report`. The launch releases the answer. Leave the remote visible
for 12 seconds and check there was no further `Program report requested`. Remove `hold-report`,
create `missing-report` and restart the app. Photos should still open. Remove `missing-report`
and set `lock-photos`. Tap Photos again. Expect one `Rejected locked program` followed by
one fresh report and a disabled button. A tap on the disabled button sends nothing.

## Paired Player library

The [v1 contract](../../docs/player-library.md) has an offline simulator. Run
`node --test tools/smoke/playerLibrary.test.mjs` in the project scratch directory.
For the phone UI use the isolated, headless screenshot TV with `LUMO_LIBRARY=1`,
virtual Wi-Fi enabled and audio disabled. The files below are empty flags under
`$TMPDIR`. The fixture prints operation names and counters, never search text.

1. Open Shortcuts. Expect no ASK. Open **Player library** while the TV is on HDMI.
   Expect the instruction to open Player on the selected TV. Tap **Open Player**.
   Until allowed, no sources or titles should be visible. Tap **Ask on TV** once.
   Check the ASK count stays at one through the next recheck.
2. Create `library-allow`. Browse **Harbor Media → Films**. Create `library-stale`
   and tap Harbor Lights. Expect the list to reload once. Remove the flag,
   open the title and return to Films. Back again goes to Harbor Media.
3. Create `library-slow-search` and `library-slow-art`. Search for Harbor.
   Expect one SEARCH followed by polls, with no access GET between them. Open
   Harbor Lights while its picture is still pending. TITLE should replace ART.
4. Create `library-lost-play` and tap **Resume**. Require one PLAY, one resume,
   one lost reply and a GET with the same number. No duplicate operation. The
   regular remote should show the film and its transport controls.
5. Remove all three delay/loss flags. Return to the list. Remove `library-allow`
   and expect the titles to disappear by the next permission check. Grant again,
   set `library-locked` and check the updated film list omits Harbor Lights.
   Set `library-closed` during a pending operation and expect **Open Player** again.
   Set `library-old` or `library-version` and reopen Shortcuts. Neither should
   offer a library. Stop the fixture and discard the emulator with its scratch.

### Long lists and handover

For the scrolling check, enable `library-many`, `library-lost-list` and
`library-allow`. Open **Harbor Media → Artists** at the top in English.
Run the following on a fresh, isolated Android 17 emulator with the test APK
installed, `-no-audio` and no other accessibility service enabled. Turn on
TalkBack only inside that emulator. Dismiss its notification prompt if shown
and check that the Artists list is still in front before starting the walk.

```bash
test "$(avd_adb shell getprop ro.kernel.qemu)" = 1
test "$(avd_adb shell getprop ro.build.version.sdk)" = 37
test "$(avd_adb shell settings get secure enabled_accessibility_services)" = null
avd_adb shell settings put secure enabled_accessibility_services com.google.android.marvin.talkback/.TalkBackService
sleep 4
if avd_adb shell dumpsys window | grep mCurrentFocus | grep -q GrantPermissionsActivity; then
    avd_adb shell input keyevent KEYCODE_BACK
    sleep 1
fi
avd_adb shell dumpsys window | grep mCurrentFocus | grep app.lumoremote.MainActivity
avd_adb shell am instrument -w -r -e mode full \
  app.lumoremote.test/app.lumoremote.testing.LibraryScrollCheck
avd_adb shell settings delete secure enabled_accessibility_services
```

Expect 1,000 artists down and back, one dropped reply at offset 500, one recovered
page and no more than 200 references per list. The check counts changes to the polite
accessibility status with TalkBack running. The count is a description on a stable
node, with no text row or gap in the list. After the initial 20, expect 49
updates. Layout events are counted separately. Returning through old rows must
make no new announcements. No speech is played or recorded.
To check revocation, reopen Artists and use `-e mode revoke`. Remove `library-allow`
within 25 seconds of `stage=bottom`. Verify that the visible rows disappear.

For Bluetooth use `LUMO_LIBRARY_BT=1` and `library-allow` in the same isolated setup.
Start a search with `library-slow-search` and turn off the emulator's Wi-Fi while
the search is pending. Expect a fresh search on the virtual radio. Check the
`Virtual LE library` counters for a maximum limit of eight, zero wide polls and
zero artwork requests. Restore virtual Wi-Fi and stop the fixture.

### Checking a TV without the new features

Use the virtual TV with `LUMO_LIBRARY=1` and `LUMO_CATALOG=1`, leaving
`LUMO_POINTER` unset. Create `library-old` and `bluetooth-old` in scratch.
Restart the disposable app. Look for Keyboard without Touchpad, Shortcuts without
Player library and TV Settings without Control without Wi-Fi. Installed TV apps
should still be available. Close Settings. Replace `bluetooth-old` with
`bluetooth-off` and reopen Settings. The switch should be disabled with a prompt
to enable control on the TV first. Remove `bluetooth-off` and wait for the
switch to become available without leaving Settings.

## Saved TV websites

Start the screenshot TV with `LUMO_WEBSITE=1` on virtual Wi-Fi. It seeds a TV page and a
phone link on one pairing, without enabling Bluetooth. The TV page should be disabled with
**Not on Lumo TV yet** on the remote and under Shortcuts. Tap the disabled tile and check
that the simulator receives no launch. Add shortcut still offers Phone browser and omits
TV web page. Create `$TMPDIR/stock-software` and restart the disposable app without clearing
its data. The same saved page should now be enabled and TV web page offered again. Tap the
TV page once and expect one `Stock launch` in the fixture. It records the request without
loading a site. Leave the phone link alone.

## Virtual touchpad

### Screen availability

Use two fresh, isolated Android 17 AVDs in succession with the debug and test APKs.
Keep the emulator headless with `-no-audio` and the virtual Wi-Fi link initially up.
Both runs require an image with TalkBack installed and no accessibility service
enabled. Each enables TalkBack inside the disposable emulator for this check only.
The second run uses the virtual radio and restores the virtual Wi-Fi link on exit.

```bash
# First AVD
LUMO_POINTER_SWITCH=1 node tools/smoke/bluetooth_screens.mjs
# Second AVD with the virtual HCI peer
LUMO_POINTER_SWITCH=1 LUMO_POINTER=1 LUMO_LIBRARY_BT=1 node tools/smoke/bluetooth_screens.mjs
```

Check HDMI → Hub → HDMI with a held button. Look for one discovery while closed,
a stable disabled notice during the next unavailable poll, no periodic checks on Hub,
and no further checks after closing. The fixture also refuses a heartbeat during a
second drag. The next write must be a release before the status read. A late lift
from the old visit must have no effect after Hub returns. The peer must count
five button presses, three normal lifts, two cancelled drags and no timeout releases.

The Android 17 simulation recorded one polite description change on each transport
with TalkBack enabled, including the next poll. No speech was played or recorded.
Times include checking the model and asking the peer for counters. The key measurement
starts after selecting Hub. The release measurement starts after selecting HDMI.

| Simulated connection | Unavailable poll | Key to ready | Return to HDMI and release | Longest held interval |
| --- | ---: | ---: | ---: | ---: |
| Wi-Fi | 2,005 ms | 70 ms | 95 ms | 352 ms |
| Bluetooth | 3,040 ms | 250 ms | 401 ms | 371 ms |

Both runs ended with zero duplicate, invalid, held or expired presses. The injected
refusal leaves one visit without a final X in that visit. The peer checks the X in
the new visit before allowing the recovery read.

### Movement and release

Use the same isolated emulator with virtual Wi-Fi restored. Start the simulated TV in scratch.

```bash
LUMO_POINTER=1 node tools/smoke/bluetooth_screens.mjs > "$TMPDIR/pointer.log" 2>&1 &
display=$!
```

With the flag omitted, the TV returns `URI_NOT_FOUND` for `/lumo/pointer`. The enabled peer
has an eight-minute deadline. After readiness, measure the virtual Wi-Fi path first.

```bash
offline_check PointerCheck -e link wifi
avd_adb shell am start -W -n app.lumoremote/.MainActivity
```

Disable virtual Wi-Fi on the disposable emulator and wait for the Bluetooth
badge. Open the touchpad, move continuously for at least five seconds, tap, hold for more than
a second and release. Close the pad and wait for the Bluetooth interval to settle.

After the manual gestures, keep the peer running and virtual Wi-Fi off. Check that the test APK
contains `app.lumoremote.testing.PointerCheck` in its merged manifest. Run the following on the
isolated emulator only, using the same guarded adb wrapper. The check opens the seeded remote
and feeds motion for five seconds. It then holds a button stationary and backgrounds the activity.
The last pointer request must release the button. A passing run reports all input deltas accounted
for, at most 62 movement requests per second and at least three idle heartbeats. The median
and p95 measure Android's time from issuing
the paired PUT until receiving its answer, including any wait for the shared channel. Each
run checks the active route before and after every PUT to reject mixed timings.

```bash
offline_check PointerCheck -e link bluetooth
```

Stop the simulated TV and inspect the aggregate counters.

```bash
kill -TERM "$display"
wait "$display"
grep -E '^(Pointer |Virtual LE pointer )' "$TMPDIR/pointer.log"
```

The fixture prints cumulative totals at a final X event and at shutdown, without coordinates,
identifiers or request bodies.

* `Pointer` covers both transports. Check `invalid=0`, `missingX=0`, `lastX=1`, `held=0`
  and `expired=0`. A repeated sequence succeeds without applying its events again.
  `empty` counts empty batches and `maxHeldGapMs` measures the longest interval between
  accepted batches with a button down. A second of silence releases held buttons.
* `Virtual LE pointer` counts received Bluetooth events by kind, including left and right
  button presses and releases, and X. `moves` counts packets containing movement. The longest
  continuous burst ends at a gap above 350 ms, a closing X or a channel change. Divide
  `longestSamples - 1` by the first-to-last arrival span in seconds for `updatesPerSec`.
  Check `longestMs` alongside that rate to detect a short burst during a longer swipe.
* `peerReplyMeanMs` and `peerReplyMaxMs` measure each successful Bluetooth PUT from receipt
  of the full request through handing the reply to the virtual controller. The phone’s
  round-trip latency also includes radio and Android scheduling. `fastRequests` counts
  requested maximum intervals up to 15 ms. `fastUpdates` counts completed updates up to
  15 ms. These are observed intervals. The peer cannot see Android’s requested priority.

## Scan Code

Use a fresh AVD with Android 14 or 17, both APKs installed and no permission granted. Set `ZXING_JAR` to the
ZXing core jar in the Gradle cache and draw the codes before starting the emulator.

```bash
node tools/smoke/codeSetup.mjs --draw
# Start the emulator as above, with this option added.
#   -camera-back "imagefile:$TMPDIR/setup-code.png"
node tools/smoke/codeSetup.mjs
```

[setup_radio.py](setup_radio.py) carries the virtual radio’s bytes to [setupTv.mjs](setupTv.mjs), which ends TLS and
applies the [contract](../../docs/bluetooth-setup.md). The script replaces the picture between steps, so the app’s
real camera, reader, Bluetooth and TLS code runs each time. Require `PASS`. It lists every step it checked. The
secret is synthetic and fixed, because the camera shows a fixed picture.

### With the TV’s own programs

[codeJoint.mjs](codeJoint.mjs) takes the place of `codeSetup.mjs` and lets a script of the Lumo TV project lead. That
script runs Base and Phone Control in a closed guest. The two sides share only the folder `$JOINT` with two Unix
sockets, one for the virtual radio and one for the orders. The emulator still has no network and reaches nothing
but this guest. Start both sides with a time limit. Either one ends when the other does.
