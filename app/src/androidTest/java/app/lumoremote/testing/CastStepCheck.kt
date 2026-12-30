/**
 * Checks a full-size Cast offer, a new H.264 sequence and the lower picture rate after delayed feedback.
 * The instrumentation thread measures decoded picture rates, gaps and paired shade and tone changes
 * in memory. Only UI operations touch the main thread. These timings end at the emulator decoders.
 * No device control or storage. A page reload, missing Web Audio or a missing transition fails the test.
 */
package app.lumoremote.testing

import android.app.Activity
import android.os.SystemClock
import android.view.Display
import android.webkit.WebResourceResponse
import app.lumoremote.CastVideo
import app.lumoremote.CustomShortcut
import app.lumoremote.ShortcutList
import app.lumoremote.TvPage
import app.lumoremote.TvPageDisplay
import java.util.Locale

internal class CastStepCheck(private val activity: Activity, private val ui: (() -> Unit) -> Unit) {
    private enum class Step { OPENING, FIRST_KEY, HELD_BACK, REPLACED, SECOND_KEY, DONE }

    /** Both decoder output timestamps are measured from the same media start. Wall times include UI work. */
    private class Cue(private val frequency: Int) {
        var pressedAt = -1L
        private var pictureAt = -1L
        private var audioAt = -1L
        private var videoPts = -1L
        private var audioPts = -1L
        val visible get() = pictureAt >= 0
        val complete get() = audioAt >= 0 && visible

        fun heard(hz: Int, pts: Long) {
            if (pressedAt >= 0 && audioAt < 0 && frequency == hz) {
                audioAt = SystemClock.elapsedRealtime()
                audioPts = pts
            }
        }

        fun seen(now: Long, pts: Long) {
            if (pictureAt < 0) {
                pictureAt = now
                videoPts = pts
            }
        }

        fun report() = "$frequency Hz, key to picture/audio ${pictureAt - pressedAt}/${audioAt - pressedAt} ms, " +
            "video/audio PTS ${videoPts / 1000}/${audioPts / 1000} ms, audio minus video " +
            "${(audioPts - videoPts) / 1000} ms"
    }

    /** Decoded pictures include repeats. Exclude startup and the encoder change from both windows. */
    private class Window {
        private var pictures = 0
        private var start = 0L
        private var end = 0L
        val ready get() = end - start >= 2_000_000L

        fun add(pts: Long) {
            if (pictures++ == 0) start = pts
            end = pts
        }

        fun report(): String {
            val fps = (pictures - 1) * 1_000_000.0 / (end - start)
            return String.format(Locale.ROOT, "%.1f fps (%d pictures in %d ms)", fps, pictures, (end - start) / 1000)
        }
    }

    private lateinit var tv: TvPageDisplay
    private var step = Step.OPENING
    private val firstCue = Cue(1000)
    private val secondCue = Cue(600)
    private val audio = CastAudioCheck { hz, pts ->
        firstCue.heard(hz, pts)
        secondCue.heard(hz, pts)
    }
    private val initial = Window()
    private val replacement = Window()
    private var lastImage = 0L
    private var longestGap = 0L
    private var before = 0
    private var during = 0
    private var slowerPts = -1L
    private var lastPts = -1L
    private var beforePictures = 0
    private var slowerPictures = 0
    private var luma = 0
    private var first = byteArrayOf()
    private val after get() = audio.toneFrames - before - during
    private val elapsed get() = lastPts - slowerPts

    fun run(): String {
        val video = CastVideo.FULL_60
        val decoder = video.softwareDecoder()
        try {
            audio.start()
            CastReceiverCheck(activity.applicationContext, audio, video) { if (step == Step.HELD_BACK) 300 else 0 }.run(
                ::open,
                { track ->
                    ui {
                        val link = CustomShortcut("site", "Example", "https://fixture.invalid/page", "cast")
                        tv.open(TvPage.from(ShortcutList(emptyList(), listOf(link)), link.id), checkNotNull(track))
                        tv.checkMuted(withAudio = true)
                    }
                },
            ) { bytes, key, pts ->
                lastPts = pts
                // Another picture rate comes from another encoder, which describes its stream anew.
                if (key) parameters(bytes).let {
                    if (first.isEmpty()) first = it
                    if (slowerPts < 0 && !it.contentEquals(first)) {
                        check(step == Step.HELD_BACK) { "Encoder changed before delayed feedback" }
                        during = audio.toneFrames - before
                        check(during > 0) { "No decoded Web Audio during delayed feedback" }
                        slowerPts = pts
                        step = Step.REPLACED
                    }
                }
                if (slowerPts < 0) beforePictures++ else slowerPictures++
                video.decode(decoder, bytes, pts, inspect = ::seen)
                step == Step.DONE
            }
            check(step == Step.DONE) { "No decoded page response at the lower rate" }
            // A busy emulator can draw fewer than the offered 60 fps. Verify the replacement stream
            // against its 30 fps ceiling over two seconds, allowing the sender's 250 ms timestamp window.
            val limit = CastVideo.FULL_30.fps
            check(slowerPictures - 1 <= (elapsed + 250_000L) * limit / 1_000_000L + 1) {
                "Replacement exceeded $limit fps with $slowerPictures pictures in ${elapsed / 1000} ms"
            }
            return "1080p decoded at ${video.fps}/$limit fps caps, ${initial.report()} then ${replacement.report()}. " +
                "Maximum decoder gap across switch $longestGap ms, shade retained. " +
                "${firstCue.report()}. ${secondCue.report()}. " +
                "Opus tone frames before/during/after feedback delay $before/$during/$after"
        } catch (error: Exception) {
            throw IllegalStateException(
                "Stopped at $step, luma $luma, pictures $beforePictures/$slowerPictures, " +
                    "tone frames $before/$during/$after, last video timestamp $lastPts us", error,
            )
        } finally {
            ui { if (::tv.isInitialized) tv.dismiss() }
            audio.close()
            decoder.release()
        }
    }

    private fun press(cue: Cue) = ui {
        cue.pressedAt = SystemClock.elapsedRealtime()
        tv.key("right")
    }

    /** The replacement must first show the old shade. Only a new press should change it. */
    private fun seen(shade: Int, pts: Long) {
        val now = SystemClock.elapsedRealtime()
        luma = shade
        if (step == Step.HELD_BACK || step == Step.REPLACED || step == Step.SECOND_KEY && !secondCue.visible) {
            longestGap = maxOf(longestGap, now - lastImage)
        }
        lastImage = now
        when (step) {
            Step.OPENING -> if (luma in 210..230 && audio.toneFrames >= 12) {
                var ready = false
                ui { ready = tv.ready }
                if (ready) {
                    step = Step.FIRST_KEY
                    press(firstCue)
                }
            }
            Step.FIRST_KEY -> if (luma in 130..150) {
                firstCue.seen(now, pts)
                initial.add(pts)
                if (initial.ready && firstCue.complete) {
                    before = audio.toneFrames
                    step = Step.HELD_BACK
                }
            }
            Step.HELD_BACK, Step.REPLACED -> {
                check(luma in 130..150) { "Lost page shade during encoder change" }
                if (step == Step.REPLACED && pts >= slowerPts) {
                    step = Step.SECOND_KEY
                    press(secondCue)
                }
            }
            Step.SECOND_KEY -> {
                check(luma in 45..70 || !secondCue.visible && luma in 130..150) {
                    "Unexpected shade after encoder change"
                }
                if (luma in 45..70) {
                    secondCue.seen(now, pts)
                    replacement.add(pts)
                    if (replacement.ready && secondCue.complete && slowerPictures >= 8) {
                        check(after >= 10) { "Web Audio did not continue after the new video sequence" }
                        ui { tv.checkMuted(withAudio = true) }
                        step = Step.DONE
                    }
                }
            }
            Step.DONE -> Unit
        }
    }

    private fun open(display: Display) = ui {
        tv = TvPageDisplay(activity, display) {
            val html = """
                <!doctype html><meta name="viewport" content="width=device-width"><style>
                html {background:#f0f0f0}
                div {width:10px;height:10px;background:#00f;animation:move 1s infinite}
                @keyframes move {from{transform:translateX(0)}to{transform:translateX(100px)}}
                </style><div></div>
                <script>
                const ctx = new AudioContext();
                const tone = ctx.createOscillator();
                tone.frequency.value = 600;
                tone.connect(ctx.destination);
                tone.start();
                const cues = [['#909090', 1000], ['#303030', 600]];
                document.addEventListener('keydown', event => {
                    if (event.key !== 'ArrowRight') return;
                    const fits = innerWidth === 1280 && innerHeight === 720;
                    const [shade, frequency] = cues.shift();
                    document.documentElement.style.background = fits ? shade : '#ffffff';
                    tone.frequency.value = frequency;
                });
                </script>
            """.trimIndent()
            WebResourceResponse("text/html", "UTF-8", html.byteInputStream())
        }
        tv.show()
    }

    /** The sequence parameter set, up to the next start code. */
    private fun parameters(sample: ByteArray): ByteArray {
        fun start(from: Int) = (from until sample.size - 3).first {
            sample[it].toInt() == 0 && sample[it + 1].toInt() == 0 && sample[it + 2].toInt() == 1
        } + 3
        var at = start(0)
        while (sample[at].toInt() and 31 != 7) at = start(at)
        return sample.copyOfRange(at, start(at) - 3)
    }
}
