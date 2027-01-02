# Privacy policy for Lumo Remote

Last updated January 2, 2027

Lumo TV Labs publishes Lumo Remote (app.lumoremote). The app sends no personal information automatically to Lumo TV Labs. It contains no ads, analytics, crash reporting or tracking SDK. You can use the remote without a Lumo account.

## Data stored on your phone

Your phone stores paired-device addresses, models, serial numbers, certificate fingerprints, authorization tokens, preferences and cached app listings and artwork in app-private storage. Android backup and device transfers are disabled for this data. Lumo sends a pairing token only to the paired TV that issued it. It checks the TV’s certificate on later connections. Lumo uses a SmartCast device’s serial number and certificate to recognize it when its local address changes.

Starting with version 1.12.0, Lumo encrypts the saved remote file, including TV tokens, Jellyfin API keys, shortcuts and the installation ID, with a key held by Android Keystore. The upgrade runs on your phone and checks the encrypted copy before replacing the old file. If it can’t complete, the original remains available for another attempt. Older app versions cannot open the encrypted file.

To request a SmartCast or Lumo TV PIN, Lumo sends the TV the name **Lumo Remote** and a random ID for this app installation, even if you never enter the PIN. The same ID helps each of those TVs recognize the remote. Samsung pairing uses the app name and the TV’s own approval flow.

Lumo saves the hardware address (MAC address) a Samsung TV reports and uses it with the certificate to recognize that TV. If the TV provides no usable address, you can enter one in **Power options**. Lumo uses an address you enter only to wake that TV. Choose **Forget wake address** to remove it. Removing the pairing deletes either kind of address.

To wake a Samsung TV, Lumo broadcasts its MAC address without encryption. Other devices on your home network can read it. In version 1.11.0, waking the TV can send this broadcast without a separate permission switch.

**Starting with version 1.12.0, Samsung network wake is off by default for each TV**, including TVs you already paired. Choose **Allow network wake** or **Save and allow wake** only on a network you trust. This choice covers direct, group, linked and automatic power-on. Turn off **Allow network wake** to stop broadcasts. Settings backups cannot grant this permission.

If you turn on **Control without Wi-Fi** for a paired TV running Lumo TV, the app saves that TV’s Bluetooth address and channel number in app-private storage. It gets them from the TV over your home network. Turn the switch off in **Settings → Control without Wi-Fi** to remove those details while keeping your Wi-Fi pairing.

Group names, membership and the last selected group stay on this phone. Removing a pairing removes it from all groups.

Browsing the **Player library** on Lumo TV requires separate permission on the TV for each paired phone. You can revoke it in Player settings. The phone sends searches and playback choices to the selected TV. The TV returns the permitted titles, descriptions and resume positions. Small preview images travel only over Wi-Fi. Server credentials and file paths stay on the TV. The app keeps this view in memory, clears it when you leave or put the app in the background, and saves no library or search history.

Text you type with the remote’s keyboard goes only to the selected TV. This includes what you type for Lumo Desktop. Lumo does not log it or save it on the phone. While something plays in **Lumo Player**, the remote reads its title, description, length and position from the TV and keeps them in memory.

If a TV reports that its SmartCast terms are pending, Lumo remembers this with the pairing so it can disable TV app launches. It clears the reminder when the TV confirms acceptance. You review and accept the SmartCast terms on the TV. Lumo saves each TV’s app switch, Home choice, fallback input, pin order and button names on your phone.

Google’s privacy opt-in is separate from the SmartCast terms. The remote, Shortcuts and Cast Settings read it from the selected TV. Lumo sends your opt-in only to that TV and only after you review the policy and explicitly confirm. This may allow the TV to share data with Google. Lumo cannot undo the choice. Lumo keeps the review in memory and excludes both choices from settings backups and restores.

## Settings backups and exported files

TV and soundbar settings backups stay on this phone unless you save them to a file. They include the model, a hashed device identifier, the time, the active TV input when available and supported settings such as picture adjustments, soundbar tuning, custom input names and privacy choices. They exclude dedicated credential fields, PINs and pairing tokens.

When automatic backups are on, Lumo saves copies while you use the remote. Lumo can also save a copy before a reset. It saves recovery copies before a restore or a temporary picture adjustment needed to create a mode, even if automatic backups are off. Copies survive removal of a pairing. From the selected remote, open Settings and choose TV settings backups or Soundbar settings backups. You can turn automatic copies off for that device and delete saved copies. Only after you confirm a restore does Lumo send the selected settings to the paired TV or soundbar you choose. The destination can be another device of the same type and model.

**Save copies to a file** creates a readable, unencrypted JSON file. It includes every saved TV and soundbar copy, full shortcut URLs, supported pinned buttons, app settings such as theme and dimming, power choices under hashed device identifiers, and Jellyfin server and player addresses. Lumo omits saved API key and password fields, PINs, pairing tokens and wake addresses. A link or name you enter can still contain private information. Keep secrets out of links and names. Keep the file private and never attach it to feedback.

Android’s file picker lets you choose a local folder or a storage provider such as a cloud drive. That provider handles the file under its own privacy practices. Lumo never uploads it itself. **Load copies from a file** reads only the file you pick and adds its copies, shortcuts, pinned buttons and app settings to this phone. Removing a pairing, clearing app storage or uninstalling Lumo leaves exported files in place. Delete them where you saved them.

## Other preferences on this phone

Auto dim uses the phone’s light sensor while you use Lumo. The app saves your on or off preference and the dark-room brightness you choose. It never stores or sends light readings or changes your phone’s system brightness setting. You can turn Auto dim off in Settings → Appearance.

While **Shortcuts**, **Add shortcut** or **Installed apps** is visible and TV apps are enabled, Lumo asks the paired TV which apps it can report. On stock SmartCast it remembers the numeric IDs of native apps it sees running, in memory for that pairing. These readings stay on your phone. Pinning an app saves its ID and label with the buttons for that TV.

On a Samsung TV, **Apps** asks the TV for its app list or checks common apps individually. Lumo saves the ID, name and launch method of each app you pin with that TV’s pairing. Removing the pairing deletes those buttons. They stay out of settings backups.

## Optional feedback

For unconfirmed SmartCast and Lumo TV models, Lumo counts up to three different days of remote use on your phone. It keeps the model number, count and most recent day until the question is due, then only the model and reminder status. This lets Lumo ask once per model, even after re-pairing. This history stays on the phone and is excluded from reports. Clearing app storage removes it.

Feedback is voluntary. A TV report includes the model number and the result you select. You can write a comment or choose general feedback without a model. Avoid private details in your own words. Your draft stays in memory until you close it or the app process ends.

The diagnostic log is off by default. It can include Lumo and Android versions, Nearby devices permission status, the type of remote or setup screen, the volume destination and the latest result of each check or control category. Lumo keeps these results in memory. The log excludes raw replies, Android system logs, addresses, serial numbers, device names, identifiers, credentials, PINs, typed commands and viewing history.

Review the exact text before sharing. **Open email draft** passes it to your email app, addressed to support@lumotv.org. Your email provider may save drafts. You decide whether to send. **Copy report** places the text on Android’s clipboard. Lumo never sends reports itself.

If you send email, support receives your message and sender address to respond, investigate issues and review compatibility. Only the TV model and compatibility result are intended for the public model guide. Reports do not automatically change that guide.

## Delete your data

**Support email.** Lumo TV Labs deletes support emails and the sender addresses they contain **within 90 days after the issue closes**. To request earlier deletion, write to support@lumotv.org from the address you used. Give the approximate date or subject. You do not need the app installed. Leave out passwords, addresses for devices on your network, backup files and pairing codes. Deleting a message does not remove a model number and compatibility result already published without your identity.

**Saved remotes.** In **Settings → Paired devices**, remove the device from this phone to delete its pairing, including its token and any saved wake address. The installation ID and local settings backups remain. The TV may keep its own authorized-device entry. You can remove that entry in the TV’s settings.

**All local data.** Clear Lumo Remote’s storage in Android settings or uninstall the app to delete its private data, including pairings, the installation ID, local backups and saved Jellyfin keys. You will need to pair again. Lumo TV Labs cannot access or erase those items remotely. Delete exported files separately wherever you saved them.

## Google Play and the tester group

When you join the Google Group for the Play test, its owners and managers can see your membership and email address. Google says it collects and shares some device, usage and event information with the developer during beta testing. You can leave the test on the Play testing page and leave the group separately in Google Groups.

Google Play adds an installer check that may need internet access after a long period offline. The direct APK from Dragonswithin/lumo-remote on GitHub skips Play enrollment and this check. Pairing and remote controls use your local connection.

## Network destinations

The app contacts the following destinations for the features you use.

- **Local network** — Discovery sends a service query and listens for compatible TVs and soundbars. Pairing and controls communicate with the device you select. Samsung network wake broadcasts the TV’s MAC address as described above. A Wi-Fi password entered during TV or soundbar setup is sent only to the selected device and is never saved by the app.
- **Bluetooth control** — On Android 14 or newer, Lumo can use Nearby devices access to connect directly to the selected Lumo TV when Wi-Fi is unavailable. This requires your opt-in for that TV. Lumo checks the TV’s saved certificate before sending the pairing token and controls over the encrypted connection. It closes the connection when you leave the app, turn off the screen or switch devices. Lumo does not scan for Bluetooth devices, advertise your phone or request location access.
- **scfs.vizio.com** — The built-in app list works offline. Only when you confirm a download does the phone request the U.S. app list and launch instructions from Vizio. Vizio can see your public IP address. Lumo sends no pairing credentials or viewing history. There are no automatic catalog updates.
- **image-api-prod.smartcasttv.com** — TV app icon downloads are off by default. If enabled, viewing apps or pins can request icons from this server, which sees your public IP address and the images requested. Clear downloads in App download settings removes the downloaded list and saved artwork and turns off both icon download options.
- **Jellyfin servers you add** — Each shortcut stores its API address and key in app-private storage. The phone uses HTTPS to test access, read active sessions and control playback. Lumo refuses API redirects. The TV receives the separate HTTPS player URL you entered. Older HTTP connections remain on the phone for editing or removal. Lumo won’t use them. Removing a server shortcut deletes its saved connection from the phone. You can revoke the key in the server dashboard.
- **GitHub** — tapping the optional TV helper guide, or **Lumo TV on GitHub** in a TV model's setup note, opens a fixed link in your browser or GitHub app. The links contain no device details, Jellyfin settings or credentials.
- **policies.google.com** — tapping Review Google’s Privacy Policy opens https://policies.google.com/privacy in your phone browser. Lumo adds no device information or credentials to the link. Opening the page leaves your TV settings unchanged. For a TV that runs Lumo TV, **Read Google’s Terms of Service** opens https://policies.google.com/terms the same way.
- **Sites you save as custom shortcuts** — Lumo’s Cast suggestions are built in. Browsing a suggestion does not contact that site. Website icons are off by default. If enabled, displaying a saved shortcut can request its page and icon over HTTPS, exposing your public IP address and the requested paths to the site. Removing a shortcut clears its cached artwork when no other shortcut uses it. Opening a shortcut sends its HTTPS address to your browser or TV, according to your selection. In TV mode via Cast, Lumo loads the page over HTTPS on your phone. That page can load resources from other HTTPS sites. Its cookies, sign-ins and site storage stay in app-private storage until you clear the app’s storage. Lumo gives the page no pairing data, keys or file access.
- **Google Cast on your TV** — When you cast a page, Lumo matches the paired TV’s Cast ID and local address and automatically sends it the picture and supported sound over an encrypted connection. Anyone watching the TV can see what you enter and hear the page. A one-way audio channel accepts sound only from the main page on the saved HTTPS site. When you cast Spelunkr, Lumo can decode sound on your phone from the same public Internet Archive video the page is playing. It checks the main player’s position, play or pause state, mute and volume to keep the sound in sync. Lumo makes no separate request for audio and never asks the TV to load the page or video. Lumo mutes that page on your phone. Casting a page does not capture your microphone, phone screen, notifications or other apps. Lumo buffers video and sound briefly in memory and never saves them. Closing the page, leaving Lumo or switching TVs ends direct casting. If you use Android’s display picker, Lumo shows the picture only. Android controls the display selection and when sharing ends.
- **Cast an app** — Android asks you to select and approve one app’s picture each time. Anyone watching the TV can see what you do in that app. If you allow sound, Lumo shows this notice before you share. **The TV plays all music, video and game sound from your phone while you share.** This includes other apps in your Android profile. Apps can block their audio. Calls, notification sounds and audio outside Android’s media and game categories are excluded. Android requires its audio recording permission for playback capture. Lumo never uses the microphone. Your phone keeps playing at its current volume. If you decline, sharing continues with the picture only. Lumo remembers your choice on this phone. To change it, open Settings → App → Offer sound when casting an app.

Lumo uses a foreground service to send the shared picture and any approved playback audio over an encrypted connection only to the chosen TV’s verified Cast receiver on your home network. It buffers them briefly in memory and saves no recording. It keeps no list of installed or shared apps. To stop, use Android’s sharing indicator or Stop casting in Lumo. Switching TVs or closing Lumo from Recents also ends sharing. The grant expires with the share.

Internet and local network destinations receive ordinary network information, including the connecting IP address. Their operators have their own privacy practices. Pairing tokens are sent only to the pinned TV that issued them. Each Jellyfin API key is sent only to its configured API server.

## TV privacy settings

Starting with version 1.12.0, SmartCast setup defaults to **Pair only**. This keeps the TV’s power and privacy settings. To change them, choose **Pair and adjust** before entering the PIN. The fourth digit submits the PIN. Version 1.11.0 tries these changes automatically for a new pairing.

When adjusting settings, Lumo saves the pairing and checks that the TV is on before trying Quick Start, turning off Viewing Data and Ad Replacement, and turning on Limit Ad Tracking where supported. Quick Start can increase standby power. Some TVs cannot confirm every change. If power is uncertain, you can retry the changes later. Check the result in Settings → TV privacy. Pairing a saved TV again leaves its settings alone. Setup never opts you in to Google’s privacy policy.

A TV that runs Lumo TV has none of these three. If Google Chromecast is installed there, TV privacy shows whether you accepted Google’s terms, and Chromecast stays off until you do. Lumo sends your acceptance to the TV only after you confirm it, and you can withdraw it on the same page. Usage statistics and crash reports to Google are a separate switch that starts off.

## Contact

For privacy questions, email support@lumotv.org. Issues at github.com/Dragonswithin/lumo-remote/issues are public. Never include passwords, keys, PINs or private network details.
