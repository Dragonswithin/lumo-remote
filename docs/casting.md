# Casting a page or an Android app

A **TV mode via Cast** pin opens the HTTPS page on the phone. The TV needs a working Google Cast video receiver with mirroring. A speaker, a TV browser, and a SmartCast control connection alone cannot display the stream.

## Suggested sites

Open **Apps → Chromecast** or use **Search** to look up a name or topic. A native TV app and a Cast page can both appear for the same service. The amber badge identifies Cast. Tap **Add**, review the shortcut, then save it. A saved Cast link takes the place of its suggestion. You can find it again by its original site name or your own label.

These suggestions were checked for loading and basic controls in desktop Chromium. Playback, controls, availability by region and sound can vary in Android System WebView. For interactive sites, try **Tab** or **Shift+Tab** to move focus, then **OK** to select.

| Site | First thing to try |
| --- | --- |
| [Spelunkr](https://spelunkr.tv/) | Press **OK** to start an archive channel. |
| [Random TV Time](https://randomtvtime.com/) | Press **OK**, then try the arrows to browse vintage shows. |
| [Vidiyo](https://vidiyo.com/watch) | Use **Up** and **Down** to change channels. |
| [Plex Live TV](https://watch.plex.tv/live-tv) | Use **Tab** to reach the guide and player controls. |
| [CBS News 24/7](https://www.cbsnews.com/live/) | Tab to Unmute or captions and press **OK**. |
| [PBS KIDS Live](https://pbskids.org/videos/watch/live) | Tab to Play and press **OK**. |
| [NASA+ Earth from Space](https://plus.nasa.gov/video/earth-from-space-in-4k/) | Tab to Play Video and press **OK**. |
| [NASA Eyes on Earth](https://eyes.nasa.gov/apps/earth/) | Follow satellites over Earth. |
| [NASA Eyes on the Solar System](https://eyes.nasa.gov/apps/solar-system/) | Watch the planets move in their orbits. |
| [Stellarium](https://stellarium.com/sky/) | Explore the night sky. |
| [Earth Wind Map](https://earth.nullschool.net/) | Watch wind patterns across the globe. |
| [WebGL Aquarium](https://webglsamples.org/aquarium/aquarium.html) | Leave a virtual aquarium on the TV. |
| [Clock Tab](https://www.clocktab.com/) | Display a large clock. |
| [2048](https://play2048.co/) | Use the arrows to slide matching numbers together. |

## Sharing an Android app

**Cast an app** is a per-TV button. It opens the [Android app picker](https://developer.android.com/reference/android/media/projection/MediaProjectionConfig.Builder) with the single-app source enabled. Lumo requests no audio and never selects an app for you. Canceling the picker starts no cast. Pinning saves only the button and its label.

After [Android grants consent](https://developer.android.com/media/grow/media-projection), a foreground service verifies the same paired receiver as a web page, without looking up a web shortcut. It offers H.264 video only. The approved app supplies the encoder’s display through Android. The TV may show borders around a portrait app. Control the app on the phone. Closing the app, system revocation, stopping the service or losing the connection ends sharing. Lumo cannot reuse a grant.

## How the destination is chosen

1. Lumo takes the individual TV from the open remote. It checks power, the TV app switch, terms and the saved shortcut. It reads the Google Cast ID through the paired SmartCast connection.
2. On that same network, Lumo requires a video-capable Cast advertisement matching the TV’s address, port and ID. It never picks a device by its display name or chooses another receiver when a connection fails.
3. Lumo checks the receiver’s response to a fresh challenge against the Cast certificate roots and the current TLS certificate. It checks for another mirroring session, rechecks the selected remote and shortcut, then asks for a new mirroring session.
4. A private Android display sends H.264 video at 1280 × 720, up to 30 frames per second. The page opens after the receiver acknowledges video. The phone’s controls, other apps and notifications stay outside the display. The site and what the user enters are visible to viewers.
5. Before loading the page, Lumo [mutes the cast WebView](https://developer.android.com/reference/androidx/webkit/WebViewCompat#setAudioMuted(android.webkit.WebView,boolean)). If the receiver accepts stereo Opus, Lumo automatically sends supported page audio to the same TV. The phone’s volume and other apps are unaffected. There is no recording or sharing prompt for direct casting.
6. Closing the page, leaving Lumo or changing TVs ends direct casting. Lumo releases the page, display and encoders. It requests a stop only for the session it started.

The Cast channel carries negotiation and keys. Encrypted media travels directly to the same address over UDP. The phone runs no web server. The receiver gets rendered media. Lumo keeps the page address, browser cookies, pairing token and Jellyfin credentials out of Cast control messages.

See the [Open Screen streaming protocol](https://chromium.googlesource.com/openscreen/+/refs/heads/main/cast/protocol/streaming_session_protocol.md). The public Cast, Eureka and revocation roots in `app/src/main/res/raw` come from [Open Screen’s certificate directory](https://chromium.googlesource.com/openscreen/+/cd6e13811fdedb41c5aba266146d60fde049d65d/cast/common/certificate/). The [license](../app/src/main/assets/OpenScreen-LICENSE.txt) ships with the app.

## Page sound

Lumo uses AndroidX WebKit to register a one-way message listener and a document-start script on the saved HTTPS origin. The main document mixes HTML audio and video elements and the output of Web Audio graphs. The script reads samples through an audio worklet. Where a site restricts worklets, it can read an audio track from the same mix. The listener accepts only 20 ms stereo PCM frames at 48 kHz from the active window’s main frame. It sends no replies and exposes no commands or pairing information.

A worker encodes the samples as Opus. Bounded queues drop stale audio if the sender falls behind. The Cast sender keeps audio and video on the same clock and sends silence during gaps. Closing the page invalidates its pending sound.

### Spelunkr playback

Press **OK** to start watching from a muted preview. The main player can play a public MP4 while the browser supplies only silence to Web Audio. In that case the phone can use the soundtrack in the same file.

- For Spelunkr’s anonymous HTTPS requests for public Internet Archive MP4s, Lumo handles the player’s original byte range once. The phone follows only HTTPS redirects for the same file. Other requests stay in the browser. No audio request, alternate address, second download or TV lookup is needed.
- As the browser reads each response, it supplies a bounded window of those bytes in memory to Android’s media extractor. Lumo retains the MP4 index across seeks and discards older playback data first. The window holds up to 24 MiB of file data plus room for the index, with a 40 MiB total file data limit. The extractor has no URL or network connection. It can wait briefly for a missing range, then end that read and continue with bytes already present. Lumo skips encrypted or unsupported tracks.
- The phone matches the main player to that file and reads its time and level while playing. A paused, muted, seeking or stalled player stops the soundtrack. A change of program retires the old queues. Mono or stereo audio is converted to 48 kHz stereo and sent through the same Opus encoder as other page sound.

The site controls which ranges it loads. Missing data, unsupported playback speeds and some files can leave a silent picture. Returning to the guide can mute the preview.

### Other limits

Protected players, embedded frames and cross-origin media without permission to read audio may be silent. A video-only receiver, an unavailable encoder or missing WebView audio features also gives a silent picture. If Android System WebView cannot mute the page, Lumo asks for an update before loading it.

**Use Android’s display picker (picture only)** is available after a direct connection failure. Android may keep audio on the phone for these presentation displays, so Lumo keeps the page muted. Choose and disconnect this display in Android.

## Verification and limits

- Unit tests cover destination matching, authentication, control messages, track selection, feedback, retransmission, audio buffering, public video request boundaries, seeks, stale clocks and audio conversion.
- On Android 17, `TvPageCheck` uses an isolated receiver to verify the TLS challenge, track negotiation, encrypted packets and H.264 and Opus decoding. It recognizes distinct Web Audio and HTML media tones, verifies silence for muted players, embedded frames and media without cross-origin permission, and repeats with restricted scripts and a video-only receiver. It checks WebView mute state and unchanged phone media volume. A still page stays connected past the feedback timeout and responds to the Right key. Test identities are confined to test source sets.
- An additional Android 17 check streamed a locally generated 720p MP4 with a 1 kHz soundtrack. The receiver decoded the moving picture and its sound with both script policies.
- An earlier loopback test verified H.264 and Opus interoperability with the Open Screen standalone receiver. The automatic page audio path was tested with the Android fixture.
- On a physical Android 17 phone, a temporary test app ran the real Spelunkr player and Lumo’s private display. An in-memory receiver decoded H.264 and Opus from encrypted Cast packets. Checks covered mute, unmute, pause, resume, volume and program changes. A separate local clip alternated 440 Hz and 1,320 Hz tones. Ten seeks across gaps in the buffered data reproduced the expected pitch with the MP4 index at either end of the file.
- The phone checks used no TV connection. Sound through a physical receiver still needs confirmation. A receiver can advertise Cast even when it cannot start a session.
