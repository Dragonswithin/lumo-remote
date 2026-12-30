/**
 * Exercises lost Cast video confirmations with an emulator-local receiver. The instrumentation
 * thread times the outage, decodes pictures and waits for Stop. Main handles only the private page.
 * No saved state or external devices. Wrong recovery, guidance, timing or session ownership fails it.
 */
package app.lumoremote.testing

import android.app.Activity
import android.os.SystemClock
import android.view.Display
import android.webkit.WebResourceResponse
import app.lumoremote.CastVideo
import app.lumoremote.CustomShortcut
import app.lumoremote.GuidedFailure
import app.lumoremote.R
import app.lumoremote.ShortcutList
import app.lumoremote.TvPage
import app.lumoremote.TvPageDisplay
import app.lumoremote.userMessage

internal class CastStallCheck(private val activity: Activity, private val ui: (() -> Unit) -> Unit) {
    fun run(): String {
        val short = Trial(3000).run()
        val long = Trial(10_000).run()
        val fresh = Trial(0).run()
        return "$short. $long $fresh"
    }

    private inner class Trial(private val silence: Long) {
        private lateinit var tv: TvPageDisplay
        private var lastAck = 0L
        private var started = 0L
        private var restored = 0L
        private var stopped = 0L
        private var dropped = 0
        private var pressed = false
        private var changed = 0

        fun run(): String {
            val receiver = CastReceiverCheck(
                activity.applicationContext, null, dropVideoFeedback = ::drop, onStop = ::stop,
            )
            val decoder = CastVideo.HD.softwareDecoder()
            try {
                val error = runCatching {
                    receiver.run(
                        ::open,
                        { track ->
                            check(track == null)
                            ui {
                                val link = CustomShortcut("site", "Example", "https://fixture.invalid/page", "cast")
                                tv.open(TvPage.from(ShortcutList(emptyList(), listOf(link)), link.id))
                                tv.checkMuted(withAudio = false)
                            }
                        },
                    ) { bytes, _, pts ->
                        CastVideo.HD.decode(decoder, bytes, pts) { luma, _ -> seen(luma) }
                        changed >= 3
                    }
                }.exceptionOrNull()
                if (silence == 10_000L) {
                    check(error is GuidedFailure && error.reason.id == R.string.cast_lost) {
                        "Missing connection guidance after ten seconds without feedback"
                    }
                    // A failed Stop check or control session must never be hidden by the expected media error.
                    if (error.suppressed.isNotEmpty()) throw error
                    check(stopped > 0 && restored - started >= silence && dropped > 0) {
                        "Did not deliver late feedback to a stopped session"
                    }
                    val message = error.userMessage().resolve(activity.resources)
                    return "10 s outage, Stop after ${stopped - started} ms, late feedback ignored. $message"
                }
                if (error != null) throw error
                check(stopped > 0 && changed >= 3) { "No new decoded pictures after feedback returned" }
                if (silence == 0L) return "Fresh session decoded $changed changed pictures"
                check(dropped > 0 && restored - started >= silence)
                return "Feedback resumed after ${restored - started} ms, $changed changed pictures in the same session"
            } catch (failure: Exception) {
                throw IllegalStateException(
                    "Outage ${silence} ms, withheld $dropped replies, received $changed changed pictures, " +
                        "Stop after ${stopped - started} ms", failure,
                )
            } finally {
                ui { if (::tv.isInitialized) tv.dismiss() }
                decoder.release()
            }
        }

        // Measure from the last reply the sender could receive, including replies to idle reports.
        private fun drop(): Boolean {
            val now = SystemClock.elapsedRealtime()
            if (started == 0L) lastAck = now
            else if (now - started < silence) {
                dropped++
                return true
            } else if (restored == 0L) restored = now
            return false
        }

        private fun stop(deliverLateFeedback: () -> Unit) {
            stopped = SystemClock.elapsedRealtime()
            if (silence != 10_000L) return
            val elapsed = stopped - started
            // The media deadline is seven seconds. Allow for scheduling and the control read before Stop.
            check(elapsed in 6800L..8800L) { "Stop after $elapsed ms, expected the seven-second timeout" }
            SystemClock.sleep(silence - elapsed)
            deliverLateFeedback()
        }

        private fun seen(luma: Int) {
            if (started == 0L && luma in 130..150) {
                var ready = false
                ui { ready = tv.ready }
                if (ready) started = lastAck
            }
            // Only input sent after confirmation returns can produce the darker pictures.
            if (restored > 0 && !pressed) {
                pressed = true
                ui { tv.key("right") }
            } else if (pressed && luma in 45..70) changed++
        }

        private fun open(display: Display) = ui {
            tv = TvPageDisplay(activity, display) {
                val html = """
                    <!doctype html><style>
                    html {background:#909090}
                    div {width:10px;height:10px;background:#00f;animation:move 1s infinite}
                    @keyframes move {from{transform:translateX(0)}to{transform:translateX(100px)}}
                    </style><div></div><script>
                    document.addEventListener('keydown', event => {
                        if (event.key === 'ArrowRight') document.documentElement.style.background = '#303030';
                    });
                    </script>
                """.trimIndent()
                WebResourceResponse("text/html", "UTF-8", html.byteInputStream())
            }
            tv.show()
        }
    }
}
