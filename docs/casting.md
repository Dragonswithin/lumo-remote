# Casting a phone-rendered page

A **TV mode via Cast** pin opens the HTTPS page on the phone. The TV needs a working Google Cast video receiver with mirroring. A speaker, a TV browser, and a SmartCast control connection alone cannot display the stream.

## How the destination is chosen

1. Lumo takes the individual TV from the open remote. It checks power, the TV app switch, terms and the saved shortcut. It reads the Google Cast ID through the paired SmartCast connection.
2. On that same network, Lumo requires a video-capable Cast advertisement matching the TV’s address, port and ID. It never picks a device by its display name or chooses another receiver when a connection fails.
3. Lumo checks the receiver’s response to a fresh challenge against the Cast certificate roots and the current TLS certificate. It checks for another mirroring session, rechecks the selected remote and shortcut, then asks for a new mirroring session.
4. A private Android display sends H.264 video at 1280 × 720, up to 30 frames per second. The page opens after the receiver acknowledges video. The phone’s controls, other apps and notifications stay outside the display. The site and what the user enters are visible to viewers.
5. When negotiated, a stereo Opus track starts silent. **Send sound to TV** requests [Android playback capture](https://developer.android.com/media/platform/av-capture). Choose **Lumo Remote** in the system prompt. The capture filter accepts only Lumo’s own playback. The app never creates a screen capture from that permission or reads microphone samples. A notification and page controls can stop sound independently.
6. Closing the page, leaving Lumo or changing TVs ends direct casting. Lumo releases the display, encoder and any playback grant. It requests a stop only for the session it started.

The Cast channel carries negotiation and keys. Encrypted media travels directly to the same address over UDP. The phone runs no web server. The receiver gets rendered media. Lumo keeps the page address, browser cookies, pairing token and Jellyfin credentials out of Cast control messages.

See the [Open Screen streaming protocol](https://chromium.googlesource.com/openscreen/+/refs/heads/main/cast/protocol/streaming_session_protocol.md). The public Cast, Eureka and revocation roots in `app/src/main/res/raw` come from [Open Screen’s certificate directory](https://chromium.googlesource.com/openscreen/+/cd6e13811fdedb41c5aba266146d60fde049d65d/cast/common/certificate/). The [license](../app/src/main/assets/OpenScreen-LICENSE.txt) ships with the app.

## Verification and limits

- JVM tests cover destination matching, authentication, control messages, track selection, feedback, retransmission and audio buffering.
- An Android 17 emulator test uses an isolated receiver to verify the TLS challenge, media negotiation, encrypted packets and H.264 decoding. It leaves a static page idle past the connection timeout, presses Right and verifies that the picture changes. Lumo uses the receiver’s acknowledgements to keep a still picture connected. Test identities are confined to test source sets.
- A separate Android 17 interoperability check used the Open Screen standalone receiver on loopback with a temporary test trust root. The receiver decoded a test page, a color change after a right-arrow press and an audio tone. It decoded silence before Android consent and again after **Stop TV sound**. The app returned to the live controls after the Android picker.
- A physical TV advertised a matching video receiver and responded to SmartCast commands, but reset the Cast connection before TLS authentication. Picture and sound on that TV remain unverified. Discovery alone cannot establish that a receiver is working.

Protected sites can block capture or playback. Some devices also play sound on the handset. **Use Android’s display picker** is available after a direct connection failure. That separate mode depends on Android providing a presentation display and requires the user to choose and disconnect it.
