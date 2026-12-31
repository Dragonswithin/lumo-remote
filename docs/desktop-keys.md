# Desktop keyboard, version 1

Only a paired phone can use `/lumo/keyboard`. Both Wi-Fi and Bluetooth use the
existing pinned TLS connection, phone token and API responses. The TV is the
authority for the active screen and permitted combinations.

## Availability

`GET /lumo/keyboard` returns `ITEM` with `VERSION` 1 and a Boolean `AVAILABLE`.
Only the foreground desktop returns true. A missing path (`URI_NOT_FOUND`) or
another version leaves the ordinary keyboard unchanged. The phone checks on
opening the keyboard or touchpad, after input changes and after refusals.
While waiting with either control open, check every two seconds on Wi-Fi or
three on Bluetooth. Stop checking when both close or the remote leaves the
foreground. Never route a pending desktop event into another TV field.

## Sending input

`PUT /lumo/keyboard` takes a UTF-8 JSON object of at most **1,024 bytes**,
including escaping and the envelope. One example is

```json
{"VERSION":1,"VISIT":4032391904,"SEQ":1,"EVENTS":[{"T":"K","KEY":"C","MODS":["CTRL"]}]}
```

- `VISIT` is a random unsigned 32-bit integer for one keyboard visit.
  `SEQ` is a positive integer starting at 1 and advancing per batch.
- `EVENTS` contains 1 through 32 events, applied in order, all or none.
- `{"T":"S","TEXT":"Hello 🌍"}` types 1 through 256 Unicode characters
  independent of the desktop layout. No control characters. Split long input
  on Unicode scalar boundaries, checking the serialized size of each request.
- `{"T":"K","KEY":"TAB"}` is one complete press and release. Optional `MODS`
  is an array drawn from `CTRL`, `ALT`, `SHIFT`, `SUPER`. No held state travels
  over the wire. The phone repeats Backspace, Delete and arrows after 400 ms
  and then at most ten times per second, ending when the finger lifts.

| KEY | When allowed |
| --- | --- |
| ESC, TAB, ENTER, BACKSPACE, DELETE, INSERT, HOME, END, PAGE_UP, PAGE_DOWN | With or without modifiers |
| UP, DOWN, LEFT, RIGHT, SPACE, F1 through F12, SUPER | With or without modifiers |
| A through Z, 0 through 9, MINUS, EQUAL | Requires CTRL, ALT or SUPER |

Plain letters always use `S`. The TV refuses combinations that exit or terminate
the desktop, including Ctrl+Alt with a function key, Backspace or Home. The phone
shows one short sentence on refusal and never retries a refused batch.

`BUSY` is no refusal. A long text has filled the TV's queue, nothing of this batch
was typed, and the TV doesn't count it as seen. The phone sends the same batch
again as if the answer had been lost.

## Delivery and privacy

Until the desktop ends the TV remembers the last sequence for each of the
last eight visits. It acknowledges a duplicate with success and no effect.
The phone sends one batch at a time. If its answer is lost, the same batch
may travel again with identical events, visit and sequence on either route
for at most ten seconds from the first attempt. Once that window closes the
phone discards the uncertain batch. On interruption or refusal, only certainly
unsent text before the first queued key stays in the field, waiting for an
explicit **Send**. The phone drops that key and everything after it and tells
the user. Even Backspace is a boundary. Text from different fields or commands
must never be joined.

The desktop does not tell the phone whether a field is secret. The phone
masks input, disables suggestions and autocorrection, and requests no
personalized learning from Android's keyboard. No text goes to logs,
diagnostics or saved state. Closing the keyboard discards its draft,
modifier state and pending repeats.

## Phone controls

Keyboard opens the touchpad and phone keyboard together when the desktop
is in front. The pad shrinks in portrait and sits beside the field in
landscape. Tap a modifier once for the next key, twice to lock it and once
more to release it. One underline means the next key, two mean locked.
TalkBack announces the state and offers a Lock action. Start is announced
as “Start key” and sends `SUPER`. Fn opens F1 to F12,
Nav opens the editing and navigation keys, and ABC returns to the main row.
Only the two extra rows highlight their row switch.

## Offline check

Use a disposable, isolated Android 17 emulator with audio and windows off,
the debug app and its test APK. In the smoke harness run
`LUMO_POINTER=1 LUMO_DESKTOP=1 node tools/smoke/bluetooth_screens.mjs`.
The simulated TV withholds acknowledgements after applying one event and
checks that Send delivers only the portion before Tab. The check also
switches back to the ordinary TV field. Wait for `$TMPDIR/desktop-ready`
before collecting the layout and recovery pictures and stopping the peer.
This check uses virtual Wi-Fi. The JVM tests simulate a handover during
delivery. Neither check establishes compatibility with a real TV desktop.

On 30 December 2026 the app also typed into the TV's own programs, `lumo-phone`
and Base, on a computer with a made-up desktop behind them. A pasted text of 3,099
characters, é, an emoji, Enter, Ctrl+C and a click arrived once and in order. For
that, `lumo-phone` had to pass on Base's word that its queue is full as `BUSY`.
