# Use Jellyfin on your TV

[Back to Lumo Remote](../README.md) · [Apps and shortcuts](apps.md) · [Optional TV helper](jellyfin-tv-helper.md)

On Lumo TV, open Lumo Player from the list of installed apps. It has its own Jellyfin sign-in.
You can also open Jellyfin Web on the TV and navigate with the arrow keys without giving Lumo an API key.
Connect the phone to your Jellyfin server if you also want a playback timeline, episode details,
pause, stop and seeking on the remote.

## Use Lumo Player on Lumo TV

1. Select the TV in Lumo Remote and tap the grid. Tap **Lumo Player** under **On this TV**
   to open it. Tap **Pin** to keep a button on the remote. If you already pinned it,
   use your saved button or **Add shortcut → Installed apps** to see the full list.
   On the TV, you can also open **Home → Apps → Lumo Player**.
2. In Player, press **OK** on **Find Servers**. Choose a server you recognize. If yours
   is missing, choose **Server Address**. Type the host name or IP address with Lumo
   Remote’s keyboard. With no scheme or port, Player uses HTTP on port 8096. For a
   secure server or a subfolder, enter the full address, such as
   `https://media.example.org/jellyfin`.
3. In a Jellyfin client where you are signed in, open your profile, choose **Quick Connect**
   and enter the six digits shown by the TV. Player opens your library. You can leave the
   server settings in Lumo Remote empty.

Lumo Player, Litefin and Jellyfin Web each keep a separate sign-in. Stock SmartCast
does not include Lumo Player. On Lumo TV, check that networking, Lumo Hub and Player
are enabled in System. A locked app needs to be unlocked on the TV.

## Open Jellyfin with the TV keys

1. Select the TV, tap the grid on its remote and open **Add shortcut**.
2. Choose **TV web page**. Enter a name and your Jellyfin Web address, including `/web/`.
3. Choose **Pin to Remote** if you want a button, then tap **Save shortcut**.
   Open the shortcut and [sign in on the TV](#sign-in-on-the-tv).

If you want playback controls from the start, follow the next section. You only need one shortcut.

## Connect playback controls

Open **Add shortcut → Web apps → Streaming services → Jellyfin** and give the shortcut a name.
The two address fields have different jobs. Use your own server in place of the examples.

| Field | Example | What it opens |
| --- | --- | --- |
| **Web address the TV opens** | `https://media.example.org/jellyfin/web/` | The player in the TV’s browser |
| **Server address the phone uses** | `https://media.example.org/jellyfin` | The server that reports and controls playback |

For the phone address, drop `/web/` and everything after it. Keep any prefix such as `/jellyfin`.
The TV and phone can use different addresses for the same server. On a phone, `localhost` means
the phone itself.

1. In Jellyfin, open **Dashboard → API Keys** and create a key named **Lumo Remote**.
   The key grants server access. Lumo uses it to find the TV’s player and control playback.
2. Paste it only into **API key** on the phone. Keep it out of URLs, screenshots and support requests.
3. Tap **Test API connection**. This checks the phone’s access. You’ll still need to sign in on the TV.
4. Choose **Pin to Remote** if desired, tap **Save**, then open the shortcut.

**Both addresses require HTTPS.** Use an address with a certificate trusted by the phone or TV
that opens it. If an older shortcut uses HTTP, edit it and verify the HTTPS addresses. Enter a key
for the new server address, then test and save. Lumo keeps the old settings available for editing
or disconnection and sends no credentials over HTTP. See the [privacy policy](../PRIVACY.md#network-destinations).

## Sign in on the TV

Wait for the sign-in screen or library to appear, even if Lumo already shows **Jellyfin**.
If the TV displays a code, open **Settings → Quick Connect** in a Jellyfin client where you’re
already signed in and enter that code. Otherwise, sign in on the TV.

Start a video. Once Jellyfin reports playback on that TV, Lumo shows the title and timeline.
Drag the slider to jump to a scene. If the player was paused, it stays paused. **Stop** ends the video.
Switching inputs clears the playback panel.

If several servers share the same TV page, open the intended server from **Shortcuts**. Lumo waits for a
confirmed player before sending playback commands. You can choose **Use TV keys** instead. With
TV keys selected, **Stop** sends the TV’s Back command.

## If something is missing

- **The TV opens the desktop layout or ignores the arrows.** Try the
  [optional TV helper](jellyfin-tv-helper.md). It changes how the TV opens Jellyfin Web.
  The phone’s server address stays the same.
- **The connection test passes but the timeline never appears.** Play a video on the selected TV,
  then use **Check player**. Choose **Use TV keys** if you just want to keep watching.
- **Several TVs use the same server.** Lumo checks the paired TV’s address first. If a proxy hides it,
  Lumo can use the model reported by Jellyfin Web when it matches exactly one paired TV and one
  browser session.

If you need extra addresses, select each TV, edit its shortcut and open
**Advanced options → Additional TV addresses**. Enter up to 16 IP addresses unique to that TV, separated
by commas. Leave out shared router and proxy addresses. With multiple TVs paired, older server-wide
addresses stay inactive until you assign them to the right TV.

## Change or disconnect a server

Open **Shortcuts** and tap the pencil beside the Jellyfin shortcut. Leave **API key** blank to keep the
existing key for the same server address. Choose **Add Jellyfin server** to make a separate shortcut
for another server.

A [settings file](backups.md#keep-copies-outside-lumo) includes both addresses in readable text.
Enter the key only in **API key**. Lumo omits that field from exports. After loading a file, tap the
pencil and enter the key again. Until then the shortcut opens Jellyfin like any TV web page.

**Remove server from this phone** deletes the shortcut and saved key from Lumo. To invalidate the key
on the server, revoke it in Jellyfin’s **Dashboard → API Keys**.
