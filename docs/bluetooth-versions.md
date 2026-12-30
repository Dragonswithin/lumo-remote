# Why Bluetooth control starts at Android 14

A paired TV gives the remote a random LE address. Android must pass its type through
GATT before the app can open an L2CAP channel on that link. Version 1.8 uses Wi-Fi on
Android 13 and earlier, even if a newer Bluetooth module or a remembered device might
make a particular phone work. It does not request Bluetooth access there.

## What the virtual controller received

The [offline checks](../tools/smoke/bluetooth_hci.md) used one x86_64 emulator at a time,
without a window, host audio or external network. For each radio check the controller
received an LE Add Device To Filter Accept List command (0x2011) for the synthetic TV.
LE Extended Create Connection (0x2043) used that list. Type 1 means random and 0 means public.

| Android | Image and repository revision | Requested | Controller | Link and Back |
| --- | --- | --- | --- | --- |
| 10 | API 29 plain r8 | None | — | Wi-Fi only |
| 13 before the version check | API 33 plain r2 | 1 | 0 | No link |
| 14 | API 34 plain r4 | 1 | 1 | Yes |
| 16 | API 36 plain r2 | 1 | 1 | Yes |
| 17 | API 37.0 Google APIs 16 KB r7 | 1 | 1 | Yes |

For API 34, the repository, archive and installed package metadata identify revision 4.
The archive's older `source.properties` says 2. We verified archive lengths and SHA-1
checksums against Google's system image list for API 29, 33, 34 and 36. API 37 came
from the existing SDK. These tests did not use Android 15, a physical phone or a real TV.

* Android 10 repeated the check after the version change. Settings showed the Android
  14 requirement with no switch. The remote delivered one touchpad click and release
  and opened a Player library folder over Wi-Fi.
* The first Android 13 run lacked the switch because the fixture returned a boolean
  instead of the offer. Correcting the fixture restored the switch on the same APK.
  Two SwiftShader processes crashed. Denial and grant ran separately, using Lavapipe
  for the latter. Wi-Fi worked after denial, permanent denial, grant, switching Bluetooth
  off and on, a background kill and reopening, and revocation in Android settings.
  Two attempts to switch to LE timed out. The fresh grant trace contained five requests
  using public type 0 for the same random peer. There was no live LE link to revoke.
  The Android 13 run limit was reached before the minimum version changed.
* Android 16 passed all those cases. A second tap after denial went to app settings.
  Opening Android settings backgrounds the app, so a separate revocation through the
  package manager while connected tested loss of an active link. The virtual TV counted
  14 Wi-Fi Back commands and one Bluetooth Back, each once.
* Android 17 used the local network grant, opted in, survived the radio and process
  changes and delivered five Wi-Fi Back commands and one Bluetooth Back.

## Android source comparison

In both Android 13 tags, `BluetoothAdapter.getRemoteLeDevice` sets the type on the
device. `BluetoothDevice.connectGatt` passes the device to `BluetoothGatt`. In
`BluetoothGatt.java`, `onClientRegistered` at line 219 passes `mDevice.getAddress()`
to `clientConnect` without the type. Changing auto-connect changes the direct flag only.
`GattService.clientConnect` and the JNI bridge have no address type parameter there.
In `btif_gatt_client.cc`, `btif_gattc_open_impl` starts at public on line 311 and
checks for stored data. A fresh remote has no reliable way to supply the random type.

The first Android 14 release, `android-14.0.0_r1`, passes `mDevice.getAddressType()`
at line 260. `GattService.clientConnect`, `GattNativeInterface.gattClientConnect` and
`gattClientConnectNative` in the JNI bridge carry it through. The native open explicitly
registers a random peer and passes its type to `BTA_GATTC_Open`. This identifies the
release boundary in the inspected sources. It does not date individual vendor backports.

### Source files and SHA-256

Each link identifies a tag and a path in `platform/packages/modules/Bluetooth`.
The hashes cover decoded source bytes. The source copies were discarded.

#### android-13.0.0_r1

| Source path | SHA-256 |
| --- | --- |
| [framework/java/android/bluetooth/BluetoothAdapter.java](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-13.0.0_r1/framework/java/android/bluetooth/BluetoothAdapter.java) | `585ec6141f34458bb09681c7c08167b6a7af527e7f1f1b4250ba93d1d8e3570b` |
| [framework/java/android/bluetooth/BluetoothDevice.java](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-13.0.0_r1/framework/java/android/bluetooth/BluetoothDevice.java) | `d51e395242fccb2b1566572bf4bb7fb16f450164db7c60cf3ca3a3d223276511` |
| [framework/java/android/bluetooth/BluetoothGatt.java](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-13.0.0_r1/framework/java/android/bluetooth/BluetoothGatt.java) | `279ce9b23d99e3a8034013877ba0a57027c4b343fe6216d400cfd737c76ae475` |
| [android/app/src/com/android/bluetooth/gatt/GattService.java](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-13.0.0_r1/android/app/src/com/android/bluetooth/gatt/GattService.java) | `bc447efa59785755c6d4f4da7de8b3ac26f4c82a0af555a47a66c5297e269d97` |
| [android/app/jni/com_android_bluetooth_gatt.cpp](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-13.0.0_r1/android/app/jni/com_android_bluetooth_gatt.cpp) | `a450514d03e10d90ccdc8b32702048bfd0a0b556a9e8fe4e492183afe3214369` |
| [system/btif/src/btif_gatt_client.cc](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-13.0.0_r1/system/btif/src/btif_gatt_client.cc) | `fa8aa92ebc5d541cc08545cff1d18f6cd65f6c298b06089cf897187eafce5643` |

#### android-13.0.0_r84

| Source path | SHA-256 |
| --- | --- |
| [framework/java/android/bluetooth/BluetoothAdapter.java](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-13.0.0_r84/framework/java/android/bluetooth/BluetoothAdapter.java) | `d9ab3230c4f76fa1e242eff33bd9f293a0c6b582d34e0d23c05405dda72d9654` |
| [framework/java/android/bluetooth/BluetoothDevice.java](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-13.0.0_r84/framework/java/android/bluetooth/BluetoothDevice.java) | `66b3a6b4c9d70a4e30ef834f3eb19ffd31cfcf6d6132f27599b20fbad36c953b` |
| [framework/java/android/bluetooth/BluetoothGatt.java](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-13.0.0_r84/framework/java/android/bluetooth/BluetoothGatt.java) | `279ce9b23d99e3a8034013877ba0a57027c4b343fe6216d400cfd737c76ae475` |
| [android/app/src/com/android/bluetooth/gatt/GattService.java](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-13.0.0_r84/android/app/src/com/android/bluetooth/gatt/GattService.java) | `fb1a28c3ba1255b528bc45df71211b007bfbc140e203abc365ab7a6e664acae3` |
| [android/app/jni/com_android_bluetooth_gatt.cpp](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-13.0.0_r84/android/app/jni/com_android_bluetooth_gatt.cpp) | `8e4efeca0ec19f191214ab995385a0e8f24016016d8534c65c43d3b1b2c1507a` |
| [system/btif/src/btif_gatt_client.cc](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-13.0.0_r84/system/btif/src/btif_gatt_client.cc) | `f3a6eba22dadf9a087528c0922a0767cf89bd440818de6adbedc180d7df2ca24` |

#### android-14.0.0_r1

| Source path | SHA-256 |
| --- | --- |
| [framework/java/android/bluetooth/BluetoothAdapter.java](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-14.0.0_r1/framework/java/android/bluetooth/BluetoothAdapter.java) | `1426cdd2ad7a327e2ef636a11605032d78b81df29af9af67213795736088bc60` |
| [framework/java/android/bluetooth/BluetoothDevice.java](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-14.0.0_r1/framework/java/android/bluetooth/BluetoothDevice.java) | `58a00cd2850af4a78ddc6f9809ca4570664210664b0d204b008c834047f58af2` |
| [framework/java/android/bluetooth/BluetoothGatt.java](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-14.0.0_r1/framework/java/android/bluetooth/BluetoothGatt.java) | `97e93847f27c2bb51c1f887ac34a8e640a06fded21663f7ec4ed6a058843d458` |
| [android/app/src/com/android/bluetooth/gatt/GattService.java](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-14.0.0_r1/android/app/src/com/android/bluetooth/gatt/GattService.java) | `fb39b889632219a18e4ce6411aa0ccb2a377c783b701b36c4402ddd1b92a3307` |
| [android/app/jni/com_android_bluetooth_gatt.cpp](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-14.0.0_r1/android/app/jni/com_android_bluetooth_gatt.cpp) | `24c852e292bdf4bc1578ef6ac5dcb481e9c88e8b5554155e1b73e93eae3516f9` |
| [system/btif/src/btif_gatt_client.cc](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-14.0.0_r1/system/btif/src/btif_gatt_client.cc) | `4bf6ac36447fa40fb7b73f888e0fce45f1b347805ce20d8dfb48fe5312fa1c4b` |
| [android/app/src/com/android/bluetooth/gatt/GattNativeInterface.java](https://android.googlesource.com/platform/packages/modules/Bluetooth/+/android-14.0.0_r1/android/app/src/com/android/bluetooth/gatt/GattNativeInterface.java) | `680544d124696462011549f10e23a5f695c28222d57761d335d53a87253d51f0` |
