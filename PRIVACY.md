# Privacy policy for Lumo Remote

Last updated December 29, 2026 at 10:38 p.m. Pacific

Lumo Remote collects no personal information automatically. The app contains no analytics, ads, crash reporting, or tracking SDK. You can use the remote without an account.

## Data stored on your phone

Pairing sends commands directly between your phone and the device you choose on your local network. Your phone stores paired-device addresses, serial numbers, certificate fingerprints, TV authorization tokens, preferences, and cached app listings and artwork in app-private storage. Lumo uses the serial number and certificate to recognize a TV or soundbar when its local address changes. Android backup is disabled for this data. Remove a device in Paired devices to delete its saved pairing. Clearing app storage deletes all local data. The TV may retain its own authorized-device entry, which you can remove in its settings.

Group names, membership and the last selected group stay on this phone. Removing a pairing removes it from all groups.

If a TV reports that its SmartCast terms are pending, Lumo remembers this with the pairing so it can disable TV app launches. It clears the reminder when the TV confirms acceptance. You review and accept the SmartCast terms on the TV. Lumo saves each TV’s app switch, Home choice, fallback input, pin order and button names on your phone.

Google’s privacy opt-in is separate from the SmartCast terms. The remote, Shortcuts and Cast Settings read it from the selected TV. Lumo sends your opt-in only to that TV and only after you review the policy and explicitly confirm. This may allow the TV to share data with Google. Lumo cannot undo the choice. Lumo keeps the review in memory and excludes both choices from settings backups and restores.

TV and soundbar settings backups stay on this phone unless you save them to a file. They include the model, a hashed device identifier, the time, the active TV input when available and supported settings such as picture adjustments, soundbar tuning, custom input names and privacy choices. They exclude credentials, PINs and pairing tokens. When automatic backups are on, Lumo saves copies while you use the remote. Lumo can also save a copy before a reset. It saves recovery copies before a restore or a temporary picture adjustment needed to create a mode, even if automatic backups are off. Copies survive removal of a pairing. From the selected remote, open Settings and choose TV settings backups or Soundbar settings backups. You can turn automatic copies off for that device and delete saved copies. Only after you confirm a restore does Lumo send the selected settings to the paired TV or soundbar you choose. The destination can be another device of the same type and model. If you choose **Save copies to a file**, Lumo writes every saved TV and soundbar copy, your shortcuts with their web addresses, each TV’s pinned buttons, your app settings, such as the theme, dimming and each device’s power options under its hashed identifier, and your Jellyfin server addresses, including any extra TV addresses, to the location you pick in Android’s file picker, such as a folder on your phone or a cloud drive. That service then holds the file under its own privacy practices. Lumo never uploads it itself, and the file contains no API keys, passwords, PINs or pairing tokens. **Load copies from a file** reads only the file you pick and adds its copies, shortcuts, pinned buttons and app settings to this phone.

Auto dim uses the phone’s light sensor while you use Lumo. The app saves your on or off preference and the dark-room brightness you choose. It never stores or sends light readings or changes your phone’s system brightness setting. You can turn Auto dim off in Settings → Appearance.

While **Shortcuts**, **Add shortcut** or **Installed apps** is visible and TV apps are enabled, Lumo asks the paired TV which apps it can report. On stock SmartCast it remembers the numeric IDs of native apps it sees running, in memory for that pairing. These readings stay on your phone. Pinning an app saves its ID and label with the buttons for that TV.

## Optional feedback

For TV models this version has yet to confirm, Lumo counts up to three different days of remote use on your phone. It keeps the model number, count and most recent day until the question is due, then only the model and reminder status. This lets Lumo ask once per model, even after re-pairing. This history stays on the phone and is excluded from reports. Clearing app storage removes it.

Feedback is voluntary. A TV report includes the model number and the result you select. You can write a comment or choose general feedback without a model. Avoid private details in your own words. Your draft stays in memory until you close it or the app process ends.

The diagnostic log is off by default. It can include Lumo and Android versions, Nearby devices permission status, the type of remote or setup screen, the volume destination and the latest result of each check or control category. Lumo keeps these results in memory. The log excludes raw replies, Android system logs, addresses, serial numbers, device names, identifiers, credentials, PINs, typed commands and viewing history.

Review the exact text before sharing. **Open email draft** passes it to your email app, addressed to support@lumotv.org. Your email provider may save drafts. You decide whether to send. **Copy report** places the text on Android’s clipboard. Lumo never sends reports itself.

If you send email, support receives your message and sender address to respond, investigate issues and review compatibility. Only the TV model and compatibility result are intended for the public model guide. Reports do not automatically change that guide.

## Network destinations

The app contacts the following destinations for the features you use.

- **Local network** — discovery advertises a service query and listens for compatible TVs and soundbars. Pairing and controls communicate with the device you select. Turning on a Samsung TV sends a wake-up packet with that TV’s hardware address to every device on your local network. A Wi-Fi password entered during TV or soundbar setup is sent only to the selected device and is never saved by the app.
- **scfs.vizio.com** — The built-in app list works offline. Only when you confirm a download does the phone request the U.S. app list and launch instructions from Vizio. Vizio can see your public IP address. Lumo sends no pairing credentials or viewing history. There are no automatic catalog updates.
- **image-api-prod.smartcasttv.com** — TV app icon downloads are off by default. If enabled, viewing apps or pins can request icons from this server, which sees your public IP address and the images requested. Clear downloads in App download settings removes the downloaded list and saved artwork and turns off both icon download options.
- **Jellyfin servers you add** — Each shortcut stores its API address and key in app-private storage. The phone uses HTTPS to test access, read active sessions and control playback. Lumo refuses API redirects. The TV receives the separate HTTPS player URL you entered. Older HTTP connections remain on the phone for editing or removal. Lumo won’t use them. Removing a server shortcut deletes its saved connection from the phone. You can revoke the key in the server dashboard.
- **GitHub** — tapping the optional TV helper guide, or **Lumo TV on GitHub** in a TV model's setup note, opens a fixed link in your browser or GitHub app. The links contain no device details, Jellyfin settings or credentials.
- **policies.google.com** — tapping Review Google’s Privacy Policy opens https://policies.google.com/privacy in your phone browser. Lumo adds no device information or credentials to the link. Opening the page leaves your TV settings unchanged. For a TV that runs Lumo TV, **Read Google’s Terms of Service** opens https://policies.google.com/terms the same way.
- **Sites you save as custom shortcuts** — Lumo’s Cast suggestions are built in. Browsing a suggestion does not contact that site. Website icons are off by default. If enabled, displaying a saved shortcut can request its page and icon over HTTPS, exposing your public IP address and the requested paths to the site. Removing a shortcut clears its cached artwork when no other shortcut uses it. Opening a shortcut sends its HTTPS address to your browser or TV, according to your selection. In TV mode via Cast, Lumo loads the page over HTTPS on your phone. That page can load resources from other HTTPS sites. Its cookies, sign-ins and site storage stay in app-private storage until you clear the app’s storage. Lumo gives the page no pairing data, keys or file access.
- **Google Cast on your TV** — When you cast a page, Lumo matches the paired TV’s Cast ID and local address and automatically sends it the picture and supported sound over an encrypted connection. Anyone watching the TV can see what you enter and hear the page. A one-way audio channel accepts sound only from the main page on the saved HTTPS site. When you cast Spelunkr, Lumo can decode sound on your phone from the same public Internet Archive video the page is playing. It checks the main player’s position, play or pause state, mute and volume to keep the sound in sync. Lumo makes no separate request for audio and never asks the TV to load the page or video. Lumo mutes that page on your phone. Casting a page does not capture your microphone, phone screen, notifications or other apps. Lumo buffers video and sound briefly in memory and never saves them. Closing the page, leaving Lumo or switching TVs ends direct casting. If you use Android’s display picker, Lumo shows the picture only. Android controls the display selection and when sharing ends.
- **Cast an app** — Android asks you to select and approve one app each time. Lumo uses a foreground service to send the app’s picture over an encrypted connection only to the selected TV’s verified Cast receiver on your home network. Anyone watching that TV can see what you do in the shared app. Lumo requests neither full-screen sharing nor audio. It never uses the microphone. Sound stays on your phone at the volume you set. Lumo buffers frames in memory without saving them. It keeps no list of installed or shared apps. To stop, use Android’s sharing indicator or Stop casting in Lumo. Switching TVs or closing Lumo from Recents also ends sharing.

Those destinations receive ordinary network information, including the connecting IP address. Their operators have their own privacy practices. Pairing tokens are sent only to the pinned TV that issued them. Each Jellyfin API key is sent only to its configured API server.

## TV privacy settings

After saving a new pairing and confirming the TV is on, Lumo asks supported TVs to turn off Viewing Data and Ad Replacement and turn on Limit Ad Tracking. Some TVs do not support or confirm every change. If power is uncertain, setup leaves the changes pending. Check the result in Settings → TV privacy. Setup never opts you in to Google’s privacy policy.

A TV that runs Lumo TV has none of these three. If Google Chromecast is installed there, TV privacy shows whether you accepted Google’s terms, and Chromecast stays off until you do. Lumo sends your acceptance to the TV only after you confirm it, and you can withdraw it on the same page. Usage statistics and crash reports to Google are a separate switch that starts off.

## Contact

For privacy questions, email support@lumotv.org. Issues at github.com/Dragonswithin/lumo-remote/issues are public. Never include passwords, keys, PINs or private network details.
