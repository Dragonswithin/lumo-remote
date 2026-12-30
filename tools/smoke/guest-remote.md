# Check the 1.8 phone preview against the TV guest

Use two disposable guests with no home network route. The TV session owns the headless
TV running build `565e769e8095`, its guest-only PIN reader and its state observer. The
phone session owns one silent Android 17 emulator and the controls below. Run no other
phone peers or discovery responders. The test does not exercise Bluetooth or Cast.

## Preparation

Use private scratch under `/var/tmp` for the SDK, AVD, Android home and test identity.
Copy the unsigned preview, sign the copy with a disposable key for installation in
the empty AVD and compare the uncompressed contents of every APK entry with the
original. Use no saved pairing, app storage or test-only build of the phone app.

In a new network namespace with only loopback up, hide USB, use an isolated adb
server and start `Remote37` on port 5584 with `-no-window -no-audio -no-snapshot`.
Check the AVD name, API, virtual hardware and absence of other links. Install only
the test-signed preview. Use the TV session's private Unix socket that leads to
port 7345 in the TV guest. Start the opaque relay in the Android namespace.

```sh
python3 -I -B tools/smoke/guest-relay-test.py
python3 -I -B tools/smoke/guest-relay.py "$guest_socket" &
relay=$!
```

Wait for `up` in `$TMPDIR/guest-relay.state`. The virtual phone reaches this one
listener at `10.0.2.2:7345`. Run `node tools/smoke/guest-phone.mjs` with the steps
below in that same namespace. For `pair`, pipe the four digits directly from the
TV guest to standard input. Keep shell tracing off. Never capture a PIN page,
pass a PIN as an argument or record pairing material.

## Expected results

Record a TV observation before and after each step. A phone step only indicates
an action attempted. If either side disagrees, keep both observations and check
the agreed API before changing software. Never repeat a key to mask a failure.

| Phone step | Required guest evidence |
| --- | --- |
| `prepare request`, then `pair`, then `open` | One PIN challenge and one new paired phone. The TV accepts its authenticated status request. Let first-use defaults settle. |
| `menu`, `down`, `up`, `back` | The menu opens, selection advances once and returns, then the menu closes. |
| `louder`, `quieter` | With active TV speakers, one relative step up and one down restore the original level. Mute stays unchanged. |
| `inputs hdmi2` | The selected input changes to HDMI-2. |
| `pad`, `inputs hub`, `move`, `inputs hdmi1` | Availability is false, true, false. The Hub actually opens. Only there does the swipe move the TV pointer right. Returning to HDMI ends the visit without a held button. |
| `text`, `erase` in a guest test field | The field contains `abc`, then `ab`, with no duplicate characters. |
| Start the guest's synthetic silent film, then `pause`, `seek`, `play`, `stop` | The guest confirms playing, paused at a stable position, paused near half the duration, advancing again, then idle. The phone bar follows the same title, position and state. |
| While playing, cut and restore only the relay | An offline press has no effect on the guest, including after reconnect. No extra pairing appears. One fresh press produces exactly one change. |

For an outage start `offline-press` in parallel. At `Volume key ready`, send
`SIGUSR1` to the relay. On `down` the phone taps Volume Up once. Read the guest
and phone during the interruption. Send `SIGUSR2`
and wait for `up` to reconnect. This tests a loss of reachability with the
phone still on Wi-Fi. Use `view` for a fixed list of phone controls. From
Lumo Player the source display is named `player` instead of `inputs`. End the
relay with `SIGTERM`, stop the AVD, revoke the guest pairing and stop the TV
guest through its owner. Delete the private scratch, including the temporary
signing key. Keep only sanitized results.

## Observed on 30 December 2026

The Android 17 emulator ran the 1.8.0 build 19 preview. Its unsigned APK had
SHA-256 `00bd7851ee973123171417b44942f8e9dd7f5ec7f223657d87ce2f5e77c946eb`.
All 134 entries matched after test signing. The headless guest ran the released
Lumo programs. No app or TV protocol change was needed.

- The guest reported zero phones, an active pairing request, then one phone.
  Menu focus went from 0 to 1 and back to 0. Back closed the menu. Volume
  went from 20 to 21 to 20, with mute off throughout.
- From HDMI-5, the phone selected HDMI-2, Hub and HDMI-1. The guest reported
  the Apps and inputs page on Hub. Pointer availability went from false to
  true to false. The guest counted 13 moves, 233 pixels of travel and 17
  frames. No button remained held and no timeout fired.
- The temporary picture-mode name went from empty to `abc` to `ab`. The
  guest discarded the edit.
- The 180-second silent USB film paused at 6,596 ms. Seeking halfway while
  paused left the guest at 90,000 ms and the phone showing 1:30 / 3:00.
  The guest confirmed the clock advanced after Play.
- During an approximately 11-second outage the phone disabled Pause and
  Stop, then hid the bar. The guest continued playing and volume stayed at
  20. After reconnect the bar returned and volume was still 20. One new
  Volume Up raised it to 21 and Volume Down restored 20. Stop returned
  Player to idle and cleared the bar.
- The phone selected HDMI-5 again. After closing the relay and the AVD,
  the guest confirmed removal of the only pairing before shutdown.

The guest state is sampled. It cannot establish frame-accurate latency,
radio behavior or how physical hardware handles the same commands.
