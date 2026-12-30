# First pairing over Bluetooth with a code on the TV · Version 1

**Draft.** Nothing here is built. This is the contract between Lumo Remote and a TV running Lumo TV for
pairing a phone when neither has Wi-Fi. It needs Android 14. The link, the TLS connection and the saved key
are the ones that [Bluetooth control](development.md#bluetooth-control-for-a-paired-lumo-tv) already uses.
Pairing with a PIN on the home network stays as it is. Here the code’s
secret and a question on the TV take the place of the PIN.

## The steps

The rear buttons are enough: Volume moves, Input selects.

| | TV | Phone |
| --- | --- | --- |
| 1 | **Menu → System → Set Up a Phone → Bluetooth.** “Show Code turns on Bluetooth to set up a phone.” | **Add a TV → Scan Code.** Asks for the camera and Nearby devices, then opens the camera. |
| 2 | The code, the time left and **Close**. “In Lumo Remote, choose Add a TV, then Scan Code.” | “Point your phone at the code on the TV.” |
| 3 | No change. | “Connecting to your TV…” |
| 4 | The code disappears. “Let Lumo Remote control this TV? Your phone shows 4821.” **Don’t Allow** is selected, **Allow** is next to it. | “Does your TV show 4821? Choose Allow on the TV.” |
| 5 | “Lumo Remote can control this TV now.” | “Your phone is ready. It controls this TV without Wi-Fi.” |

Show the code only once the TV has its Bluetooth address and is advertising. After 8 s without both, say
“Bluetooth isn’t ready. Try again.” The code lasts **120 s** and the question **60 s**. Close, Back, Screen
Off, standby, another input or a restart ends either one. Every Show Code makes a new secret. The TV keeps it
in memory only and erases it when the code ends or is used. If a phone is allowed, **Control Without Wi-Fi**
stays on. Otherwise the switch returns to what it was. If Phone Control is off or the Bluetooth extra is missing,
the page says so and shows no code.

## What the code holds

60 bytes in one byte-mode segment: QR version 4 (33 × 33), error correction M, mask 0, no ECI.

| Bytes | Content |
| --- | --- |
| 0–3 | `LUMO` in ASCII |
| 4 | Version, `1`. It means Bluetooth LE and a static random address. |
| 5 | Channel (PSM), 128–255, today 129 |
| 6–11 | The TV’s address in the order it is written. The top two bits are `11`. |
| 12–27 | One-time secret, 16 random bytes |
| 28–59 | SHA-256 of the TV’s certificate (DER), the same value the app saves as its pin |

Draw it black on white, 16 pixels per module at 1080 lines with 4 white modules around it: 656 × 656 pixels,
about 45 cm on a 60-inch TV. In generated pictures it was readable from 0.5 to 3 m in 1280 × 720 camera frames
and to 5 m in 1920 × 1080. Keep the code and the number out of screen pictures, the phone API and assistants.

## Messages

Connect to the address and open the channel as for Bluetooth control. Offer **TLS 1.3 only** and accept only the
certificate from the code. Then send `PUT /lumo/setup` with JSON and `Host: lumo`. The TV answers this path only
over Bluetooth, and only TLS 1.3. Every body and every `ITEM` has `VERSION` 1.

| `OP` | Phone sends | TV answers |
| --- | --- | --- |
| `PROVE` | `DEVICE_ID`, `DEVICE_NAME`, `PROOF`, within 5 s of opening the channel | `STATE: ASKING`. The secret is now used up. |
| `WAIT` | Nothing more, once a second, on the same connection | `ASKING`, or `ALLOWED` with `AUTH_TOKEN` |
| `FINISH` | The new key in the `AUTH` header, within 20 s of Allow | `PAIRED` with `NAME`, `MODEL`, `SERIAL` |
| `CANCEL` | Nothing more, on the same connection | `CLOSED` |

    X      = TLS exporter, label "EXPERIMENTAL lumo setup 1", empty context, 32 bytes
    BOUND  = 00 | X | length of DEVICE_ID | DEVICE_ID | length of DEVICE_NAME | DEVICE_NAME
    PROOF  = HMAC-SHA-256(secret, "lumo setup proof 1" | BOUND), 64 lowercase hex digits
    NUMBER = first 4 bytes of HMAC-SHA-256(secret, "lumo setup number 1" | BOUND) mod 10000, 4 digits

Text is UTF-8, lengths are two bytes, and numbers are big-endian. Compare proofs in constant time. The secret
never leaves the code. The exporter ([RFC 8446](https://www.rfc-editor.org/rfc/rfc8446#section-7.5)) ties the
proof to this one connection, so a copy of it is worthless on another.

**No half pairing.** At Allow the TV creates a key but keeps it in memory, where it is good only for `FINISH`.
`FINISH` saves it in one step and may be repeated. The phone saves the pairing only after `PAIRED`. If the link
drops in between, the phone reconnects once and repeats `FINISH`. Without `PAIRED` it saves nothing. One case
remains: the phone dies after the TV has saved. Paired Devices then lists a phone whose key nobody has, until
that phone is set up again or removed.

**Existing pairings.** If the phone knows the certificate, it asks “This TV is already set up. Pair again?”
first. If the TV knows the `DEVICE_ID`, its question adds “This replaces that phone’s earlier key.” The old key
works until `FINISH` has saved the new one.

## When something goes wrong

| Case | What happens | Phone says |
| --- | --- | --- |
| Another QR code | Keep scanning. | “That isn’t a Lumo TV code.” |
| Later version | Stop. | “Update Lumo Remote to use this code.” |
| Different certificate | Stop before sending a request. | “This isn’t the TV that showed the code.” |
| Expired, closed or used code, or an old photo | No link, or `BLOCKED`. | “This code no longer works. Show a new one on the TV.” |
| Wrong proof | `CHALLENGE_INCORRECT` and the link ends. The third ends the code (`MAX_CHALLENGES_EXCEEDED`). No waiting time: 128 bits cannot be guessed. | The same |
| Someone else photographs the code and is faster | The TV asks, but your phone shows no number. Choose Don’t Allow. | “This code no longer works…” |
| Second phone | The TV holds one phone link. The first right proof wins. Others try for 15 s. | “The TV is busy with another phone.” |
| A paired phone connects during setup | `BUSY`. Its key stays valid and it can return afterward. | As for a lost link |
| Link lost before the proof | The code stays valid. Reconnect once. | “Connecting to your TV…” |
| Link lost during the question | The question closes and nothing is saved. | “Connection lost. Show a new code.” |
| Don’t Allow, or 60 s of silence | `PAIRING_DENIED` | “The TV didn’t allow this phone.” |
| 100 devices already paired | `TOO_MANY_PAIRED_DEVICES` before the question | “Remove a device on the TV first.” |

**Log** only the step reached, the result word, counts and durations. Never log the code, secret, proof, number,
key, address, certificate, name or ID. The app keeps no camera picture.

## Android calls

| Need | Call | Android 14 to 17 |
| --- | --- | --- |
| Camera | [`CameraManager.openCamera`](https://developer.android.com/reference/android/hardware/camera2/CameraManager) | `CAMERA` permission |
| Address | [`getRemoteLeDevice`](https://developer.android.com/reference/android/bluetooth/BluetoothAdapter#getRemoteLeDevice(java.lang.String,%20int)) with `ADDRESS_TYPE_RANDOM` | Returns a device “even if this adapter has never seen that device”. |
| Link | [`connectGatt`](https://developer.android.com/reference/android/bluetooth/BluetoothDevice) over LE | Needs only `BLUETOOTH_CONNECT`. This form is deprecated in 17 but still there. |
| Channel | [`createInsecureL2capChannel`](https://developer.android.com/reference/android/bluetooth/BluetoothDevice#createInsecureL2capChannel(int)) | The app supplies the PSM. No Bluetooth bond. |
| Proof | [`SSLEngines.exportKeyingMaterial`](https://developer.android.com/reference/android/net/ssl/SSLEngines) | Since Android 12, for the platform’s own TLS |

The documented Bluetooth changes in Android [16](https://developer.android.com/about/versions/16/behavior-changes-all)
and 17 ([all apps](https://developer.android.com/about/versions/17/behavior-changes-all),
[apps for 17](https://developer.android.com/about/versions/17/behavior-changes-17)) concern lost bonds and RFCOMM
sockets. This flow uses neither.

## Open risks

1. **Connecting without a scan.** The documentation promises the device object, not the connection. On the
   [virtual radio](bluetooth-versions.md) Android 14, 16 and 17 connected to a random address they had never scanned.
   Android 15 passes the address type on in the same way in its source but was not run. No physical phone has done
   it. **Try this first, and keep the no-scan rule if it works.** If a phone fails, add one 10 s scan for Lumo’s
   service after the code is read, with [`BLUETOOTH_SCAN`](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions)
   marked `neverForLocation`. That needs a new permission and a change to the privacy policy. The
   [Companion Device Manager](https://developer.android.com/develop/connectivity/bluetooth/companion-device-pairing)
   is the weaker choice: Location must be on, it adds a system dialog, and it opens no connection itself.
2. **The TV’s radio.** No phone has been paired this way on a real TV. Lumo TV’s rules allow it only in the
   virtual setup so far.
3. **The proof.** Android and the TV use different TLS libraries. Check first that both export the same bytes.
4. **Blocking.** Someone in radio range can keep the link busy and prevent setup. They cannot gain control.
5. **The camera.** Flicker, moiré and reflections of a real TV are untested.

## Decisions for the project owner

- Allow first pairing over Bluetooth on a real TV.
- Add the camera permission and choose the code reader.
- Save a TV without a network address in `remote.json`. The address is added when the phone meets the same
  certificate on the home network. Today every saved TV needs one.
