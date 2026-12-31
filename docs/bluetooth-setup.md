# First pairing over Bluetooth with a code on the TV · Version 1

**In development.** This is the contract between Lumo Remote and a TV running Lumo TV for pairing a phone when
neither has Wi-Fi. The phone half is built. Every row of [the failure table](#when-something-goes-wrong) passed
on Android 14 and 17 emulators without Wi-Fi, with a [simulated TV](../tools/smoke/setupTv.mjs), camera and
radio. The app on Android 17 and the TV’s own programs then passed four steps [together](../tools/smoke/codeJoint.mjs),
still with a simulated camera and radio: Don’t Allow, a link lost before `FINISH`, a link lost before the answer
`PAIRED`, and the volume while neither had a network. On December 30, 2026 a physical Android 17 phone with Wi-Fi off
paired with a real TV and controlled it: 696 requests, 696 replies. Release builds leave it out until the project
owner decides to release it. It needs Android 14. The link, the TLS connection and the saved key are the ones that
[Bluetooth control](development.md#bluetooth-control-for-a-paired-lumo-tv) already uses. Pairing with a PIN on the
home network stays as it is. Here the code’s secret and a question on the TV take the place of the PIN.

## The steps

The rear buttons are enough: Volume moves, Input selects.

| | TV | Phone |
| --- | --- | --- |
| 1 | **Menu → System → Phones → Add a Phone.** The code comes by itself. A new TV begins with this page and needs one press on **Show Code**: “Show Code turns on Bluetooth to set up a phone.” | **Add a TV → Scan Code.** Asks for the camera and Nearby devices, then opens the camera. |
| 2 | The code and the time left. “In Lumo Remote, choose Add a TV, then Scan Code.” | “Point your phone at the code on the TV.” |
| 3 | No change. | “Connecting to your TV…” |
| 4 | The code disappears. “Let Lumo Remote control this TV? Allow only if your phone shows” and below it, large, **4821**. **Don’t Allow** is selected, **Allow** is below it. | **4821**, just as large. “Check that your TV shows the same number. Then choose Allow on the TV.” |
| 5 | “Finishing…” | “Finishing…” |
| 6 | “Lumo Remote can control this TV now.” | “Your phone is ready. It controls this TV without Wi-Fi.” |

Show the code only once the TV has its Bluetooth address and is advertising. Until then the page says “Starting
Bluetooth…”. If Bluetooth stays away for 20 s, or the TV has given it up, say “Bluetooth isn’t ready. Try again.” If
Bluetooth ends while a code is on the screen, the TV shows a new code by itself. The code lasts **120 s** and the
question **60 s**. Back, Screen Off, standby, another input or a restart ends either one. After Allow, leaving
the page no longer ends the setup.
Only standby, turning Phone Control off or 20 s without `FINISH` do: “The phone didn’t finish. Show a new code.”
After a code has ended, **Show Code** brings a new one. Opening the page and Show Code do the same, and each makes a
new secret. The TV keeps it in memory only and erases it when the code ends or is used.

**Who can choose.** A new code ends the link of a phone that controls the TV over Bluetooth, so Show Code and Allow need
the buttons on the TV or a phone on Wi-Fi. Opened any other way, the page has no code yet, only **Show Code**, and
says “Use the buttons on the TV.” Keyboards, mice, assistants
and held keys can choose neither, and the question takes no keys for its first 0.7 s.

**Bluetooth goes back.** Only `PAIRED` leaves **Control Without Wi-Fi** on. Every other end returns the switch to
what it was before the code: leaving the page, time running out, Don’t Allow, no answer, a lost link, a missing `FINISH`,
a restart, and a crash of the Bluetooth worker, Phone Control or the menu. Save the earlier setting before
turning Bluetooth on, so that the next start can restore it. After a refusal Bluetooth stays on for 3 s more, so
that the phone can read the answer.

**No code** appears if Phone Control is off, the Bluetooth extra is missing (the page says so) or the TV cannot save
a phone: “The TV can’t save a phone right now.”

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
    NUMBER = first 4 bytes of HMAC-SHA-256(secret, "lumo setup number 1" | BOUND) mod 10000, always 4 digits

Text is UTF-8, lengths are two bytes, and numbers are big-endian. Compare proofs in constant time. The secret
never leaves the code. The exporter ([RFC 8446](https://www.rfc-editor.org/rfc/rfc8446#section-7.5)) ties the
proof to this one connection, so a copy of it is worthless on another.

Both sides test these values, with secret `000102…0f`, `X` `202122…3f` and `DEVICE_ID` `lumo-remote-test`:

| `DEVICE_NAME` | `BOUND` | `PROOF` | `NUMBER` |
| --- | --- | --- | --- |
| `Pixel` | 58 bytes | `4bd8cd7979a57014351882b31e3ee2ebde02cf98251b22cfa48ee5791869b677` | `4467` |
| `Küche 📱` (U+00FC, U+1F4F1) | 64 bytes | `161f08873bc12fee68d1f7a463b75a0943e14ac504cdaf8dd32d1175be758d6f` | `1929` |
| `Phone 121` | 62 bytes | `3c26ab0581c495fff7ad8b7d5327a95edc84a9756aca5e9928a1b26a5f223755` | `0002` |

The code for `C1:22:33:44:55:66`, PSM 129, that secret and the digest `404142…5f` is
`4c554d4f0181c12233445566000102030405060708090a0b0c0d0e0f404142434445464748494a4b4c4d4e4f505152535455565758595a5b5c5d5e5f`.

**No half pairing.** At Allow the TV creates a key but keeps it in memory, where it is good only for `FINISH`.
`FINISH` saves it in one step and may be repeated. The phone saves the pairing only after `PAIRED`. If the link
drops in between, the phone reconnects and repeats `FINISH`. Without `PAIRED` it saves nothing. `BUSY` or `FAILURE`
as the answer to `WAIT` or `FINISH` means that the TV could not do it just now. The phone asks again. After `BUSY` to
`FINISH` the link ends, so the phone reconnects first and sends the same key. The phone reads the answer before it
treats an ended link as lost.

**The first normal request.** After `PAIRED` the phone saves the pairing and then reads `GET /lumo/bluetooth` with the
new key on the same link. That claims the key. Until then an earlier key of the same `DEVICE_ID` keeps working.

**A key nobody has.** If the phone dies after the TV has saved, its key is never used. **Phones** lists such a
phone as “Not finished” until its first normal request. After 24 hours of running time without one, the TV removes
the new key. An earlier key of that phone stays. **Control Without Wi-Fi** stays on in this case. The owner sees
the switch and can turn it off.

**A TV without a network address.** The phone saves it with the host `0.0.0.0`, which every earlier app version can
read. When the phone finds the same certificate and serial number on the home network, it saves the real address.
Until then the app opens no network connection to this TV, because Android would take that address for the phone itself.

**Existing pairings.** If the phone knows the certificate, it asks “This TV is already set up. Pair again?”
first. If the TV knows the `DEVICE_ID`, its question adds “This replaces that phone’s earlier key.” The old key
works until the first normal request with the new one.

## When something goes wrong

| Case | What happens | Phone says |
| --- | --- | --- |
| Another QR code | Keep scanning. | “That isn’t a Lumo TV code.” |
| Later version | Stop. | “Update Lumo Remote to use this code.” |
| Different certificate | Stop before sending a request. | “This isn’t the TV that showed the code.” |
| Expired, closed or used code, or an old photo | `BLOCKED` | “This code no longer works. If the TV is asking about another phone, choose Don’t Allow. Then show a new code.” |
| Wrong proof | `CHALLENGE_INCORRECT` and the link ends. The third ends the code (`MAX_CHALLENGES_EXCEEDED`). No waiting time: 128 bits cannot be guessed. | The same |
| Someone else photographs the code and is faster | The TV asks, but your phone shows no number. Choose Don’t Allow. | One of the next two |
| Second phone while the TV asks | `BLOCKED`, because the code is used up. The question stays open. | As for a used code |
| No link for 15 s: another phone holds the TV’s one link, Bluetooth is off again, or the TV is too far away. The phone cannot tell which. | Keep trying, then stop. | “Lumo can’t reach the TV. Show a new code and try again.” |
| A paired phone connects during setup | `BUSY`, and the link ends. Its key stays valid. The phone does not reconnect by itself for 30 s, but a key press may. | As for a lost link |
| Link lost before the proof | The code stays valid. Reconnect once. | “Connecting to your TV…” |
| Link lost during the question, 5 s without `WAIT`, or the app closed | The question closes and nothing is saved. | “Connection lost. Show a new code.” |
| Don’t Allow, or 60 s without an answer | `PAIRING_DENIED` | “The TV didn’t allow this phone.” |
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

## Agreed

The project owner chose ZXing as the reader and allowed the camera permission, asked for only when scanning. The
first pairing with a real TV took place together with the owner, who scanned the code and chose Allow, after every
step had passed in the simulated setup. The owner also decides when release builds get it.

## Open risks

1. **Connecting without a scan.** Settled for one phone, so the no-scan rule stays. The documentation promises the
   device object, not the connection. A physical Android 17 phone connected this way to a real TV. On the
   [virtual radio](bluetooth-versions.md) Android 14, 16 and 17 connected to a random address they had never scanned.
   Android 15 passes the address type on in the same way in its source but was not run. Phones of other makers are
   untested. If one fails, add one 10 s scan for Lumo’s service after the code is read, with
   [`BLUETOOTH_SCAN`](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions)
   marked `neverForLocation`. That needs a new permission and a change to the privacy policy. The
   [Companion Device Manager](https://developer.android.com/develop/connectivity/bluetooth/companion-device-pairing)
   is the weaker choice: Location must be on, it adds a system dialog, and it opens no connection itself.
2. **The TV’s radio.** Settled with one TV and one phone. Range and busy surroundings are untested.
3. **The proof.** Settled. Android 14 and 17 and the TV’s own TLS code exported the same 32 bytes in ten of ten
   connections, on emulators. [SetupCodeTest](../app/src/test/java/app/lumoremote/SetupCodeTest.kt) holds a proof
   and a number for both sides to check against.
4. **Blocking.** Someone in radio range can keep the link busy and prevent setup. They cannot gain control.
5. **The camera.** One phone read the code from a real TV. Other rooms, distances and cameras are untested.
