# Lumo Remote on Google Play

[Development guide](development.md) · [Privacy policy](../PRIVACY.md) · [Tester instructions](https://lumotv.org/remote/test/)

Lumo TV Labs publishes `app.lumoremote`. Use the same source revision for the GitHub APK and
the Play bundle. Check the [signing fingerprint](../README.md#build-and-verify) against the
Play app signing certificate. The upload certificate has a different purpose.

## Data safety review for 1.12.0

Google’s [Data safety definitions](https://support.google.com/googleplay/android-developer/answer/10787469?hl=en)
cover data leaving the phone, including data the developer never receives. Collection and sharing
have different exceptions. Use the following assessment when reviewing all active releases for this
package, including closed tests. Recheck it when any destination, default or SDK changes.

| Play question | Assessment and reason |
| --- | --- |
| Does data leave the phone? | Yes. Samsung Wake-on-LAN sends the TV’s MAC address on the home network. Include **Device or other IDs**. |
| Why? | **App functionality**. The address selects the sleeping TV. No advertising, profiling or analytics. |
| Required? | **Optional**. Network wake starts off for each TV in 1.12.0. Pairing, ordinary buttons and turning a TV off work without it. |
| Ephemeral? | **No**. Lumo keeps the address with the pairing. Other devices on the network can see the broadcast. |
| Shared with third parties? | **No** for this use. No separate organization receives the address from Lumo as a business service. The user explicitly permits a local broadcast to wake their own TV. The notice names the data, purpose and audience before consent. |
| Is all collected data encrypted in transit? | **No**. The local wake packet is readable. TV commands and approval tokens use encrypted channels. Keystore protects stored data. |
| Accounts and deletion | Lumo has no account creation or account sign-in. The [deletion instructions](https://lumotv.org/remote/privacy/#delete) cover support requests, paired devices, local data and exported files. The 90-day support deadline starts when an issue closes. Do not claim all data expires within 90 days. |

### What to check before submitting

- Check which versions Play still offers to testers. In 1.11.0, Samsung wake was optional
  because people could leave power-on features unused. That version could send the same
  broadcast without a separate switch. Keep the MAC address disclosure while either version
  is available. The [policy](../PRIVACY.md#data-stored-on-your-phone) explains both behaviors.
- [Power options](../app/src/main/java/app/lumoremote/PowerScreen.kt) explain network visibility before
  **Allow network wake** or **Save and allow wake**. The [permission check](../app/src/main/java/app/lumoremote/PowerChoices.kt)
  covers individual, linked, group and automatic commands. The [sender](../app/src/main/java/app/lumoremote/SamsungClient.kt)
  broadcasts on the local network. Never promise all transfers are encrypted.
- A SmartCast PIN request sends the app name and a random installation ID over a direct encrypted
  connection to the selected TV. Lumo checks the saved certificate on subsequent connections.
  Each approval token goes only to the issuing TV. The selected Jellyfin API server receives
  its own key over HTTPS. Lumo TV Labs has no relay, access to those connections or recovery key.
- Catalog and artwork requests are optional. Providers can see the connection address and the
  resource requested. Lumo does not infer location from an IP address. Review any changes to the
  built-in catalog, custom websites or web content controlled by the developer.
- Diagnostics are off by default. Feedback opens a draft in the chosen email app or copies text
  to the clipboard. The user reviews and sends it separately. Keep addresses, private links,
  credentials, serial numbers and backup files out of reports. Delete support email and its
  sender information within 90 days after the issue closes. Honor earlier requests under the
  [support retention and deletion policy](../PRIVACY.md#delete-your-data).
- A settings export goes only to the location selected in Android’s file picker. Optional app
  casting shares the approved picture with the selected TV. Sound can include media and game
  audio from other apps in the same profile. The phone offers picture only.
- [Play beta data](https://support.google.com/googleplay/answer/7003180?hl=en) and Google Group
  membership are separate from Lumo’s code. Explain both before enrollment. Google Play can
  add an [installer check](https://support.google.com/googleplay/android-developer/answer/10183279?hl=en)
  that needs a connection after prolonged offline use. The direct GitHub APK omits this check.
- Review the merged release manifest, dependencies and both artifacts. Confirm the live website,
  offline policy and store listing agree. The [User Data policy](https://support.google.com/googleplay/android-developer/answer/10144311?hl=en)
  also covers retention and deletion. Treat Google’s Console preview and processing status as
  separate checks from approval or availability to testers.

## Local network permission

Google’s [published policy preview](https://support.google.com/googleplay/android-developer/answer/16909972?hl=en)
lists August 25, 2027 for the declaration covering apps targeting Android 17 (API 37) or later
that request `ACCESS_LOCAL_NETWORK`. Check **Policy and programs → App content** for the form.

Lumo’s core function is to pair and control TVs and soundbars directly on a home network. It uses
[Android service discovery](../app/src/main/java/app/lumoremote/NsdSearch.kt) when a device
advertises a compatible service. A service picker alone cannot reach a device that requires
manual address entry, a TV on its own setup Wi-Fi, or a sleeping TV that needs a local broadcast.
Owners also use linked power and group volume across several paired devices and reconnect after
address changes. Lumo checks the device identity before accepting a new address.

For evidence, demonstrate setup, permission denial and recovery, manual pairing, the connected
handset and the optional Samsung wake disclosure on isolated fixtures. Use synthetic data.
The [emulator checks](development.md#verification) exercise these flows without a real TV.
