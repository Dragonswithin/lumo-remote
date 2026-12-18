# Developing Lumo Remote

[Build and verify](../README.md#build-and-verify) · [SmartCast API](smartcast.md) · [Cast implementation](cast-reference.md) · [Privacy policy](../PRIVACY.md)

The Android app lives in one [Gradle module](../app/build.gradle.kts). Use the repository’s Gradle
wrapper with JDK 21 and Android SDK Platform 37.1. The minimum phone version is Android 17 (API 37).

## Where to look in the code

| Area | Start here |
| --- | --- |
| Screens and navigation | [MainActivity](../app/src/main/java/app/lumoremote/MainActivity.kt) hosts Jetpack Compose Material 3 screens. ViewModels validate input and schedule work. |
| Responsiveness | [RemoteWorkers](../app/src/main/java/app/lumoremote/RemoteWorkers.kt) keeps button presses and typing in order while setup, app launches, backups and downloads run separately. |
| Pairing and discovery | [DeviceSetup](../app/src/main/java/app/lumoremote/DeviceSetup.kt) handles pairing. [DeviceNetwork](../app/src/main/java/app/lumoremote/DeviceNetwork.kt) selects the local network. [SmartCastClient](../app/src/main/java/app/lumoremote/SmartCastClient.kt) checks the paired certificate during the TLS handshake. |
| Settings | [DeviceMenus](../app/src/main/java/app/lumoremote/DeviceMenus.kt) reads menu data. [SettingsPlacement](../app/src/main/java/app/lumoremote/SettingsPlacement.kt) maps it to screens while preserving the device paths used for reads and writes. |
| Saved data | [DeviceStore](../app/src/main/java/app/lumoremote/DeviceStore.kt) owns `remote.json` and pairing migration. [SettingsArchive](../app/src/main/java/app/lumoremote/SettingsArchive.kt) manages TV and soundbar copies. |
| Playback | [Jellyfin](../app/src/main/java/app/lumoremote/Jellyfin.kt) connects to the user’s server. [CastReceiver](../app/src/main/java/app/lumoremote/CastReceiver.kt) matches a Cast receiver to the paired TV. |

The [privacy policy](../PRIVACY.md) lists network destinations and local data. The build packages
that policy and the [license](../LICENSE) for offline reading. Keep credentials, addresses, raw
device reports and local configuration out of commits and public issues.

## Supporting another TV

- Add advice specific to a model in [TvSetupGuide](../app/src/main/java/app/lumoremote/TvSetupGuide.kt).
  Setup uses the TV’s reported model number first and the discovery model as a fallback.
  A friendly name or a guide chosen offline cannot enable a feature or identify a pairing.
- Use live controls from the selected device for feature availability.
  [TvHandsetFeatures](../app/src/main/java/app/lumoremote/TvHandsetFeatures.kt) supplies both
  the optional TV keys and their guide. Test a missing control, a locked control, a working one
  and a switch between devices or inputs. Keep status values readable when a switch is locked.
- Treat [proximity pairing](proximity-pairing.md) separately. The M60-D1 reported the same
  Bluetooth flag with and without its scanner running. A model number, a general Bluetooth flag
  or a successful scan cannot establish that Lumo can complete pairing.

## Verification

Start with the [host checks](../README.md#build-and-verify). They run the
[JVM tests](../app/src/test/java/app/lumoremote), Android lint and the release build.
They require no paired hardware.

- [Menu placement tests](../app/src/test/java/app/lumoremote/SettingsPlacementTest.kt) read the
  [TV](reference/tv.tsv) and [soundbar](reference/soundbar.tsv) inventories. The release APK excludes
  these files.
- [Picture backup tests](../app/src/test/java/app/lumoremote/PictureBackupsTest.kt) cover named modes.
  [Soundbar tests](../app/src/test/java/app/lumoremote/SoundbarBackupsTest.kt) cover the separate
  soundbar archive. [Group tests](../app/src/test/java/app/lumoremote/DeviceGroupsTest.kt) cover
  membership and selection.
- For device checks, use the designated physical Android 17 phone. Verify the target before running
  any device command. The legacy scripts under `tools/smoke` can erase app data. Never run them
  against a phone.
- The [read-only menu audit](smartcast.md#optional-read-only-audit) compares device permissions.
  The [picture comparison](picture-compatibility.md#repeat-the-comparison) has an optional active
  test that changes inputs and picture settings. Review its warnings first.
- The [Cast test notes](cast-reference.md#verification-and-limits) distinguish phone tests from
  results that still need confirmation on a physical receiver.

### Setup coverage

[Proximity pairing research](proximity-pairing.md) covers the original phone setup flow, the
TV’s Bluetooth role and the offline Android checks. Current pairing uses Wi-Fi or the home LAN.

| Check | Result |
| --- | --- |
| Ethernet discovery | Lumo found both a wired TV and a wired soundbar on the home network. |
| Wi-Fi setup after a reset | After exiting setup with the rear buttons, the TV showed a PIN and joined home Wi-Fi. |
| [Automated pairing tests](../app/src/test/java/app/lumoremote/PortParityTest.kt) | Lumo verified the device on the home network before saving the remote. |

The first two observations come from hardware checks. The last uses a simulated TV.
The earliest wizard screen that accepts a PIN request remains unverified. It may vary by model and firmware.

## Release builds

The release uses R8 and resource shrinking. With no signing variables set, `assembleRelease` produces
an unsigned APK. Distribution requires a dedicated keystore outside the repository.
Set all four variables in the private build environment.

- `REMOTE_RELEASE_STORE_FILE`
- `REMOTE_RELEASE_STORE_PASSWORD`
- `REMOTE_RELEASE_KEY_ALIAS`
- `REMOTE_RELEASE_KEY_PASSWORD`

The build rejects Android debug credentials. Keep keystores, signing passwords, APKs, build output
and `local.properties` out of Git. A local build does not create a public release.

## Roadmap

- Test website casting with more TV receivers and sites, including audio on physical receivers.
- Explore controlling the separate Lumo TV project’s browser and media player on older SmartCast TVs.

## Website

[`site/`](../site) contains the landing page, [privacy page](../site/privacy/index.html) and
[response headers](../site/_headers) for [lumoremote.app](https://lumoremote.app/).
Update the privacy page together with [PRIVACY.md](../PRIVACY.md) when the policy changes.

GitHub pushes leave the live site unchanged. The [deployment script](../tools/deploy-site.sh)
checks Cloudflare Pages credentials and lists files by default. With `--apply` it deploys the
committed site from `origin/main` and checks the published pages. See the
[project instructions](../AGENTS.md) for the publishing process.
