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

## Second joint check · Player library v1

Use a new private pairing, the headless Android emulator and the isolated relay above.
Run the build with the replacement question. Record the phone and guest revisions,
transport, fixture size and monotonic observations from the guest. This is a plan.
The earlier playback check did not exercise library access.

Ask the TV session for a silent test source with 1,000 numbered artists, a folder, a
search term with known results, one cover, a resumable film and a following film in
that queue. Its observer must distinguish a received command, a presented screen and
a real start. It should report only synthetic ordinals, focus, times, page offsets,
counts, active queue index and saved positions. Do not capture codes, titles, artwork,
addresses, tokens or identifiers. Keep the guest owner’s remove and stop commands
available even after failure.

### Permission on the TV

1. With Player open and access off, tap Shortcuts → Player library. Expect one TV
   question with Not Now focused and no titles on the phone. A read or a poll must
   never open another question. Use Android Back to return to the app’s remote,
   leaving the question on the TV. Do not send the TV Back key.
2. For the timing case ask the guest owner to hold the question before presentation
   while navigating with `shortcuts library wait-grant phone-back wait-shortcuts
   phone-back wait-ok`. Wait for each Android screen so the next Back cannot
   be swallowed by the preceding transition.
   Run `node tools/smoke/guest-phone.mjs early-ok` from the settled remote.
   At `Remote OK ready`, release the hold. On the guest's first displayed frame
   write `visible` to a fresh `$TMPDIR/guest-question-visible` in the phone scratch.
   Remove the marker afterwards. The driver waits at most ten seconds and taps
   OK once. Check on the guest that the key arrived less than 700 ms after the
   first presented frame. Focus and permission must stay unchanged. If presentation
   cannot be gated or the key arrived late, leave this check open. Two attempts
   using timed taps during Android navigation recorded no early OK in the simulator.
3. With the question open and the guest using its speakers, press Volume Up and
   Down, then Mute twice. Observe each change and restoration on the guest.
   The question remains open with the same focus. Home and Power Off each dismiss
   it with no grant. Restore Player and ask again after each case.
4. Once the guard has elapsed, press the app’s Right or Down arrow. Wait for the
   TV to present Allow, then send a separate OK. Reopen Library. The TV should
   report one grant for this phone, no new question and a page of sources.

### Lists, access and playback

- Walk through the source and a folder. Scroll all 1,000 rows down and back,
  checking the synthetic ordinals, fresh offset zero, scroll restoration and the
  guest’s page requests. Back goes to the parent. Search for the fixture term,
  open a title and compare its details and visible cover with the guest. Clear
  search and pull to refresh. The TV should see a new request at offset zero.
- Play the resumable film from the start and then resume from a known saved mark.
  After each tap check the guest’s active ordinal, actual start count, position,
  pause state and queue against the phone’s playback bar. Next advances exactly
  one item in the same queue. A current film or video requires confirmation.
  Cancel leaves playback unchanged. Confirming sends one PLAY without a prior Stop.
  Verify the old position was saved and the new film started. Repeat with the
  original film ending while the question is open. The choice still starts once.
- Revoke this phone’s permission in Player settings with a list and cover visible.
  Check after the next answer or five-second access check that the app has no rows,
  cover, detail or search text. Back and a late response must not restore them.

### Loss, recovery and transport

Have the guest signal acceptance of a later page and hold the reply. Cut only
the relay, then restore it. Verify recovery by polling the same sequence or by a
fresh read after a disconnect, without duplicate rows. Do the same immediately
after PLAY commits but before the response leaves the guest. Record the guest’s
start count before the tap, during loss and after reconnect. It must rise by
exactly one. A missing answer must never trigger another PLAY. If the guest
cannot gate replies, report the timing gap instead of claiming a lost reply.

The relay carries opaque TLS. It cannot set the app’s Bluetooth route or change
LIMIT. Expect 20 over Wi-Fi. Keep the guest run with LIMIT 8 open until a virtual
Bluetooth path is available. A TV returning eight rows to a request for 20
tests short pages only. On Bluetooth expect no cover requests.

### Rehearse with the simulated TV first

Use `node --test tools/smoke/playerLibrary.test.mjs` in project scratch for the
clock-controlled cases. On the isolated debug AVD with its test APK, run
`LUMO_LIBRARY_JOINT=1 node tools/smoke/bluetooth_screens.mjs` inside the
phone namespace, without the guest relay. Wait for `bluetooth-screens-ready`.
The peer opens Player with an unapproved phone. Check only the anonymous
observations in `$TMPDIR/library-state.json`. Compare deltas between steps.
For the long scroll use the [TalkBack walk](bluetooth_hci.md#long-lists-and-handover)
on the numbered fixture. The initial page determines whether to expect 49 or
124 updates. Returning through offset zero must clear the stale total without
making another announcement.

| Marker in private scratch | Expected observation |
| --- | --- |
| `library-open` | After Home or Off, turn the TV on if necessary and pulse this marker to reopen Player. |
| `library-hold-list` | The first page at offset 500 or later stays pending until the marker is removed. |
| `library-cut-list`, `library-cut-play` | On Wi-Fi set one marker before the request. Wait for offline and a drop. Remove it within 30 s. Check page or play recovery, playPuts and actualStarts. |
| `library-revoke` | Access goes off and any held page is cancelled. Removal permits another question. |
| `library-eight` | Cap responses at eight without changing the phone’s requested limit on Wi-Fi. |
| `library-play-busy` | Final BUSY. Keep the title open, show the busy message immediately and make no play poll. |
| `library-play-rejected` | BUSY error. Read the same sequence once. STALE confirms refusal and the title stays open. |
| `library-play-legacy` | BUSY error after reservation. PENDING leads to STARTED with no busy message. |
| `library-play-pending` | The TV finishes in two seconds even if the phone never polls. |
| `library-play-unavailable` | Show “Playback didn't start” on the title. |

Set one play marker per tap. Check that `playPuts` rises by one, `playPolls` counts only result
reads, and `actualStarts` rises by one only for legacy and pending. Clear each marker before the next tap.

For the Android 17 outage check, start on the simulated remote with access granted,
Player idle and no markers. Run `node tools/smoke/guest-phone.mjs library-recovery`
in that same namespace. The driver drops the submission reply with a 2.8 s cut.
It checks recovery on the title, leaving the title, a refusal, a 32 s cut past
result expiry and revocation. Count all result polls, including those the TV can no
longer associate with a PLAY. Require one submission per tap and no expired poll.

For the separate virtual radio check add `LUMO_LIBRARY_BT=1` with the existing
isolated LE simulator and disable virtual Wi-Fi after setup. Require
`radio.maxLimit` of eight, no wide polls and no artwork. Use held pages and
revocation there. Dropping a reply would terminate the simulator’s LE bridge.
Stop the peer before starting the guest relay. The simulator cannot establish
how the TV programs handle any of these cases.

For any disagreement, preserve both observations and report which side differs
from v1 before changing either. Restore the relay, remove the throwaway pairing,
confirm its removal, then stop the guest and dispose of the Android scratch.

### Rehearsal with the simulated TV, 30 December 2026

Android 17, isolated Wi-Fi, app at `ba45909`, no audio or window. The guest
comparison is still pending. The simulated question opened on Not Now.
Volume moved 18 → 19 → 18, mute toggled twice, Home and Off each dismissed
a question. A separate Right and OK granted access. Revoking it cleared the
films and showed the permission notice. A search returned two matching films.

The simulator reported one start at zero. Cancel left it paused at 12,574 ms.
Confirming the replacement saved that position. The reply was dropped and
the connection cut. One poll recovered the result, with one replacement
and one new start. Resume returned to 12,574 ms and Next advanced the queue
from index 0 to 1 of three. The 1,000-artist walk took 163 scrolls, recovered
one lost page at offset 500, reached the end and returned to the first row.
TalkBack observed 49 changes for the 49 additional pages and none on return.

In the Android 17 follow-up for PLAY, final BUSY and UNAVAILABLE took zero result
polls. A BUSY error followed by STALE took one. All three kept the same title
and list, with no extra title or page reads. The legacy BUSY error followed by
PENDING and STARTED produced one PLAY, one start and no busy message. The peer
received the four polls 269, 525, 1,534 and 2,544 ms after receiving PLAY.

In a separate timing run at `b7cc4a9` a simulated start finished independently
after 10 ms. The Android 17 clock measured the following times from the tap.

| Observation | Elapsed |
|---|---:|
| Tap handler | 0 ms |
| Current player read complete | 5 ms |
| PLAY written | 34 ms |
| PENDING returned | 40 ms |
| STARTED read and parsed | 374 ms |
| Remote visible by its second frame | 496 ms |

The simulator saw the same socket on all three requests. Allowing for the required
250 ms first poll delay leaves 246 ms including transport and drawing. These times
describe one simulator run. They do not measure how fast the TV shows a picture.

At `b7cc4a9` a 2.8 s cut reproduced the return to Shortcuts. The simulator
still reported READY. An unanswered power read disposed the library and
cancelled its pending result check. After the phone fix, Android 17 gave
the following results against the isolated simulator. Each row dropped
the PLAY reply and recorded one submission with zero duplicates.

| Cut | Result reads | Starts | Phone after reconnect |
|---|---:|---:|---|
| 2,813 ms | 1 | 1 | Remote with playback controls |
| 2,814 ms, Back during the cut | 1 | 1 | Stayed on Shortcuts until Back |
| 2,813 ms, BUSY | 1 | 0 | Same title and busy message |
| 32,052 ms, rotated during the cut | 0 | 1 | Remote with playback controls after comparing current playback |
| 2,813 ms, grant revoked after start | 1 | 1 | Permission prompt, no library titles |
