# Use Jellyfin Web with your TV remote

If Jellyfin Web already works well with your TV remote, use its usual web address as your TV player URL. The optional `smartcast-remote.html` page helps when the arrow keys lose focus, the TV shows the desktop layout, or you want Quick Connect at sign-in. You need permission to add one file to the server that hosts Jellyfin Web. If someone else manages it, send them this guide.

## 1. Put the helper beside Jellyfin Web

On the machine that hosts Jellyfin Web, open [smartcast-remote.html on GitHub](./smartcast-remote.html) and choose **Download raw file**. Keep the filename `smartcast-remote.html`. Choose the instructions for your installation.

- **Linux package.** Open the Jellyfin Web directory, usually `/usr/share/jellyfin/web/`. Check that it contains `index.html` and `config.json`. From the folder where you downloaded the helper, run `sudo install -m 0644 smartcast-remote.html /usr/share/jellyfin/web/smartcast-remote.html`. Adjust the destination if your web directory is elsewhere.
- **Official Docker image (`jellyfin/jellyfin`) with Compose.** Save the file beside your Compose file. Add the following line to the Jellyfin service’s existing `volumes` list. Keep your existing media and configuration mounts. From that directory, run `docker compose up -d jellyfin`, using your service name if it differs. The read-only mount keeps the helper available when you replace the container.

  ```yaml
  - ./smartcast-remote.html:/jellyfin/jellyfin-web/smartcast-remote.html:ro
  ```

- **Windows, another container image, or a separate web host.** Find the directory serving your existing Jellyfin Web `index.html`. Copy the helper into that directory, or mount that single file there using your container manager. If the server uses a custom web directory, check its `--webdir` setting. [Jellyfin Web locations](https://jellyfin.org/docs/general/clients/web-config/) · [Jellyfin server configuration](https://jellyfin.org/docs/general/administration/configuration/)

## 2. Check the address and open it on the TV

Open your usual Jellyfin Web address. Replace everything after its `/web/` directory with `smartcast-remote.html`. Keep the same scheme, hostname, port, and any server prefix. For example, a player at `https://media.example.org/jellyfin/web/#/home` uses `https://media.example.org/jellyfin/web/smartcast-remote.html`.

1. Open that new address in a private browser window on your network. You should see Jellyfin’s sign-in or server selection screen inside the page. A 404 usually means the file is missing from the directory serving that URL. If the player is blank, confirm the ordinary web player works and that your reverse proxy allows same-origin framing.
2. In Lumo Remote, open **Apps → TV apps → Streaming services → Jellyfin**, or choose **Edit** on a saved Jellyfin shortcut. Set **TV player URL** to the helper address **on your server**. The TV must be able to reach it. On versions with a separate web-shortcut form, use that address for a custom shortcut that opens on the TV.
3. For the phone’s playback timeline and seeking, use **API server address** for the server base URL the phone can reach, such as `http://jellyfin.local:8096`. Create a key under **Jellyfin Dashboard → API Keys** and enter it only in Lumo Remote’s **API key** field. Use HTTP only on a trusted LAN because it sends the key unencrypted. **Test connection** checks the API. Save and launch the TV shortcut to check the player.
4. If the TV displays a Quick Connect code, open **Settings → Quick Connect** in a Jellyfin client where you’re already signed in and enter the code shown on the TV. You can also sign in normally. Use the remote’s arrows and OK to select something to play. [Jellyfin Quick Connect instructions](https://jellyfin.org/docs/general/server/quick-connect/)

The helper runs on the TV and loads Jellyfin Web from the same directory. GitHub is only used to read this guide and obtain the file. To switch back, set the TV player URL to your usual Jellyfin Web address. If you copied the helper into a package installation, check that its URL still opens after server upgrades.
