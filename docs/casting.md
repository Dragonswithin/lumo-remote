# Casting a phone-rendered page

A **TV mode via Cast** pin opens the HTTPS page on the phone. The TV needs a working Google Cast video receiver with mirroring. A speaker, a TV browser, and a SmartCast control connection alone cannot display the stream.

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

A worker encodes the samples as Opus. Bounded queues drop stale audio if the sender falls behind. The Cast sender keeps audio and video on the same clock and sends silence during gaps. Closing or reloading the page invalidates its pending sound.

Protected players, embedded frames and cross-origin media without permission to read audio may be silent. A video-only receiver, an unavailable encoder or missing WebView audio features also gives a silent picture. If Android System WebView cannot mute the page, Lumo asks for an update before loading it.

**Use Android’s display picker (picture only)** is available after a direct connection failure. Android may keep audio on the phone for these presentation displays, so Lumo keeps the page muted. Choose and disconnect this display in Android.

## Verification and limits

- JVM tests cover destination matching, authentication, control messages, track selection, feedback, retransmission and audio buffering.
- On Android 17, `TvPageCheck` uses an isolated receiver to verify the TLS challenge, track negotiation, encrypted packets and H.264 and Opus decoding. It recognizes distinct Web Audio and HTML media tones, verifies silence for muted players, embedded frames and media without cross-origin permission, and repeats with restricted scripts and a video-only receiver. It checks WebView mute state and unchanged phone media volume. A still page stays connected past the feedback timeout and responds to the Right key. Test identities are confined to test source sets.
- An additional Android 17 check streamed a locally generated 720p MP4 with a 1 kHz soundtrack. The receiver decoded the moving picture and its sound with both script policies.
- An earlier loopback test verified H.264 and Opus interoperability with the Open Screen standalone receiver. The automatic page audio path was tested with the Android fixture.
- A physical TV advertised a matching video receiver and responded to SmartCast commands, but reset the Cast connection before TLS authentication. Picture and sound on that TV remain unverified. Discovery alone cannot establish that a receiver is working.
