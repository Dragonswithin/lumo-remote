# Android virtual Bluetooth check

Run only on a fresh disposable API 37 emulator inside a loopback-only Linux network namespace.
Use the scratch and isolation setup of `tools/smoke/cast-tv` under `project_step.py`, with no
USB devices or external bridge. Keep SDK copies, AVD, adb server and logs under the same
`/var/tmp` scratch. Use `-no-audio -no-window -netsim-args '--hci-port 39431'` and keep the
virtual Bluetooth radio enabled. The host peer connects only to netsim over loopback TCP.

Build `assembleDebug assembleDebugAndroidTest`. Before starting the AVD, check the test APK.
The Android Gradle plugin gives the first instrumentation entry the default runner’s name.

```bash
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
"$ANDROID_HOME/build-tools/37.0.0/aapt" dump xmltree "$test_apk" AndroidManifest.xml > "$TMPDIR/manifest"
for check in BluetoothPermissionCheck LanKeyCheck BluetoothCheck BluetoothWalkCheck; do
    grep -q "app.lumoremote.testing.$check" "$TMPDIR/manifest" || exit 1
done
```

Install both APKs on the guarded AVD without granting permissions. The example uses emulator
port 5584. The permission test uses the real settings screen with a synthetic ready TV.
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
Compare the bounds of Settings, Menu, Exit, Info, OK, the three volume buttons, Prime Video
and Keyboard on Wi-Fi, then over LE with `NONE`, `UNREPORTED` and `SOUNDBAR`. All should match.
Check both lines on the disabled Cast tile. With virtual Wi-Fi off, tap Prime Video and
YouTube in turn. The simulator should report each as the current TV app.
