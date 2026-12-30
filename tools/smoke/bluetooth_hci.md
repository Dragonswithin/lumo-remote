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
for check in LanKeyCheck BluetoothCheck; do
    grep -q "app.lumoremote.testing.$check" "$TMPDIR/manifest" || exit 1
done
```

Install both APKs on the guarded AVD without granting permissions. The example uses emulator
port 5584.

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
avd_adb shell am force-stop app.lumoremote
avd_adb shell pm grant app.lumoremote android.permission.BLUETOOTH_CONNECT
python3 -I -B tools/smoke/bluetooth_hci.py &
peer=$!
trap 'kill "$peer" 2>/dev/null || true; wait "$peer" 2>/dev/null || true' EXIT
for attempt in {1..200}; do
    test -s "$TMPDIR/bluetooth-ready" && break
    kill -0 "$peer"
    sleep 0.1
done
pin=$(cat "$TMPDIR/bluetooth-ready")
offline_check BluetoothCheck -e pin "$pin"
wait "$peer"
trap - EXIT
```

The check runs the production route, LE channel, pinned TLS and HTTP parser. The
virtual TV truncates a power reply on PSM 128. The read must finish over the scripted Wi-Fi
path. That path reports the TV switch off and then on with PSM 191. After explicit phone
opt-in the next channel must use 191. The TV takes one Back and cuts its reply short. Wi-Fi
must see zero keys. Require both Android PASS and the peer's two sessions, eight requests,
two keys and two partial replies.

`firstKeyMs` includes startup, the endpoint check, a power read and Back. `openMs` includes the first authenticated endpoint reply and `keyMs` times a warm Back.
Virtual advertising and software scheduling differ from the physical devices.
