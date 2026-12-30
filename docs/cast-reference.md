# Google Cast implementation and test notes

[Using Cast in Lumo](casting.md) · [Developer guide](development.md) · [SmartCast API](smartcast.md)

Lumo has two video sources. A website runs on a private Android display inside Lumo.
For app sharing, Android grants access to one app picked by the user. Both paths verify the
receiver on the selected TV. Only the website path can send sound.

## Android app sharing

**Cast an app** is a per-TV button. It opens the [Android app picker](https://developer.android.com/reference/android/media/projection/MediaProjectionConfig.Builder) with the single-app source enabled. Lumo requests no audio and never selects an app for you. Canceling the picker starts no cast. Pinning saves only the button and its label.

After [Android grants consent](https://developer.android.com/media/grow/media-projection), a foreground service verifies the same paired receiver as a web page, without looking up a web shortcut. The encoder receives the selected app’s picture through Android and sends H.264 video only. The TV may show borders around a portrait app. Control the app on the phone. Closing the app, system revocation, stopping the service or losing the connection ends sharing. A new session requires fresh consent.

### Why app sound stays on the phone

The earlier website experiment (`9136a37`) filtered playback to Lumo’s own Android user ID (UID).
Lumo knew which app was playing the page. Direct page sound replaced that experiment in `92b94e1`.
Sharing an arbitrary app through Android’s picker (`7a65590`) is different.

Android’s [single-app picker](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-release/packages/SystemUI/src/com/android/systemui/mediaprojection/appselector/MediaProjectionAppSelectorActivity.kt#270)
returns a [projection](https://developer.android.com/reference/android/media/projection/MediaProjection).
Neither the grant nor the public callbacks identify the selected app to Lumo.
The [audio option](https://developer.android.com/reference/android/media/projection/MediaProjectionConfig.Builder#setAudioRequested(boolean))
requests consent. It supplies no UID for [addMatchingUid](https://developer.android.com/reference/android/media/AudioPlaybackCaptureConfiguration.Builder#addMatchingUid(int)).
An app chosen separately or seen in the foreground could differ from the shared app.
An audio filter based only on media or game usage could include other apps.

[Playback capture](https://developer.android.com/media/platform/av-capture) copies eligible playback
in the same profile. Apps can opt out and call audio is ineligible. Silent samples alone cannot
identify a refusal. Lumo leaves media volume alone because Android can
[kill a process](https://developer.android.com/guide/components/activities/process-lifecycle)
before it restores a global volume change.

### Release checklist for Cast

- In Play Console, review the [foreground service declaration](https://support.google.com/googleplay/android-developer/answer/13392821)
  for `mediaProjection`. Describe sharing one app while it is in front, why the stream must run
  immediately and what the viewer loses if interrupted. Show selection, consent, the ongoing
  notification and Stop in the demo.
- Review [Data safety](https://support.google.com/googleplay/android-developer/answer/10787469)
  for video and supported website audio sent directly to the chosen TV. Record the purpose,
  encryption, recipients and temporary memory use. Verify the conditions for end-to-end encryption
  and user-initiated transfers separately before claiming an exception.
- Update the published [privacy policy](../PRIVACY.md), site and listing together at release.
  Distinguish shared app pictures from website pictures and sound. Explain who can see or hear
  the cast, that Lumo saves no recording, what website data can persist, and how to stop.
- If Android makes a reliable single-app audio filter possible, review [disclosure and consent](https://support.google.com/googleplay/android-developer/answer/10144311)
  before adding `RECORD_AUDIO`. Explain the selected app, TV destination, no microphone use and
  retention before the permission prompt. Keep picture-only sharing after denial and make another
  request only on explicit opt-in. Update the store disclosures and policy for app audio then.

## Website casting and receiver selection

1. Lumo takes the individual TV from the open remote. It checks power, the TV app switch, terms and the saved shortcut. It reads the Google Cast ID through the paired SmartCast connection.
2. On that same network, Lumo requires a video-capable Cast advertisement matching the TV’s address, port and ID. It never picks a device by its display name or chooses another receiver when a connection fails.
3. Lumo checks the receiver’s response to a fresh challenge against the Cast certificate roots and the current TLS certificate. It checks for another mirroring session, rechecks the selected remote and shortcut, then asks for a new mirroring session.
4. A private Android display sends H.264 video in [the best form for the TV, phone and network](#picture-size-and-rate). The page opens after the receiver acknowledges video. The phone’s controls, other apps and notifications stay outside the display. The site and what the user enters are visible to viewers.
5. Before loading the page, Lumo [mutes the cast WebView](https://developer.android.com/reference/androidx/webkit/WebViewCompat#setAudioMuted(android.webkit.WebView,boolean)). If the receiver accepts stereo Opus, Lumo automatically sends supported page audio to the same TV. The phone’s volume and other apps are unaffected. There is no recording or sharing prompt for direct casting.
6. Closing the page, leaving Lumo or changing TVs ends direct casting. Lumo releases the page, display and encoders. It requests a stop only for the session it started.

The Cast channel carries negotiation and keys. Encrypted media travels directly to the same address over UDP. The phone runs no web server. The receiver gets rendered media. Lumo keeps the page address, browser cookies, pairing token and Jellyfin credentials out of Cast control messages.

See the [Open Screen streaming protocol](https://chromium.googlesource.com/openscreen/+/refs/heads/main/cast/protocol/streaming_session_protocol.md). The public Cast, Eureka and revocation roots in `app/src/main/res/raw` come from [Open Screen’s certificate directory](https://chromium.googlesource.com/openscreen/+/cd6e13811fdedb41c5aba266146d60fde049d65d/cast/common/certificate/). The [license](../app/src/main/assets/OpenScreen-LICENSE.txt) ships with the app.

## Picture size and rate

| Size | Pictures per second | Bit rate, at most | Sent to |
| --- | --- | --- | --- |
| 1280 × 720 | 30 | 3 Mbit/s | Every receiver |
| 1920 × 1080 | 30 | 6 Mbit/s | A TV that states it |
| 1920 × 1080 | 60 | 10 Mbit/s | A TV that states it |

Before launching the mirror, Lumo reads `google_video` from the paired TV’s Cast settings. A missing,
unreadable or unrecognized limit selects 720p. For Full HD, Lumo checks the phone’s hardware encoder and
Android’s upload estimate when available. A 60 fps offer requires the same encoder to support 30 fps.

If the verified receiver explicitly rejects the larger offer, Lumo offers 720p once in the same
session with the original audio choice. Invalid answers, authentication failures and changed targets end
the attempt. If the larger encoder fails to start, the phone tries the default 720p encoder before it
creates a display. Android’s app-sharing grant is used for only one display.

Full HD offers include 720p as a second size. On Android 12 and later, if the receiver allows 720p,
the sender can resize the same virtual display when the phone falls behind. It adjusts density to
keep the page at 1280 × 720 logical pixels. On older Android versions the display keeps its original
size because a change could close the page.

The sender starts at 3 Mbit/s and raises the rate as moving pictures arrive on time. When even the quickest
confirmation takes over 100 ms longer than the recent best, Lumo cuts the rate by 30%. A 60 fps stream can
switch to 30 fps when bandwidth falls or the encoder falls behind. The phone also counts pictures
leaving the encoder, including pictures discarded before transmission. Two consecutive seconds below
20 fps during motion lower the cap one step, from 60 to 30 or from 30 to 15. At 15 fps the sender uses
720p where allowed. A moving stream that produces only unusable pictures for 750 ms also steps
down. Still-picture repeats do not trigger this change. Recovery restores 30 fps at the smaller
size before Full HD. Each step up requires ten calm seconds of advancing receiver confirmations
without discarded pictures.

The sender timestamps video from the display surface and audio from the start of each 20 ms PCM block
on the same monotonic clock. Replacing an encoder keeps that clock running. The encoder can use half
of the 250 ms playout delay, leaving the other half for transmission and decoding. The sender discards
older pictures and their dependents, requests a new key frame and reports an encoder failure if no
usable picture returns within seven seconds. It also discards expired sound packets during a stall.

After 100 outstanding pictures the sender limits video to occasional recovery frames. It leaves enough
room to distinguish the receiver’s eight-bit frame numbers as they wrap. Repeating the last confirmation
keeps a still page connected. If newer frames are pending, only forward progress renews the seven-second
deadline. The sender stops its own session on timeout or encoder failure and reports the reason.

## Page sound

Lumo uses AndroidX WebKit to register a one-way message listener and a document-start script on the saved HTTPS origin. The main document mixes HTML audio and video elements and the output of Web Audio graphs. The script reads samples through an audio worklet. Where a site restricts worklets, it can read an audio track from the same mix. The listener accepts only 20 ms stereo PCM frames at 48 kHz from the active window’s main frame. It sends no replies and exposes no commands or pairing information.

For one 48 kHz Web Audio graph, the worklet runs in the page’s own audio context. This avoids an
extra stream buffer between two contexts. Adding a second graph or an HTML player moves the mix to
a shared 48 kHz context. A worker encodes the samples as Opus. Bounded queues drop stale audio if
the sender falls behind. The sender keeps audio and video on the same clock and sends silence during
gaps. Closing the page invalidates its pending sound.

### Spelunkr playback

Press **OK** to start watching from a muted preview. The main player can play a public MP4 while the browser supplies only silence to Web Audio. In that case the phone can use the soundtrack in the same file.

- For Spelunkr’s anonymous HTTPS requests for public Internet Archive MP4s, Lumo handles the player’s original byte range once. The phone follows only HTTPS redirects for the same file. Other requests stay in the browser. No audio request, alternate address, second download or TV lookup is needed.
- As the browser reads each response, it supplies a bounded window of those bytes in memory to Android’s media extractor. Lumo retains the MP4 index across seeks and discards older playback data first. The window holds up to 24 MiB of file data plus room for the index, with a 40 MiB total file data limit. The extractor has no URL or network connection. It can wait briefly for a missing range, then end that read and continue with bytes already present. Lumo skips encrypted or unsupported tracks.
- The phone matches the main player to that file and reads its time and level while playing. A paused, muted, seeking or stalled player stops the soundtrack. Changing the program clears the old audio buffers. Mono or stereo audio is converted to 48 kHz stereo and sent through the same Opus encoder as other page sound.

The site controls which ranges it loads. Missing data, unsupported playback speeds and some files can leave a silent picture. Returning to the guide can mute the preview.

### Other limits

Protected players, embedded frames and cross-origin media without permission to read audio may be silent. A video-only receiver, an unavailable encoder or missing WebView audio features also gives a silent picture. If Android System WebView cannot mute the page, Lumo asks for an update before loading it.

**Use Android’s display picker (picture only)** is available after a direct connection failure. Android may keep audio on the phone for these presentation displays, so Lumo keeps the page muted. Choose and disconnect this display in Android.

## Verification and limits

- Unit tests cover destination matching, authentication, control messages, track selection, feedback, retransmission, audio buffering, public video request boundaries, seeks, stale clocks and audio conversion.
- On the Android 17 emulator, `TvPageCheck` also exercises a 1080p offer at 60 fps and the switch
  to a 30 fps encoder on the same display. The local receiver checks the page layout, decodes
  changing pictures and checks for matching changes in tone between 600 Hz and 1 kHz. It reports
  decoded picture rates including repeated frames, the longest gap around the switch, key-to-decode
  times and the difference between audio and video presentation timestamps. Each audio frame lasts
  20 ms. These measurements end at the decoder. Run this case alone with `-e check steps`.
- The `-e check stalls` case withholds feedback for three seconds, then checks for a visible response
  to a key press. A ten-second outage must produce a connection message and Stop near the seven-second
  deadline. Late feedback must leave the old session closed. A fresh cast must show new pictures.
- On Android 15, 16 and 17 emulators, [`TvPageCheck`](../app/src/androidTest/java/app/lumoremote/testing/TvPageCheck.kt) uses an isolated receiver to verify the TLS challenge, track negotiation, encrypted packets and H.264 and Opus decoding. It recognizes distinct Web Audio and HTML media tones, verifies silence for muted players, embedded frames and media without cross-origin permission, and repeats with restricted scripts and a video-only receiver. It checks WebView mute state and unchanged phone media volume. A still page stays connected past the feedback timeout and responds to the Right key. Test identities are confined to test source sets.
- An additional Android 17 check streamed a locally generated 720p MP4 with a 1 kHz soundtrack. The receiver decoded the moving picture and its sound with both script policies.
- An earlier loopback test verified H.264 and Opus interoperability with the Open Screen standalone receiver. The automatic page audio path was tested with the Android fixture.
- On a physical Android 17 phone, a temporary test app ran the real Spelunkr player and Lumo’s private display. An in-memory receiver decoded H.264 and Opus from encrypted Cast packets. Checks covered mute, unmute, pause, resume, volume and program changes. A separate local clip alternated 440 Hz and 1,320 Hz tones. Ten seeks across gaps in the buffered data reproduced the expected pitch with the MP4 index at either end of the file.

### Numbered Cast clip

Run `tools/smoke/cast-tv --rehearse` for three isolated Android 17 checks. The test APK hosts a
synthetic receiver with its own short-lived test certificate. The app’s trust roots stay unchanged.
The receiver replies directly to the sender, then broadcasts replies to `*` in a second session.
In a third session it declines Full HD and accepts the 720p retry. All three require a Stop and
a separate status query. The 720p session reports the reduced format and tests cues at that size.

`tools/smoke/cast-tv --rehearse-load` confines one offline run and three competing workers to ten
logical CPUs. The first encoder change must come within four seconds. At least six of the seven
pairs after second three must be present. Sound can lead by up to 60 ms or trail by up to
125 ms, with the signed median within 45 ms of zero. Feedback must resume and Stop must be
confirmed. The sender can stay at a lower picture rate. Without load, the limit after startup
is 80 ms in either direction.

The separately authorized TV operator can use `tools/smoke/cast-tv TV_IPV4` for one idle receiver.
That command accepts one private IPv4 address, limits outbound traffic to that destination and
requires the production TLS and signed Cast challenge checks. It tests mirroring directly.
Pairing, discovery and automatic hardware selection are outside this diagnostic.

`tools/smoke/cast-tv --port TV_IPV4` negotiates 720p30 and stereo Opus twice on one authenticated
connection. Each pass checks for an idle receiver, launches a fresh mirror, prints the negotiated
`udpPort`, sends Stop and verifies a fresh status before continuing. It opens no window, creates
no display and sends no UDP. Both passes share a 20-second limit after emulator setup.
`tools/smoke/cast-tv --port --rehearse` exercises both launches offline with different ports.

For a short baseline check, `tools/smoke/cast-tv --plain TV_IPV4` sends one 720p30 H.264 Baseline
3.1 offer at 3 Mbit/s with stereo Opus. It requests no receiver event logs and forwards feedback
without an artificial gap. It runs the same numbered clip for 15 seconds, stops the session and
confirms the result with a fresh receiver status. Both tracks must receive a confirmation.
This option exists only in the test APK. The same authorization requirements apply.

Run `tools/smoke/cast-tv --plain --rehearse-path` offline. The Android control fixture checks the
single offer, absence of event log requests and Stop. The separate namespace receives actual media
datagrams and returns confirmations over the isolated path described below. It checks delivery
and framing. It does not decode the pictures or measure playback.

The build and emulator startup precede a 40-second stream. A numbered 1080p picture flashes
alongside an 80 ms, 600 Hz tone at −30 dBFS every five seconds. The check leaves TV volume and mute
alone. It withholds feedback between seconds three and six to exercise the switch from the 60 fps
limit to 30 and back. The actual picture rate depends on the emulator and receiver.

- `sentV` and `sentA` count frames in three-second intervals. `ackChanges` counts changes in
  acknowledgments. Neither value measures display rate.
- `encoderSequenceMs` marks changes of H.264 sequence parameters. The first sequence is 0.
  A return to 0 after sequence 1 confirms a round trip.
- Optional [receiver events](https://chromium.googlesource.com/openscreen/+/refs/heads/main/cast/protocol/streaming_session_protocol.md)
  provide decoding and playout rates, gaps and timing relative to the receiver’s schedule.
  Missing receiver measurements are labeled `absent`.
- Each cue reports the first audible 20 ms packet, the matching flash and audio minus video in ms.
  Positive means sound came later. `PTS` uses sender RTP timestamps. `PLAYED_OUT` requires the
  receiver to report both events. Neither measures the physical panel or speakers.
- Each decoded Opus block keeps the timestamp of its input packet. A decoder may advance its own
  clock by 20 ms per packet and lose gaps in the transmitted timeline. `maxDecoderClockErrorMs`
  reports the largest discrepancy. After Stop, the test decodes a short copy of the first burst
  twice, inserting a 4,800-tick RTP gap before the second copy’s tone. `measuredShiftMs` must be
  100. The calibration never reaches the TV or changes the original cue results.

The app and the check match a launch reply to a fresh request ID on the authenticated connection,
whether the reply is directed or broadcast. They keep the accepted session ID in memory. After
Stop they send a fresh `GET_STATUS` to check that the original session has gone. A replacement
session is left alone. Only the diagnostic saves a temporary recovery record in the disposable
emulator. Failure to write that record still leaves the live connection able to send Stop.

The command supervises cancellation separately from its caller and measures the synthetic stream in memory.
If the sender dies, cleanup checks the saved session ID before attempting Stop. Loss of power,
loss of connectivity or a missing launch reply can prevent confirmation. Check `stopped=yes`.
The emulator and its temporary files are removed when the command exits.

### Isolated UDP path check

Run `tools/smoke/cast-tv --rehearse-path` to include the Android 17 emulator’s NAT, the same
private firewall rules and pasta. A virtual Ethernet pair connects pasta to a synthetic receiver
in another namespace. There is no physical network interface or route to a real device.

The fixture receives seven 1,200-byte RTP packets. Four confirmations come from its advertised
port and three from a second port. Three replies contain a second RTCP block that brings the
datagram to 1,200 bytes. The sender must accept all four matching confirmations and none from
the other port. A separate datagram to a closed endpoint on the fixture tests ICMP visibility.

- `cable` counts datagrams at the virtual link. Only this rehearsal has access to that link.
- `rules` counts UDP packets in the sender namespace before and after the existing input rule.
  It also counts ICMP port-unreachable replies that reach that namespace.
- `udpSent`, `exactPeer` and `wrongPort` count datagrams at the Android relay. `rtcpKnown`
  and `rtcpUnknown` count individual RTCP blocks, including withheld replies. A shape such as
  `pt204f0b1180` gives packet type, format and byte length. The report includes no payload,
  address or stream ID. The report classifies the negotiated port as inside 32768 to 61000 or
  outside. Only `--port` and `--plain` also print the number.
- `firstVideoAckMs` and `firstAudioAckMs` measure the first advancing confirmation for each track
  at the relay, in milliseconds since the first RTP packet on either track. A value of −1 means
  none. `senderVideoReadyMs` includes encoder startup up to the sender’s first video confirmation.
  A zero ICMP count at the sender cannot establish that the receiver sent no refusal.

The first authorized real receiver check passed authentication, launch and video negotiation.
It ended before the clip started and did not confirm Stop. An offline broadcast launch reply
reproduced the failure. After the ownership fix, a second real receiver check negotiated 1080p60
and confirmed Stop. The sender timed out waiting for video confirmation. A subsequent 720p30
check sent 428 datagrams. The TV firewall dropped all 428 because the receiver had chosen a port
outside the allowed range. Playback, timing and recovery on this configuration remain unverified.

### Physical receiver test

On December 20, 2026, an Android 17 phone running the debug build sent a test page to the
M60-D1’s built-in Cast receiver with a linked soundbar. The receiver accepted the Opus audio
track and acknowledged the video. Lumo’s WebView was muted on the phone.

The page generated eight tones paired with color changes. A temporary test package used the
phone’s rear camera to measure average color and its microphone to measure tone levels. The
camera matched the color sequence and the microphone detected all eight tones in order.
The test saved no photos or audio recordings. Lumo itself has no camera or microphone permission.

The sound appeared to follow the picture by roughly a quarter second. The measurement includes
the phone’s camera and microphone processing delays, so the exact playback offset is unknown.
The check covered the direct website Cast path with a controlled page. It does not establish
lip sync for streaming sites, sound through the TV’s internal speakers or playback on other models.
