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
the desktop, including Ctrl+Alt with a function key or Backspace. The phone
shows one short sentence on refusal and never retries a refused batch.

## Delivery and privacy

Until the desktop ends the TV remembers the last sequence for each of the
last eight visits. It acknowledges a duplicate with success and no effect.
The phone sends one batch at a time. If its answer is lost, the same batch
may travel again with identical events, visit and sequence on either route
for at most ten seconds from the first attempt. Once that window closes the
phone discards the uncertain batch. Only certainly unsent text stays in the
open field, waiting for an explicit **Send**.

The desktop does not tell the phone whether a field is secret. The phone
masks input, disables suggestions and autocorrection, and requests no
personalized learning from Android's keyboard. No text goes to logs,
diagnostics or saved state. Closing the keyboard discards its draft,
modifier state and pending repeats.
