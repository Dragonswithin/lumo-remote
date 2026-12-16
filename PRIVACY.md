# Privacy policy for Lumo Remote

Last updated December 16, 2026 UTC

The developer collects no personal information through this app. The app contains no analytics, ads, crash reporting, or tracking SDK. You can use the remote without an account.

## Data stored on your phone

Pairing sends commands directly between your phone and the device you choose on your local network. Your phone stores paired-device addresses, serial numbers, certificate fingerprints, TV authorization tokens, preferences, and cached app listings and artwork in app-private storage. Lumo uses the serial number and certificate to recognize a TV or soundbar when its local address changes. Android backup is disabled for this data. Remove a device in Paired devices to delete its saved pairing. Clearing app storage deletes all local data. The TV may retain its own authorized-device entry, which you can remove in its settings.

Group names, membership and the last selected group stay on this phone. Removing a pairing removes it from all groups.

If a TV reports that its SmartCast terms are pending, Lumo remembers this with the pairing so it can disable TV app launches. It clears the reminder when the TV confirms acceptance. You review and accept the SmartCast terms on the TV. Lumo saves each TV’s app switch, Home choice, pin order and button names on your phone.

Google’s privacy opt-in is separate from the SmartCast terms. Cast Settings reads it from the selected TV. Lumo sends your opt-in only to that TV and only after you review the policy and explicitly confirm. This may allow the TV to share data with Google. Lumo cannot undo the choice. Lumo keeps the review in memory and excludes both choices from settings backups and restores.

TV and soundbar settings backups stay on this phone. They include the model, a hashed device identifier, the time, the active TV input when available and supported settings such as picture adjustments, soundbar tuning, custom input names and privacy choices. They exclude credentials, PINs and pairing tokens. Lumo saves copies automatically while you use the remote and can save a copy before reset or restore. Copies survive removal of a pairing. From the selected remote, open Settings and choose TV settings backups or Soundbar settings backups. You can turn automatic copies off for that device and delete saved copies. Only after you confirm a restore does Lumo send the selected settings to the paired TV or soundbar you choose. The destination can be another device of the same type and model.

Auto dim uses the phone’s light sensor while you use Lumo. The app saves your on or off preference and the dark-room brightness you choose. It never stores or sends light readings or changes your phone’s system brightness setting. You can turn Auto dim off in Settings → App settings.

## Network destinations

The app contacts the following destinations for the features you use.

- **Local network** — discovery advertises a service query and listens for compatible TVs and soundbars. Pairing and controls communicate with the device you select. A Wi-Fi password entered during TV or soundbar setup is sent only to the selected device and is never saved by the app.
- **scfs.vizio.com** — after you pair a TV, the app downloads the U.S. app catalog and periodically checks for updates. You can also request an update.
- **image-api-prod.smartcasttv.com** — the app downloads and caches catalog artwork as you view it.
- **Jellyfin servers you add** — each shortcut stores its API address and key in app-private storage. The phone uses that connection to test access, read active sessions and control playback. The TV receives the separate player URL you entered. HTTPS encrypts the connection. If you choose HTTP on a trusted LAN, your API key travels unencrypted. HTTP is limited to private IPv4 (RFC 1918), IPv6 unique-local or link-local addresses, and .local names resolving only to those addresses. The app checks each connection and refuses redirects. Removing a server shortcut deletes its saved connection from the phone. You can revoke the key in the server dashboard.
- **GitHub** — tapping the optional TV helper guide opens a fixed documentation link in your browser or GitHub app. The link contains no Jellyfin settings or credentials.
- **policies.google.com** — tapping Review Google’s Privacy Policy opens https://policies.google.com/privacy in your phone browser. Lumo adds no device information or credentials to the link. Opening the page leaves your TV settings unchanged.
- **Sites you save as custom shortcuts** — the phone can request the page and its icon from the saved site. Opening a shortcut loads the address in your browser or on your TV, according to your selection. In TV mode via Cast, Lumo loads the page over HTTPS on your phone. That page can load resources from other HTTPS sites. Its cookies, sign-ins and site storage stay in app-private storage until you clear the app’s storage. Lumo gives the page no pairing data, keys or file access.
- **Google Cast on your TV** — Lumo matches the Cast ID and local address of the paired TV and sends it an encrypted live picture of the selected page. Anyone watching the TV can see the page and what you enter. Direct casting excludes other apps and notifications. Only **Send sound to TV** requests Android’s recording and sharing permissions. With your approval, Lumo sends its own playback audio over the encrypted stream. It never records the microphone. You can stop sharing sound in the page controls or notification. Video and audio are buffered briefly in memory and never saved. Closing the page, leaving Lumo or switching TVs ends the stream. If you choose Android’s display picker instead, Android controls which display receives the session and when sharing ends.

Those destinations receive ordinary network information, including the connecting IP address. Their operators have their own privacy practices. Pairing tokens are sent only to the pinned TV that issued them. Each Jellyfin API key is sent only to its configured API server.

## TV privacy settings

On first pairing, the app asks a compatible TV to disable Viewing Data and Ad Replacement and enable Limit Ad Tracking. The setup summary shows whether the TV confirmed each setting. You can review and change these choices in Settings → TV privacy.

## Contact

For privacy questions, open an issue at github.com/Dragonswithin/lumo-remote/issues. Issues are public. Never include passwords, keys, PINs or private network details.
