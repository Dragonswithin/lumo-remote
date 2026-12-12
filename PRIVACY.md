# Privacy policy for Lumo Remote

The developer collects no personal information through this app. The app contains no analytics, ads, crash reporting, or tracking SDK. You can use the remote without an account.

Pairing sends commands directly between your phone and the device you choose on your local network. Your phone stores paired-device addresses, certificate fingerprints, TV authorization tokens, preferences, and cached app listings and artwork in app-private storage. Android backup is disabled for this data. Remove a device in Paired devices to delete its saved pairing. Clearing app storage deletes all local data. The TV may retain its own authorized-device entry, which you can remove in its settings.

The app contacts the following destinations for the features you use.

- **Local network** — discovery advertises a service query and listens for compatible TVs and soundbars. Pairing and controls communicate with the device you select. A Wi-Fi password entered during TV or soundbar setup is sent only to the selected device and is never saved by the app.
- **scfs.vizio.com** — after you pair a TV, the app downloads the U.S. app catalog and periodically checks for updates. You can also request an update.
- **image-api-prod.smartcasttv.com** — the app downloads and caches catalog artwork as you view it.
- **Jellyfin servers you add** — each shortcut stores its API address and key in app-private storage. The phone uses that connection to test access, read active sessions and control playback. The TV receives the separate player URL you entered. HTTPS encrypts the connection. If you choose HTTP on a trusted LAN, your API key travels unencrypted. HTTP is limited to private IPv4 (RFC 1918), IPv6 unique-local or link-local addresses, and .local names resolving only to those addresses. The app checks each connection and refuses redirects. Disconnecting a shortcut deletes its saved connection from the phone. You can revoke the key in the server dashboard.
- **GitHub** — tapping the optional TV helper guide opens a fixed documentation link in your browser or GitHub app. The link contains no Jellyfin settings or credentials.
- **Sites you save as custom shortcuts** — the phone can request the page and its icon from the saved site. Opening a shortcut loads the address in your browser or on your TV, according to your selection.

Those destinations receive ordinary network information, including the connecting IP address. Their operators have their own privacy practices. Pairing tokens are sent only to the pinned TV that issued them. Each Jellyfin API key is sent only to its configured API server.

On first pairing, the app asks a compatible TV to disable Viewing Data and Ad Replacement and enable Limit Ad Tracking. The setup summary shows whether the TV confirmed each setting. You can review and change these choices in Settings → Privacy.
