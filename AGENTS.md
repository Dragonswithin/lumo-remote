# Lumo Remote for Android: Agent Guidelines

These rules govern all work in this repository. The goal is a small, safe and
complete phone remote for Vizio SmartCast TVs and soundbars, built for public
release. It must be LAN-first, fast, free of telemetry, and clean, with no dead
or duplicated code.
When a rule conflicts with a convenient shortcut, the rule wins. If a rule
blocks the work, stop and ask Ken.

## 1. Architecture and ownership

The finished app is one Gradle module with no embedded Python. Each layer has
exactly one owner:

| Layer | Owner | Responsibility |
|---|---|---|
| Transport | `SmartCastClient`, `DeviceNetwork` | Pinned HTTPS, LAN network selection, discovery |
| Device domain | `DeviceSetup`, `Menus`, `PictureModes`, `Soundbar`, `VolumeControls`, `Shortcuts`, `Jellyfin`, `Catalog` | SmartCast behaviour, one concern per class |
| State | `DeviceStore` | The only reader and writer of `remote.json` |
| Presentation state | Kotlin ViewModels | Validates UI input, calls the domain and picks the worker queue |
| Shell | `MainActivity`, `MonitorService` | Hosting, permissions, lifecycle |
| UI | Jetpack Compose Material 3 screens | Presentation only; no device logic |

- Domain classes never touch `Activity`, Compose or UI threads.
- Persisted formats (`remote.json`, `app-catalog.json`, `app-icons/`) stay
  compatible with existing installs unless Ken approves a migration. Exactly one
  migration owner reads legacy data: `DeviceStore`.

## 2. Finishing the Kotlin port

The Kotlin port checklist is complete.

- [x] The operations from `phone_remote.dispatch`, plus `monitor`, `icon` and `close_setup`, have Kotlin owners.
  Native ViewModels call their Kotlin domains. The message-port router was retired with the final WebView screen.
- [x] The embedded Python sources and tests, `PhoneRemote.kt`, bytecode caches and Chaquopy build integration are removed.
- [x] The `TvRemote` prototype is removed. `DeviceStore` owns legacy pairing migration.
- [x] `README.md` describes the Kotlin design and verified build commands.
- [x] The Kotlin baseline and each review change pass the section 8 build checks.

Port behaviour exactly, including the error messages the UI shows. Note any
behaviour change in the change summary.

## 2a. Post-port refactor

- [x] Locked device behaviour with JVM tests and a read-only emulator test of TV pairing,
  private setup defaults, soundbar setup, individual keys, group commands and settings.
- [x] Moved setup, catalog, shortcuts, menus, picture settings, inputs and playback to typed
  models. Device and storage adapters handle the SmartCast and saved JSON formats.
- [x] Rebuilt all screens with Jetpack Compose Material 3 and ViewModels. Removed the WebView,
  bundled web UI, message-port router and WebView-specific security rules.
- [x] Checked Kotlin headers, runtime dependencies, packaged permissions and network destinations,
  then ran the section 8 checks and exercised the minified app with simulated LAN devices.

No behaviour changes during the refactor unless Ken approves them.

## 3. Clean code: no dead code, no duplication

- No unused classes, functions, parameters, resources, permissions, assets or
  JS functions. Delete code when its last caller goes; do not comment it out.
- Keep one owner per concern. Use `InputStream.limited` for bounded reads, `PrivateFile` for
  atomic writes, and `DeviceStore` for legacy pairing migration.
- Prefer named data classes over loose `JSONObject` maps inside the domain.
  Convert to JSON only at the storage and device wire boundaries.
- Formatting: official Kotlin style (`kotlin.code.style=official`), spaces
  after commas, lines of at most 120 characters, and one top-level concern per
  file. Files should stay under 500 lines; above 800, decide whether to split.
- Every Kotlin file starts with a KDoc header. It states what the file owns,
  its threading and blocking rules, what it persists, and how it fails.
  Keep headers accurate whenever the code changes.

## 4. Performance

- Nothing blocks the main thread: no network, disk, `Thread.sleep`, or
  waiting on locks or latches. Debug builds enable `StrictMode` with
  `penaltyLog` for disk and network on the main thread.
- Key presses use a dedicated queue. Discovery, catalog downloads, icon
  fetches, and any confirmation wait (app launch settling, picture-mode
  settling) must never delay a key press.
- Every network call has a bounded timeout and a bounded reply size. Reuse one
  pinned client per device so TLS connections stay pooled.
- Polling runs only while the app is visible or the user enabled background
  controls. It stops on `onStop` and when the service stops.
- Release builds use R8 (`isMinifyEnabled = true`, `isShrinkResources = true`).
  Check APK size at each release. It should be a few MB once Python is gone.

## 5. Security

- **Device trust:** keep certificate pinning in the TLS handshake. The
  first-contact (unpinned) connection is allowed only during pairing and
  soundbar setup. Never weaken `PinningTrustManager` or accept a changed
  certificate without the user removing and re-adding the device.
- **Secrets:** TV auth tokens and the Jellyfin API key stay in app-private
  storage. Never log, display, export or send them anywhere except their own
  device or server. Keep `allowBackup="false"` and the data-extraction
  exclusions.
- **Cleartext HTTP:** limit it to explicitly chosen local integrations on the
  private LAN. Only use destinations allowed in section 6. Require RFC 1918
  IPv4, IPv6 ULA or link-local, or a `.local` name that resolves to one.
  Enforce the address check after DNS resolution and on every redirect.
  Explain what crosses the LAN unencrypted before use. The Jellyfin setup
  screen warns that its key travels unencrypted over HTTP. SmartCast device
  control, the catalog, artwork and custom-shortcut icons stay HTTPS-only.
- **TV page browser:** `TvPageDisplay` hosts the app's only WebView, for a page the user casts.
  It loads HTTPS only, keeps documents on the saved site and stays muted on the handset.
  Accept only fixed-size audio frames from the saved HTTPS origin's main frame and, for
  public video playing on Spelunkr, the main player's position, playing state, mute and
  volume for sync. Decode only the same public response the phone is already loading.
  Never look up another source, make a second media request for audio or ask the receiver
  to load content. No commands, replies, JavaScript interfaces, file or content access,
  third-party cookies or downloads. Never pass the page pairing data, tokens or keys.
- **Input validation:** the ViewModel validates every field from the UI (types,
  lengths, allowed values, IPv4 on the LAN) before any domain call. Domain code
  re-checks device-advertised limits.
- **Downloads:** catalog and icon fetches are size-capped, redirect-capped,
  and limited to allowlisted hosts where the source is known.
- **Components:** only the launcher activity is exported. Every `PendingIntent`
  is `FLAG_IMMUTABLE`. No dynamic code loading, no reflection-based plugins.
- **Permissions:** request only what a shipped feature uses, and justify each
  in a manifest comment. Remove any permission whose feature is removed.

## 6. Privacy: no reporting of any kind

- No analytics, crash reporting, ads, attribution, Firebase or Google Play
  services, and no remote config or feature flags. No SDK that phones home.
- The only allowed network destinations are:
  - paired TVs and soundbars on the LAN
  - `scfs.vizio.com` for the app catalog
  - `image-api-prod.smartcasttv.com` for catalog icons
  - the optional TV helper guide on GitHub, opened in an external handler only when tapped
  - `https://policies.google.com/privacy` in the phone browser only when the user taps the policy link
  - the Jellyfin server the user configured
  - sites the user added as custom shortcuts (icon fetch, opening the link on
    request, and the page with its HTTPS resources when the user casts it)

  Adding any other destination requires Ken's approval and a README update.
- Release logging contains no identifiers, addresses, tokens, serials or
  URLs. Use short, fixed messages.

## 7. Dependencies and build

- Approved runtime dependencies include the Kotlin standard library, AndroidX
  WebKit for per-page muting and the Cast audio channel, and the AndroidX
  Compose stack (Compose BOM, Material 3, `activity-compose`,
  `lifecycle-viewmodel-compose`). Version them through the Compose BOM and a
  version catalog. Test-only dependencies (JUnit, `org.json:json` for JVM
  tests, Compose UI test) are allowed. Ask Ken before adding anything else,
  including coroutines, navigation, DI, networking or image libraries.
- Before adding any dependency, check that it pulls in no analytics, Play
  services or Firebase artifacts (`./gradlew :app:dependencies`).
- Pin the Gradle wrapper with `distributionSha256Sum`. Avoid unrelated
  version upgrades.
- Enable `allWarningsAsErrors` for Kotlin, and set Android Lint to
  `warningsAsErrors` with `abortOnError`. Suppress a lint check only with an
  inline justification.
- Never commit `local.properties`, signing keys, APKs or build output.

## 7a. Public release

- **No personal data in source or defaults.** No Ken-specific URLs, servers,
  device models, IPs, names or keys in code, defaults, comments, tests or the
  README. Ship no author-specific default shortcuts. New installs start
  with no custom shortcuts, or only generic catalog apps. Rewrite comments that
  cite "Ken confirmed" or the M60-D1 as neutral notes about tested firmware.
- **Jellyfin is optional and set up by the user.** No server address or API
  key is ever bundled. The setup screen asks for the user's own server URL and
  API key, and includes step-by-step instructions: in Jellyfin's Dashboard,
  open API Keys, create a key named for this app, then paste it here. It also
  explains what the key allows, and offers a test-connection button and a
  disconnect button. Any feature that needs files hosted on the user's
  Jellyfin server (such as `lumo-remote.html`) must be redesigned or
  documented as an optional advanced step before release.
- **Launcher shortcuts and features are generic.** No assumptions about which
  input is a PC or which apps the user has.
- **Naming:** the app is **Lumo Remote**. Use that name in the launcher label,
  the in-app title, the name the TV shows during pairing, the notification and
  the docs. Use "Vizio" only as a compatibility note, never as part of the
  brand. The store title is "Lumo Remote for SmartCast", and the
  tagline is "Full control. No ads, no trackers, open source." Use no Vizio
  logos and no name derived from "Vizio".
- **App ID:** `applicationId`, `namespace` and the Kotlin package are all
  `app.lumoremote`. That ID is permanent after the first store release. Change
  it only with Ken's approval. No personal brand or domain belongs in an ID,
  package, log tag or file name.
- **Signing:** release builds use a dedicated release key kept outside the
  repository. They never use the local debug key.
- **Required documents:** an open-source license and a privacy policy stating
  that the app collects nothing, plus the network destinations from section 6.
  `PRIVACY.md` is the source of truth. It is published at
  <https://lumoremote.app/privacy/> (see section 10).

## 8. Testing and verification

- Use only the project owner's physical Android 17 phone for Android device testing.
  Never use an emulator or Android Virtual Device for any project test, including
  manual checks, instrumentation and smoke tests. Verify the target before running
  a device command. If the phone is unavailable, leave the device check pending.
  Never run disposable-device setup, reset or data-clearing scripts on the phone.
- Android 17 (API 37) is the minimum for builds, device tests and published compatibility information.
- Every pure-logic function in the domain has a JVM unit test under
  `app/src/test`, including catalog parsing, setting validation, device
  matching and removal, shortcut validation, app identification, and volume
  targets.
- Port each Python test case before deleting its Python test.
- Canonical check, run before reporting any change as done:

  ```sh
  ./gradlew testDebugUnitTest lintDebug assembleRelease
  git diff --check
  ```

- Report exactly what ran and what passed. Distinguish host checks from verification
  on the physical phone. Identify any separately authorized live TV checks.

## 9. Working rules

- Work on `main` in small, buildable steps. Commit only when Ken asks.
- `origin` is the public GitHub repository `Dragonswithin/lumo-remote`. Everything
  pushed is public and permanent. Push only when Ken asks, and never rewrite
  pushed history. Commits use the GitHub no-reply author address set in this
  repository's git config.
- Deploy the website only when Ken asks. Follow section 10.
- Keep changes in scope, and preserve unrelated work in the tree.
- Never deploy, install to a device, or change a real TV's settings unless Ken
  asks for that specific action.

## 10. Website and publishing

`site/` is the static source of <https://lumoremote.app>, served by the Cloudflare
Pages project `lumo-remote`. It holds `index.html` (the landing page),
`privacy/index.html` (the public privacy policy), `style.css` and `_headers`
(the CSP and security headers). `www.lumoremote.app`, `lumoremote.com` and
`www.lumoremote.com` redirect to it through Cloudflare redirect rules. The
Pages project is not connected to GitHub: a push alone never changes the
live site.

**Content rules**
- `PRIVACY.md` is the source of truth for the privacy policy. Change
  `site/privacy/index.html` in the same commit, and update its "Last updated"
  date.
- No scripts, fonts, images or third-party resources. The CSP in `_headers`
  blocks them anyway.
- The site must match the app's real status. Until Ken publishes a build, it
  says "in development" and offers no download or store link.
- It must not imply that Vizio made or endorses the app (section 7a).

**Deploying, only when Ken asks:**
1. Commit the `site/` change and push it to `origin/main`, with Ken's approval
   for the push (section 9). The script deploys only commits that are already
   on `origin/main`, never the working tree.
2. Run `tools/deploy-site.sh`. This is a read-only dry run: it checks the
   token and the Pages project, then lists the files it would deploy.
3. Run `tools/deploy-site.sh --apply`. It deploys with a pinned `wrangler`
   from a temporary folder, then fetches `https://lumoremote.app/` and
   `/privacy/` and compares them with the committed files. Expect two
   `verified:` lines. A `MISMATCH` usually means Cloudflare is still
   updating: re-run the dry run, wait a minute and check the URL. Report a
   mismatch that persists instead of retrying in a loop.
4. Report the commit deployed and the verified URLs.

**Requirements:** `git`, `curl`, `python3`, Node.js with `npx`, and `sudo`.
The Cloudflare token is in `/root/.cloudflare-lumoremote.ini` (root only).
The script reads it with sudo and never prints it. Another machine can set
`CLOUDFLARE_API_TOKEN` (and optionally `CLOUDFLARE_ACCOUNT_ID`) or
`LUMO_CF_TOKEN_FILE` instead. The token covers only the two lumoremote zones
plus Cloudflare Pages: Edit on the account. It cannot manage Workers.

**Never:**
- Run `wrangler` inside the repo. A failed run writes `wrangler.jsonc`, a
  `.gitignore` block and `.wrangler/` into the current folder.
- Run `wrangler pages project create`. Wrangler 4 sends it to Workers, which
  the token cannot do, so it fails with 403. The project already exists. If a
  new one is ever needed, create it through the Pages REST API, with Ken's
  approval.
- Change DNS, redirect rules or zone settings unless Ken asks.
  `AIControl/docs/setup/network.md` records the live Cloudflare setup, and
  any change to it is recorded there as well.
