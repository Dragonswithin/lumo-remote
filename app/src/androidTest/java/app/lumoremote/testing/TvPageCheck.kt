/**
 * Runs an offline page and an emulator-local Cast session on a private virtual display. The
 * emulator supplies an empty app install with local network access. UI calls run on main and
 * bounded waits on the test thread. The steps and stalls options run the rate transition or
 * feedback outages alone. No pairing, external accounts or saved test data.
 */
package app.lumoremote.testing

import android.app.Activity
import android.app.Instrumentation
import android.content.pm.PackageManager
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioManager
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.lumoremote.CustomShortcut
import app.lumoremote.MainActivity
import app.lumoremote.R
import app.lumoremote.ShortcutList
import app.lumoremote.TvPage
import app.lumoremote.TvPageDisplay
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class TvPageCheck : Instrumentation() {
    private var selected: String? = null
    private lateinit var tv: TvPageDisplay
    private lateinit var browser: WebView
    private var output: VirtualDisplay? = null
    private val frame = CountDownLatch(1)
    private val address = "https://fixture.invalid/view"
    private val html =
        """
        <!doctype html><meta name="viewport" content="width=device-width">
        <style>body {background: #118844}</style>
        <button id="first">First</button><button id="second">Second</button><input id="search">
        <script>
        let pressed = [];
        first.focus();
        addEventListener('keydown', event => {
          pressed.push(event.key);
          if (event.key === 'ArrowRight') second.focus();
          if (event.key === 'Enter') search.focus();
        });
        </script>
        """
            .trimIndent()

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        selected = arguments?.getString("check")
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val run = runCatching {
            val launch =
                Intent(targetContext, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val activity = startActivitySync(launch)
            ImageReader.newInstance(1280, 720, PixelFormat.RGBA_8888, 3).use { sink ->
                try {
                    val audio = checkNotNull(activity.getSystemService(AudioManager::class.java))
                    val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                    fun checkNoRecordingGrant() {
                        val granted = activity.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                        check(granted == PackageManager.PERMISSION_DENIED) { "Website test requires no audio grant" }
                    }
                    checkNoRecordingGrant()
                    require(selected == null || selected == "steps" || selected == "stalls") { "Unknown Cast check" }
                    if (selected == null) {
                        exercise(activity, sink, launch)
                        fun receiver(withAudio: Boolean, blockWorklets: Boolean = false) =
                            CastVideoCheck(activity, blockWorklets) { operation -> ui(operation) }.run(withAudio)
                        result.putString("audio", receiver(true))
                        result.putString("restrictedScripts", receiver(true, blockWorklets = true))
                        result.putString("fallback", receiver(false))
                    }
                    if (selected == null || selected == "steps") {
                        result.putString("steps", CastStepCheck(activity) { operation -> ui(operation) }.run())
                    }
                    if (selected == null || selected == "stalls") {
                        result.putString("stalls", CastStallCheck(activity) { operation -> ui(operation) }.run())
                    }
                    check(volume == audio.getStreamVolume(AudioManager.STREAM_MUSIC)) { "Handset volume changed" }
                    checkNoRecordingGrant()
                } finally {
                    ui {
                        if (::tv.isInitialized) tv.dismiss()
                        output?.release()
                        activity.finish()
                    }
                }
            }
        }
        result.putString("result", run.exceptionOrNull()?.stackTraceToString() ?: "PASS")
        finish(if (run.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
    }

    private fun exercise(activity: Activity, sink: ImageReader, launch: Intent) {
        sink.setOnImageAvailableListener(
            { reader ->
                reader.acquireLatestImage()?.use { image ->
                    val plane = image.planes[0]
                    val offset = 360 * plane.rowStride + 640 * plane.pixelStride
                    if (plane.buffer.get(offset + 1).toInt() and 255 in 130..141) frame.countDown()
                }
            },
            Handler(Looper.getMainLooper()),
        )
        ui {
            val manager = checkNotNull(activity.getSystemService(DisplayManager::class.java))
            val flags =
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            val screen =
                checkNotNull(
                    manager.createVirtualDisplay("Fixture", 1280, 720, 160, sink.surface, flags)
                )
            output = screen
            tv = TvPageDisplay(activity, screen.display) { request ->
                val contents = if (request.url.toString() == address) html else ""
                WebResourceResponse("text/html", "UTF-8", contents.byteInputStream())
            }
            tv.show()
            val link = CustomShortcut("site", "Library", address, "cast")
            tv.open(TvPage.from(ShortcutList(emptyList(), listOf(link)), link.id))
            // An emulator image with an old WebView stops here with the app's request to update it.
            tv.problem?.let { error(activity.getString(it)) }
            browser = tv.findViewById<ViewGroup>(android.R.id.content)!!.getChildAt(0) as WebView
            check(tv.pictureOnly && WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO))
            check(WebViewCompat.isAudioMuted(browser))
            check(!browser.settings.allowFileAccess && !browser.settings.allowContentAccess)
            check(browser.settings.mixedContentMode == WebSettings.MIXED_CONTENT_NEVER_ALLOW)
            check(!CookieManager.getInstance().acceptThirdPartyCookies(browser))
        }
        await("first TV page") {
            if (tv.problem != null) error(activity.getString(tv.problem!!))
            tv.ready
        }
        ui { check(browser.display.displayId != activity.window.decorView.display.displayId) }
        expect("typeof window.LumoPageAudio === 'undefined'")
        check(frame.await(5, TimeUnit.SECONDS)) { "The page never reached the display" }
        ui { tv.key("right") }
        expect("document.activeElement.id === 'second'")
        ui { tv.key("ok") }
        expect("document.activeElement.id === 'search'")
        ui {
            tv.keyboard.edit("Test 1")
            tv.keyboard.erase()
            tv.keyboard.edit("Test 2")
        }
        expect("search.value === 'Test 2'")
        ui { tv.key("back") }
        expect("pressed.includes('Escape')")
        activity.startActivity(
            Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        await("switching apps") { !activity.hasWindowFocus() }
        SystemClock.sleep(700)
        targetContext.startActivity(launch)
        await("return to handset") { activity.hasWindowFocus() }
        expect("search.value === 'Test 2' && pressed[0] === 'ArrowRight'")
        ui { browser.evaluateJavascript("location.href='https://other.invalid/'", null) }
        await("blocked navigation") { tv.problem == R.string.cast_other_site }
        expect("location.origin === 'https://fixture.invalid'")
        ui { output?.release() }
        await("display removal") { !tv.isShowing && !tv.ready && tv.keyboard.text.isEmpty() }
    }

    private fun <T> ui(action: () -> T): T {
        var result: Result<T>? = null
        runOnMainSync { result = runCatching(action) }
        return checkNotNull(result).getOrThrow()
    }

    private fun await(step: String, check: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 10000
        while (!ui(check)) {
            if (SystemClock.elapsedRealtime() > end) error("Timed out during $step")
            SystemClock.sleep(50)
        }
    }

    private fun expect(expression: String) {
        val end = SystemClock.elapsedRealtime() + 5000
        do {
            val complete = CountDownLatch(1)
            var matches = false
            ui {
                check(tv.ready && browser.isAttachedToWindow)
                browser.evaluateJavascript(expression) {
                    matches = it == "true"
                    complete.countDown()
                }
            }
            check(complete.await(2, TimeUnit.SECONDS)) { "Unresponsive browser" }
            if (matches) return
            SystemClock.sleep(50)
        } while (SystemClock.elapsedRealtime() < end)
        error("Failed: $expression")
    }
}
