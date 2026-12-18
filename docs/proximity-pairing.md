# Proximity pairing research

[Development](development.md) · [Current setup instructions](setup.md#set-up-a-tv-without-a-remote)

Early SmartCast displays let an owner start setup with a mobile device before the TV joined
the home network. The original setup screen differs from the language screen in later firmware.
**The VIZIO M60-D1 disables the Bluetooth Low Energy (BLE) proximity service on stock firmware
11.0.120.1-1.** Enabling that service requires custom firmware. Lumo Remote pairs over the local
network. The Bluetooth checks here run only in tests.

## How setup changed

| Display or app | What the owner did |
| --- | --- |
| Early [M-Series](https://cdn.vizio.com/manuals/kb/mxxdxmanual.pdf#page=14) and [P-Series](https://cdn.vizio.com/documents/p50c1/um-p50c1.pdf#page=14), pp. 14–15 | Turn on the TV with its rear power button. Start setup and choose a language on the tablet. Hold it near the lower-right logo. Choose home Wi-Fi on the tablet afterward. |
| Early [E-Series](https://cdn.vizio.com/manuals/kb/exxdxmanual2.pdf#page=10), pp. 10–11 | Use the same sequence with a phone or tablet. The [quick start guide](https://cdn.vizio.com/misc/QuickStartGuides/kb/ExxuD0qsg.pdf#page=16) calls for at least five seconds near the logo and offers Wi-Fi selection if Bluetooth is unavailable. |
| Later [E-Series](https://cdn.vizio.com/documents/e65e0/um-e65e0.pdf#page=10), [M-Series](https://cdn.vizio.com/documents/m55e0/um-m55e0.pdf#page=10) and [P-Series](https://cdn.vizio.com/manuals/kb/pxxe1manual.pdf#page=10), p. 10 | Android users matched the setup Wi-Fi name on the screen with a display in the app. These guides give iOS users the instruction to hold the phone near the logo. |
| [VIZIO Mobile today](https://www.vizio.com/en/vizio-mobile-app) | Join the same Wi-Fi network, select the TV and enter its four-digit PIN. [Support](https://www.onntvsupport.com/s/article/Pairing-a-Smart-Phone-or-Tablet-to-your-VIZIO-SmartCast-Device) warns that first-time setup may require the original remote. |

The early guides give this sequence without a LINK button. The [M-Series quick start guide,
p. 29](https://cdn.vizio.com/misc/QuickStartGuides/kb/MxxD3qsg.pdf#page=29) lists Bluetooth LE
support. The guides leave open which messages travel over Bluetooth, when the TV accepts a PIN
request and whether the older workflow used a PIN at all. The five seconds describe how long
to hold the phone near the logo. The protocol timeout is unknown.
Pairing a [voice remote](https://www.vizio.com/content/dam/asset-portal/us/en/2026/documentation/tv/mini-led/2026%20Mini%20LED%20User%20Manual%20Non-QuickFit%20v1.pdf#page=17)
and [linking an account](https://www.vizio.com/en/vizio-account/link-your-tv) are separate steps.

## What the TV does

The separate Lumo TV project compared two startup configurations of the M60-D1 firmware offline.

- **Stock startup.** The proximity service was disabled. No Bluetooth controller commands were
  observed through 185 seconds at language selection. The virtual LINK key did not start scanning.
- **With the earlier startup settings restored in a disposable guest.** The service registered
  as a GATT client, set LE scan parameters and enabled scanning before the language screen.
  Scanning continued there. A second run with no remote input requested active scanning for
  4.375 ms every 12.5 ms with duplicate reports allowed. These are TV scan parameters.
  The phone’s advertising interval remains unknown. The TV reported `BLE=false` in both configurations.
  In another boot, scanning continued even though the wizard never appeared.
- **Mobile setup screen.** A later isolated test restored the choice between SmartCast Mobile
  and an infrared remote. The TV scanned and read the synthetic discovery report on that page.
  Restoring the choice and seeing a report still leaves phone pairing unverified.

The relevant direction is **phone advertises → TV scans**. A phone-side Bluetooth search could
miss a listening TV. The TV’s client registration suggests that a phone would also serve GATT
requests. [Discovery and GATT roles](https://developer.android.com/develop/connectivity/bluetooth/ble/ble-overview)
are distinct. Scanning started without pressing LINK in the modified wizard. Stock startup
remained inactive.

### Three discovery controls

The TV project delivered three synthetic, nonconnectable reports to the scanner. The Android
project [replays their bytes](../app/src/test/java/app/lumoremote/ProximityBeaconTest.kt) offline.
The TV observations below come from the separate TV trial. The JVM tests check only the last column.

| Synthetic report | TV scanner observation | Lumo replay |
| --- | --- | --- |
| Lab beacon | Ignored the unrelated manufacturer. | Reject company `0xFFFF`. |
| VIZIO ID test | Logged a product mismatch and still evaluated signal strength. | Keep the four body bytes for the matching company. |
| Setup ID test | Read product, version and target information. | Keep the distinct product and version bytes, including the trailing zero in the data. |

A signal check alone cannot establish a product match. The beacon could not accept connections.
The TV requested no connection and showed no PIN. A real phone payload, platform differences,
GATT exchange and any handoff to Wi-Fi remain unverified.

## What Lumo can check offline

The TV code references manufacturer-specific advertising data with VIZIO’s company identifier.
The [Bluetooth SIG assignment](https://www.bluetooth.com/wp-content/uploads/Files/Specification/HTML/Assigned_Numbers/out/en/Assigned_Numbers.pdf#page=221)
is `0x0058`. The [data type specification, §1.4](https://www.bluetooth.com/wp-content/uploads/Files/Specification/HTML/CSS_v14/out/en/core-supplementary-features/data-types-specification.html)
leaves the rest of the field to the manufacturer. The identifier alone cannot establish the
product, authorize a connection or identify the intended TV.

[ProximityBeacon](../app/src/proximityTest/java/app/lumoremote/ProximityBeacon.kt) holds the three
16-byte fixtures. It checks the exact flags and the complete local name `Lab` before passing the
manufacturer field to [ProximityAdvertisement](../app/src/proximityTest/java/app/lumoremote/ProximityAdvertisement.kt).
The general reader rejects names, duplicate fields, fragments and extra data. Keep these fixtures
offline. They exercise discovery only.

| Bytes | Meaning |
| --- | --- |
| `02 01 06` | Example flags. The Android stack manages these. |
| `07 FF` | Seven bytes follow the length byte. One is the type and six are manufacturer data. |
| `FF FF` or `58 00` | Company ID in [little-endian order](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/heads/main/framework/java/android/bluetooth/le/ScanRecord.java). |
| Four body bytes | Synthetic product, version and test target data. These values have no verified phone interpretation. |
| `04 09 4C 61 62` | Complete local name `Lab`. Kept only in the raw replay. |

Android’s [builder](https://developer.android.com/reference/android/bluetooth/le/AdvertiseData.Builder)
takes the numeric company ID separately from the four body bytes. The two matching controls
use `0x0058` once, and the Android builder keeps the phone name disabled. The general size check
reserves three bytes for flags and four for field framing and company ID. This leaves at most 24
body bytes in a manufacturer-only
[31-byte legacy advertisement](https://developer.android.com/reference/android/bluetooth/le/BluetoothLeAdvertiser).
An active scan can also request a separate response. A manufacturer field there can carry up to
27 bytes because the flags stay in the primary packet. The [Android size checks](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/refs/heads/main/framework/java/android/bluetooth/le/BluetoothLeAdvertiser.java)
apply independently. The TV trial used the primary packet. Scan response placement is a separate
Android size test. The observed six manufacturer bytes are sufficient to reach the parser checks.
The minimum and complete payload lengths remain unknown.

Run the host tests and build the optional check without a phone.

```sh
./gradlew :app:testDebugUnitTest --tests 'app.lumoremote.Proximity*' :app:assembleDebugAndroidTest
```

The [handset check](../app/src/androidTest/java/app/lumoremote/testing/ProximityCheck.kt) rejects
the unrelated company, builds both layouts for the other two controls in memory and queries the
[local adapter](https://developer.android.com/reference/android/bluetooth/BluetoothAdapter).
It never turns on Bluetooth, asks for permissions, scans, advertises, opens a GATT server or
contacts a TV. It accepts no packet input and prints no device information. Run it only on the
designated physical Android 17 phone after verifying its serial and installing matched debug
and test APKs with permission. Instrumentation can interrupt the running app.

```sh
adb -s SERIAL shell am instrument -w app.lumoremote.test/app.lumoremote.testing.ProximityCheck
```

`SYNTHETIC_OK` confirms Android accepted the example fields in memory. `AVAILABLE` means the
phone returned an advertiser. Other results distinguish a missing adapter, Bluetooth being off,
unsupported advertising, a temporarily unavailable advertiser and a denied query. Neither check
can tell whether a TV is listening.

## Evidence needed for a setup button

1. Confirm a non-sensitive advertisement layout, product selection, signal and timing rules
   against a known working example. Test wrong products, ordinary nearby devices and timeouts.
2. Confirm the GATT service and characteristic UUIDs, access rules and sequence with a consenting
   peer. Establish what tells the phone to stop and whether setup Wi-Fi or a PIN becomes available.
3. Keep a future attempt explicit, time-limited and in the foreground. Request only the required
   [Android Bluetooth permissions](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions).
   Stop on cancel, backgrounding, expiry or radio loss and offer the existing Wi-Fi path.
4. If the TV exposes setup Wi-Fi, let the user choose it through Android. Keep TV verification,
   certificate pinning, the on-screen PIN and home-network confirmation in
   [DeviceSetup](../app/src/main/java/app/lumoremote/DeviceSetup.kt). Never treat proximity as
   authentication or send passwords, PINs, saved identifiers or tokens in advertisements.
