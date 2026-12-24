# Optional Jellyfin TV helper

[Back to Lumo Remote](../README.md) · [Jellyfin setup](jellyfin.md) · [Installation](#install-the-optional-helper)

Try your usual Jellyfin Web address first. If the TV shows a desktop layout or stops responding to
the arrow keys, the optional [`lumo-remote.html`](lumo-remote.html) page can help.

The helper requests the TV layout, gives the player keyboard focus and opens Quick Connect when
available. It runs on the TV and needs **no API key**. You still sign in yourself. The TV layout
preference may also affect later visits to this Jellyfin site in the same browser.

## Choose the controls you want

Use a [TV web page shortcut](jellyfin.md#open-jellyfin-with-the-tv-keys) for arrow keys and **OK**,
or [connect playback controls](jellyfin.md#connect-playback-controls) to see the timeline and seek
from the phone. Both work with the regular player or the helper.

## Install the optional helper

You need permission to add one file to the server that hosts Jellyfin Web. If someone else manages it, send them this guide.

1. Open [lumo-remote.html](./lumo-remote.html) and choose **Download raw file**. Keep that filename. Never put a key, password or server address in the file.
2. Place the file next to Jellyfin Web’s `index.html`. Choose the method below for your installation. Keep your existing web files, media and configuration mounts.
3. Verify the page in a private browser window before changing your TV shortcut.

### Linux package

Find the web directory containing Jellyfin’s `index.html` and `config.json`. From the download directory, run the following command, adjusting the destination if needed.

```sh
sudo install -m 0644 lumo-remote.html /usr/share/jellyfin/web/lumo-remote.html
```

### Docker Compose

Save the downloaded file beside your Compose file. Confirm it exists before starting the container. Add **one** line to the Jellyfin service’s existing `volumes` list using the web directory in your image.

For an official `jellyfin/jellyfin` image with the web directory at `/jellyfin/jellyfin-web`, use this mount.

```yaml
- ./lumo-remote.html:/jellyfin/jellyfin-web/lumo-remote.html:ro
```

For a LinuxServer image with Jellyfin Web in `/usr/share/jellyfin/web`, use this mount.

```yaml
- ./lumo-remote.html:/usr/share/jellyfin/web/lumo-remote.html:ro
```

When nobody is watching, run `docker compose up -d jellyfin` from that directory. Substitute your service name if needed. The read-only file mount survives container replacements.

### Other installations

Find the directory serving your Jellyfin Web `index.html` and copy the file there. If you use a separate web host, put the helper on that host. Check the server’s `--webdir` setting if you use a custom directory. See [Jellyfin Web locations](https://jellyfin.org/docs/general/clients/web-config/) and [server configuration](https://jellyfin.org/docs/general/administration/configuration/).

## Check the page and update the TV shortcut

Keep the scheme, hostname, port and any prefix before `/web/`. Replace everything after `/web/` with `lumo-remote.html`.

| Address | Example |
| --- | --- |
| Regular web player | `https://media.example.org/jellyfin/web/#/home` |
| Helper page the TV opens | `https://media.example.org/jellyfin/web/lumo-remote.html` |
| Optional API address for the phone | `https://media.example.org/jellyfin` |

1. Open **your server’s helper address** in a private window. Expect Jellyfin’s sign-in or server selection screen. A 404 usually means the file is in the wrong directory. For a blank page, check the regular player and whether the reverse proxy permits it to load in a frame on the same site.
2. In Lumo, open **Shortcuts** and tap the pencil beside the shortcut. Replace the TV web address with the helper address on your server. Leave the phone’s API address unchanged. Save and open the shortcut on the TV.
3. If the TV shows a code, open **Settings → Quick Connect** in a Jellyfin client where you’re already signed in. Enter the TV’s code there. If Quick Connect is unavailable, sign in normally. See [Jellyfin Quick Connect](https://jellyfin.org/docs/general/server/quick-connect/).
4. Use the arrows and **OK** to navigate. If you want to switch back, restore your normal Jellyfin Web address in the shortcut. If you copied the file into the web directory, check the helper address again after upgrades.
