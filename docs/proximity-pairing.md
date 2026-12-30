# Proximity pairing research

[Development](development.md) · [Current setup instructions](setup.md#set-up-a-tv-without-a-remote)

This page records why Lumo Remote does not pair with stock SmartCast TVs over Bluetooth.
Early SmartCast displays let an owner start setup by holding a phone near the TV before it
joined the home network. **The VIZIO M60-D1 disables that Bluetooth Low Energy (BLE) proximity
service on stock firmware 11.0.120.1-1.** Lumo Remote pairs over the local network with the
PIN on the TV.

## Decision

Lumo Remote does not support Bluetooth pairing with stock SmartCast firmware. The development
build’s stock Bluetooth setup test and its offline fixtures were removed after the trials below.

On TVs running the separate Lumo TV firmware, [Control without Wi-Fi](setup.md#control-without-wi-fi-on-lumo-tv)
uses an existing pairing. The phone gets the Bluetooth address and channel number directly from
the paired TV over the home network. It connects to that address without scanning or advertising,
then checks the same certificate it saved at pairing. First-time Bluetooth pairing with Lumo TV
is [in development](development.md#scan-code). There a code and a question on the TV take the place of the PIN.

## How setup changed

| Display or app | What the owner did |
| --- | --- |
| Early [M60-D1](https://cdn.vizio.com/documents/m60d1/um-m60d1.pdf#page=14) and [P-Series](https://cdn.vizio.com/documents/p50c1/um-p50c1.pdf#page=14), pp. 14–15 | Turn on the TV with its rear power button. Start setup and choose a language on the tablet. Hold it near the lower-right logo. Choose home Wi-Fi on the tablet afterward. |
| Early [E-Series](https://cdn.vizio.com/manuals/kb/exxdxmanual2.pdf#page=10), pp. 10–11 | Use the same sequence with a phone or tablet. The [quick start guide](https://cdn.vizio.com/misc/QuickStartGuides/kb/ExxuD0qsg.pdf#page=16) calls for at least five seconds near the logo and offers Wi-Fi selection if Bluetooth is unavailable. |
| Later [E-Series](https://cdn.vizio.com/documents/e65e0/um-e65e0.pdf#page=10), [M-Series](https://cdn.vizio.com/documents/m55e0/um-m55e0.pdf#page=10) and [P-Series](https://cdn.vizio.com/manuals/kb/pxxe1manual.pdf#page=10), p. 10 | Android users matched the setup Wi-Fi name on the screen with a display in the app. These guides give iOS users the instruction to hold the phone near the logo. |
| [VIZIO Mobile today](https://www.vizio.com/en/vizio-mobile-app) | Join the same Wi-Fi network, select the TV and enter its four-digit PIN. The current app no longer offers Bluetooth setup. |

The guides leave open which messages travel over Bluetooth and whether the older workflow used
a PIN. Without the original app there is no working phone to compare against.

## What the TV does

The separate Lumo TV project studied the M60-D1 firmware offline and on a configured TV.

- **Stock startup.** The proximity service is disabled and the TV does not scan.
- **Service restored.** The TV registers as a GATT client and runs active LE scans, also on
  the screen that offers SmartCast Mobile setup. The direction is **phone advertises → TV
  scans**, and the TV opens any connection.
- **Offline guest.** With a connectable advertisement carrying VIZIO’s company identifier
  (`0x0058`), the limited-discovery flag, an empty scan response and a strong simulated signal,
  the original client connected and then ended the link with a nine-byte write. No PIN or
  Wi-Fi handoff was observed.

## Physical trials

All trials used an Android 17 phone beside the lower-right logo of a configured M60-D1.

| Trial | Result |
| --- | --- |
| One-way marker from the phone to a temporary TV listener | The TV received the signal. |
| Original proximity service, phone advertising at −15 dBm and +1 dBm | No connection. |
| Service started at boot, +1 dBm, on HDMI-1 and on the SmartCast Mobile screen | No connection in any of four runs. |

Android’s advertising record confirmed that the phone sent the planned legacy, connectable
advertisement at a 100 ms interval with one manufacturer field and an empty scan response.
The TV never opened a link, so no GATT exchange, PIN request or Wi-Fi handoff was reached. The
reason the stock client declined is unknown. Possible causes include its signal threshold,
the manufacturer bytes and the discovery flag.

## Requirements for any future Bluetooth setup

1. Keep an attempt explicit, time-limited and in the foreground. Request only the required
   [Android Bluetooth permissions](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions).
   Stop on cancel, backgrounding, expiry or radio loss and offer the existing Wi-Fi path.
2. Keep TV verification, certificate pinning, the on-screen PIN and home-network confirmation in
   [DeviceSetup](../app/src/main/java/app/lumoremote/DeviceSetup.kt). Never treat proximity as
   authentication or send passwords, PINs, saved identifiers or tokens in advertisements.
