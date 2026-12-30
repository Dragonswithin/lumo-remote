/**
 * Checks a full-size Cast offer, a new H.264 sequence and the lower picture rate after delayed feedback.
 * The instrumentation thread decodes both tracks in memory. Only UI operations touch the main thread.
 * No device control or storage. A page reload, missing Web Audio or a missing transition fails the test.
 */
package app.lumoremote.testing

import android.app.Activity
import android.view.Display
import android.webkit.WebResourceResponse
import app.lumoremote.CastVideo
import app.lumoremote.CustomShortcut
import app.lumoremote.ShortcutList
import app.lumoremote.TvPage
import app.lumoremote.TvPageDisplay

internal class CastStepCheck(private val activity: Activity, private val ui: (() -> Unit) -> Unit) {
    private enum class Step { OPENING, LAID_OUT, HELD_BACK, SLOWER, DONE }

    private lateinit var tv: TvPageDisplay
    private var step = Step.OPENING
    private val audio = CastAudioCheck()
    private var before = 0
    private var during = 0
    private var firstPts = -1L
    private var slowerPts = -1L
    private var lastPts = -1L
    private var beforePictures = 0
    private var slowerPictures = 0
    private var luma = 0
    private var first = byteArrayOf()
    private val after get() = audio.webAudioFrames - before - during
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
                if (firstPts < 0) firstPts = pts
                lastPts = pts
                // Another picture rate comes from another encoder, which describes its stream anew.
                if (key) parameters(bytes).let {
                    if (first.isEmpty()) first = it
                    if (slowerPts < 0 && !it.contentEquals(first)) {
                        check(step == Step.HELD_BACK) { "Encoder changed before delayed feedback" }
                        during = audio.webAudioFrames - before
                        check(during > 0) { "No decoded Web Audio during delayed feedback" }
                        slowerPts = pts
                        step = Step.SLOWER
                        ui { tv.key("right") }
                    }
                }
                if (slowerPts < 0) beforePictures++ else slowerPictures++
                video.decode(decoder, bytes, pts) {
                    luma = it
                    seen()
                }
                step == Step.DONE
            }
            check(step == Step.DONE) { "No decoded page response at the lower rate" }
            // A busy emulator can draw fewer than the offered 60 fps. Verify the replacement stream
            // against its 30 fps ceiling over two seconds, allowing the sender's 250 ms timestamp window.
            val limit = CastVideo.FULL_30.fps
            check(slowerPictures - 1 <= (elapsed + 250_000L) * limit / 1_000_000L + 1) {
                "Replacement exceeded $limit fps with $slowerPictures pictures in ${elapsed / 1000} ms"
            }
            return "1080p offer ${video.fps} fps, $beforePictures pictures in ${(slowerPts - firstPts) / 1000} ms, " +
                "new sequence at $limit fps cap, $slowerPictures pictures in ${elapsed / 1000} ms, " +
                "600 Hz Opus frames before/during/after feedback delay $before/$during/$after"
        } catch (error: Exception) {
            throw IllegalStateException(
                "Stopped at $step, luma $luma, pictures $beforePictures/$slowerPictures, " +
                    "600 Hz frames $before/$during/$after, last video timestamp $lastPts us", error,
            )
        } finally {
            ui { if (::tv.isInitialized) tv.dismiss() }
            audio.close()
            decoder.release()
        }
    }

    /** Each press darkens the page once more, so one that was loaded again would show the wrong shade. */
    private fun seen() {
        when (step) {
            Step.OPENING -> if (luma in 210..230) {
                var ready = false
                ui { ready = tv.ready }
                if (ready) {
                    step = Step.LAID_OUT
                    ui { tv.key("right") }
                }
            }
            Step.LAID_OUT -> if (luma in 130..150 && audio.webAudioFrames >= 8) {
                before = audio.webAudioFrames
                step = Step.HELD_BACK
            }
            Step.SLOWER -> if (luma in 45..70 && elapsed >= 2_000_000L && slowerPictures >= 8) {
                check(after >= 10) { "Web Audio did not continue after the new video sequence" }
                ui { tv.checkMuted(withAudio = true) }
                step = Step.DONE
            }
            else -> Unit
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
                const shades = ['#909090', '#303030'];
                document.addEventListener('keydown', event => {
                    if (event.key !== 'ArrowRight') return;
                    const fits = innerWidth === 1280 && innerHeight === 720;
                    document.documentElement.style.background = fits ? shades.shift() : '#ffffff';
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
