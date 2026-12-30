# Google Cast implementation and test notes

[Using Cast in Lumo](casting.md) · [Developer guide](development.md) · [SmartCast API](smartcast.md)

Lumo has two video sources. A website runs on a private Android display inside Lumo.
For app sharing, Android grants access to one app picked by the user. Both paths verify the
receiver on the selected TV. The two sources have separate audio permissions.

## Android app sharing

**Cast an app** is a per-TV button. Each share needs a fresh [Android app picker](https://developer.android.com/reference/android/media/projection/MediaProjectionConfig.Builder)
grant. Lumo allows only the single-app source. It starts a media projection foreground service
after consent and verifies the chosen receiver on the home network. Android supplies that app’s
picture. There is no shared screen, app inventory, file, external streaming server or recording.

When sound is offered Lumo displays this notice before Android’s prompt.

> The TV plays all music, video and game sound from your phone while you share.

The first opt-in requests `RECORD_AUDIO` for [playback capture](https://developer.android.com/media/platform/av-capture).
Lumo sets [setAudioRequested](https://developer.android.com/reference/android/media/projection/MediaProjectionConfig.Builder#setAudioRequested(boolean))
on the same single-app picker. Declining either sound choice keeps the picture working and
disables further offers until the viewer enables them in Settings. Losing permission also disables
offers. Lumo stores the preference on the phone and retains no projection grant after the share.

### Which audio reaches the TV

The old website experiment (`9136a37`) used Lumo’s own UID. Direct page sound replaced it in
`92b94e1`. The Android [single-app picker](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android17-release/packages/SystemUI/src/com/android/systemui/mediaprojection/appselector/MediaProjectionAppSelectorActivity.kt#270)
does not return the selected app’s UID. In an Android 17 emulator two apps playing simultaneously
were audible after choosing only one picture. Requesting audio in the picker did not narrow the
mix. An app that started after consent was also audible.

When a receiver accepts Opus and confirms video, Lumo opens an AudioRecord with the projection’s
playback capture configuration. The only included usages are `USAGE_MEDIA` and `USAGE_GAME`.
This includes eligible players in other apps in the same Android profile. Calls, notifications,
unknown usage and microphone input are excluded. Capture respects app opt-outs. Silence alone
cannot distinguish an opt-out from a paused player, so Lumo explains that limit once before sharing.
The phone keeps playing. Changing its global volume would be unsafe because Android can
[kill the process](https://developer.android.com/guide/components/activities/process-lifecycle)
before Lumo restores the previous setting.

The capture worker supplies 20 ms stereo frames at 48 kHz to the same Opus encoder as website
casting. A receiver with no audio track, missing audio permission at startup or a capture error
leaves the picture running. Lumo shows the share status in its panel and foreground notification.
Android shows its own projection indicator. Stop closes capture and releases the projection.

During capture Lumo rechecks permission every 250 ms. Revoking permission can also cause
[Android to terminate the process](https://developer.android.com/reference/android/app/ApplicationExitInfo#REASON_PERMISSION_CHANGE).
That [ends the projection](https://developer.android.com/media/grow/media-projection#resource-recovery)
and prevents Lumo from sending Stop. The receiver must handle loss of the sender. A killed
service cannot restart with the old grant.

Run `tools/smoke/cast-tv --rehearse-sound` for the offline Android 17 check. The disposable build
hosts Lumo’s actual sound notice, permission flow, Android picker and foreground service. A second
APK runs the local receiver so it can observe a sender process dying. The paired TV lookup alone
is replaced in the scratch build. The receiver supplies its temporary public certificate through
a signature-protected provider. No test endpoint or test certificate ships in the app.

Four fixture apps play media (440 Hz), game audio (1 kHz), a notification (1.6 kHz) and media that
refuses capture (2.1 kHz). The check selects the first app, verifies all four playback heads advance
and measures the decoded Opus levels. It checks the offered tracks and changing video, including
after permission denial. Stop requires a fresh receiver status. The abrupt disconnect case requires
the receiver to observe the connection close without Stop. Both require 750 ms without further media
after a short drain interval. The fixture models an idle receiver. Only the TV can verify returning
to a physical input.

On the Android 17 emulator the first share showed the notice before Android requested permission.
After approval both allowed tones were present for all six one-second windows. Each settled at
−18 dBFS. The notification and opted-out tones stayed below −88 dBFS. On a second share, revoking
permission killed the sender. The receiver observed a disconnect without Stop and the restarted
sender showed no active share.

On a fresh start, denial produced picture only. The next share skipped both sound prompts. Only
an explicit request in Settings asked again. After permanent denial the switch led to Android’s
app settings. Website casting runs in a separate test with recording permission denied.

### Release checklist for Cast

- In Play Console, review the [foreground service declaration](https://support.google.com/googleplay/android-developer/answer/13392821)
  for `mediaProjection`. Describe sharing one app while it is in front, why the stream must run
  immediately and what the viewer loses if interrupted. Show selection, consent, the ongoing
  notification and Stop in the demo.
- Review [Data safety](https://support.google.com/googleplay/android-developer/answer/10787469)
  for video, app playback audio and supported website audio sent directly to the chosen TV. Record the purpose,
  encryption, recipients and temporary memory use. Verify the conditions for end-to-end encryption
  and user-initiated transfers separately before claiming an exception.
- Update the published [privacy policy](../PRIVACY.md), site and listing together at release.
  Explain app playback audio separately from website sound. Explain who can see or hear
  the cast, that Lumo saves no recording, what website data can persist, and how to stop.
- Review [disclosure and consent](https://support.google.com/googleplay/android-developer/answer/10144311)
  for `RECORD_AUDIO` before publication. Show the all-app media and game notice, permission denial,
  picture-only fallback, stop controls and local-only processing. State that Lumo never opens
  microphone input, changes phone volume or saves the stream. Keep the published policy and
  store description in sync with the in-app notice.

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
on the same monotonic clock. Replacing an encoder keeps that clock running. Lumo asks for
[one frame of latency](https://developer.android.com/reference/android/media/MediaFormat#KEY_LATENCY)
and retries without the hint if the encoder rejects it. Normally half the 250 ms playout delay is
reserved for transmission and decoding. A late picture and its dependents are discarded until a
new key frame arrives. Expired sound packets are also discarded during a stall.

Each second of consistently late output adds 25 ms to the encoder allowance, up to 200 ms. For
longer delays the sender shifts video timestamps by the common excess over 175 ms. This trades
some sync accuracy for a moving picture. Timely pictures restore the original capture clock.

A still page may run out of repeated pictures before a requested key frame arrives. After 500 ms
without output while waiting for a key frame, Lumo attaches a fresh encoder surface to the same
display once to request a redraw. Seven seconds without advancing encoder output during recovery
ends the cast. A healthy still page needs no redraw. The TV timeout starts with the first sent
picture.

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
  20 ms. These measurements end at the decoder. Run this case with `tools/smoke/cast-tv --rehearse-steps`.
  The rate test and the normal clip rehearsal need a quiet machine. They refuse to start if the
  one-minute load exceeds seven eighths of the available threads (28 on a 32-thread host). Otherwise
  the phone may lower the rate before the receiver introduces its deliberate delay.
- Android 17, 60 fps cap, encoder median/p95 in ms and decoded fps before/after the switch, one-minute host load in parentheses. First boot e7425bc 22.8/39.5, 51.1→30.0 (33.60–35.33), 9bea763 41.9/140.3, early switch after 134 pictures (36.63–37.47). Fresh boot 9bea763 20.0/36.7, 53.6→30.2 (19.18–20.37), e7425bc 21.0/115.1, 44.4→30.0 (23.65–24.48). All used c2.android.avc.encoder, which accepted a one-frame latency request without reporting the effective value. The 80 ms sync target remains open for a physical phone.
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

The separate `tools/smoke/cast-tv --vanish --rehearse` check runs a second app as a lab
receiver. After both tracks receive acknowledgments the sender kills its own process halfway
through the short clip. No Stop, Cast close or TLS shutdown is sent. The receiver must have
decoded changing pictures and audio, then observed disconnection and a quiet media socket.
Success prints only the UTC time of disappearance. A missing timestamp means the check failed.

Only the TV operator may run `tools/smoke/cast-tv --vanish TV_IPV4` on a separately authorized
physical TV. Observe whether it returns to the earlier input within about ten seconds of that
time. The lab receiver can verify that the stream ends. It has no physical input to switch back to.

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
Outside the explicit `--vanish` test, cleanup checks the saved session ID before attempting Stop. Loss of power,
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
outside the allowed range. The separate control-only check then launched twice and negotiated
UDP port 10008 both times. This port is outside 32768 to 61000. Casting with this version has
yet to be verified on a real TV. The earlier phone test below used a previous build.

In the Android 17 software-encoder stress run, three competing workers shared ten logical CPUs.
The sender stepped from 1080p60 to 1080p30 after 1.46 s and to 720p15 after 3.46 s. It recovered
feedback at 6.03 s and confirmed Stop after 40 seconds. It measured the 100 ms calibration gap
correctly. Six of seven pairs after second three were detected. Audio minus video was +40.8,
−85.0, +15.0, −3.3, −73.8 and +38.1 ms, with a signed median of +5.85 ms. Two pairs exceeded
the 60 ms early limit, so the load case remains open. The detector missed the tone near second
11. It needs two full 600 Hz blocks without intervening silence and searches for flashes near
detected tones. These totals cannot identify the cause of the missing pair. The offsets are RTP
times measured in the sender, without the physical panel or speakers.

#### Before repeating the stress check

This is one observation with six paired samples. The sign and the relative RTP shift
are supported by the 100 ms control. The detector reports the start of the first
audible 20 ms packet. Sound can begin later within that packet. It pairs that time
with the first decoded bright frame. At 15 fps even adjacent frames are about
67 ms apart, and a skipped frame widens that gap. The reported −85.0 and −73.8 ms
therefore describe the transmitted packet and frame times, with limited precision
for what a listener would hear. Neither the median nor the calibration explains
which stage introduced the difference. For second 11 the old record establishes
only a missing detection. It contains no packet peaks or independent flash check
that could distinguish silence, partial delivery and a missed detection.

#### Offline repeat and controls

On the next 40 s Android 17 run the original check failed with
`missing or mistimed load cues`. The one-minute host load rose from 31.3 to 41.2
on 32 threads. The first step down took 4.204 s. The virtual receiver got 533
pictures and 1,958 Opus packets. Feedback resumed at 6.10 s and Stop was confirmed.
The check measured the 100 ms calibration correctly. Seven tones and five flashes
gave only five pairs after startup, at −25.7, −63.6, +58.6, −6.5 and +43.1 ms.
The first matched pair was at 7.24 s. The original method again left missing
picture and sound evidence ambiguous.

`tools/smoke/cast-tv --rehearse-load` now also reports eight windows after Stop.
Their labels follow the animation's seconds 1, 6, 11, …, 36. The median phase of
detected bursts on the five-second cadence accounts for delayed WebView startup.
Without any detected tones the check uses the nominal schedule. It inspects
video within one second of each slot even when its tone is absent.

- `n` and `gapUs` give the decoded audio block count and largest interval between
  packet starts. `peak` is the maximum absolute left-channel sample. `full` counts
  blocks with 11–13 rising crossings. `shape` shows up to 16 blocks between the
  first and last signal, using t for a full block, p for other audible blocks and
  q for intervening quiet.
- `toneUs` is the packet time used in the existing score. `riseUs` is the first
  sample over the threshold. `darkUs` and `flashUs` bound the observed picture
  change. A missing measurement is −1. The original pass limits still apply.
- The test replays statistics from decoded strong and quiet blocks in memory.
  Advancing audio by 4,080 or 3,542 ticks at 48 kHz must fail the early limit.
  With only the middle of three strong blocks silenced, the two remaining
  blocks no longer qualify as one burst. The control picture stays present.
  These deliberately altered copies never enter the reported pairs.

Two manual-clock JVM tests isolate possible causes. At 15 fps a partial audio
packet followed by a wait for the next picture can give −85.0 and −73.8 ms
even when the cues start in one animation callback. With a faster redraw both
examples pass. In the sender queue a drain 100 ms after an 80 ms burst starts
retains two of four blocks. Waiting 120 ms leaves only one and loses the
detection. These are controlled examples. The original run cannot establish
that either mechanism occurred. No sender timing or thresholds were changed.

#### Second repeat with per-cue evidence

The instrumented 40 s rehearsal also failed with `missing or mistimed load cues`
at `CastTvCheck.kt:168`. Testing stopped after these two failures. On the same
Android 17 emulator setup the one-minute host load went from 27.7 to 52.9.
The first step took 4.500 s against a 4 s limit, and 720p began at 6.621 s.
The virtual receiver counted 336 pictures and 1,959 Opus packets. Feedback
resumed at 6.096 s and Stop was confirmed. The decoder's output clock departed
from the packet times by as much as 680 ms. The RTP calibration found 100 ms,
and the two negative controls returned −85.000 and −73.792 ms. The split
control had a flash and no qualifying tone.

Each row uses the clip's scheduled second. Times are **sender RTP milliseconds**
after the stream began. A dash means no matching detection within that window.

| Cue | Peak | Shape | Burst start packet | First sample over 550 | Last dark before flash | Flash | Audio minus video |
| ---: | ---: | --- | ---: | ---: | ---: | ---: | ---: |
| 1 | 1048 | ttttp | 2960 | 2961.2 | — | — | — |
| 6 | 1061 | ptttp | 8040 | 8049.2 | — | — | — |
| 11 | 775 | p | — | 13122.6 | — | — | — |
| 16 | 1104 | ptttp | 18080 | 18081.7 | — | — | — |
| 21 | 1124 | pptttp | 23000 | 23015.9 | 22969.0 | 23038.5 | −38.5 |
| 26 | 535 | none | — | — | 27964.6 | 28033.1 | — |
| 31 | 1053 | ptttp | 32900 | 32917.2 | 32914.3 | 32963.6 | −63.6 |
| 36 | 1054 | ptttp | 38000 | 38002.5 | 37954.4 | 38028.1 | −28.1 |

Every window contained 101 decoded audio blocks spaced 20 ms apart. At cue 11
only one partial block crossed the threshold. At cue 26 the flash was present
and no sample crossed it. A continuous stream can include replacement silence,
so these observations do not locate a loss before encoding. The early score at
cue 31 includes 17.2 ms before the first sample over threshold. That sample led
the first bright frame by 46.4 ms. The packet score still fails. Only three of
seven pairs after startup were present, below the minimum of six. Neither the
emulated receiver nor the synthetic controls establish physical TV sync.

### Physical receiver test

On December 20, 2026, an Android 17 phone running the debug build sent a test page to the
M60-D1’s built-in Cast receiver with a linked soundbar. The receiver accepted the Opus audio
track and acknowledged the video. Lumo’s WebView was muted on the phone.

The page generated eight tones paired with color changes. A temporary test package used the
phone’s rear camera to measure average color and its microphone to measure tone levels. The
camera matched the color sequence and the microphone detected all eight tones in order.
The test saved no photos or audio recordings. That build had neither permission.

The sound appeared to follow the picture by roughly a quarter second. The measurement includes
the phone’s camera and microphone processing delays, so the exact playback offset is unknown.
The check covered the direct website Cast path with a controlled page. It does not establish
lip sync for streaming sites, sound through the TV’s internal speakers or playback on other models.
