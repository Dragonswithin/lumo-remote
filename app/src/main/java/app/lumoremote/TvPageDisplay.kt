/**
 * Hosts one website in an Android Presentation on the selected external display only. The WebView
 * runs on the UI thread and owns browser requests, cookies and site storage in the app sandbox.
 * It stays muted locally. PageAudio and ArchivePlayback supply the negotiated track. Failed loads,
 * renderer exits and display loss stop audio and report fixed messages on the handset.
 */
package app.lumoremote

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Presentation
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerController
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class TvPageDisplay(
    activity: Activity,
    display: Display,
    private val intercept: (WebResourceRequest) -> WebResourceResponse? = { null },
) :
    Presentation(activity, display, android.R.style.Theme_DeviceDefault_NoActionBar) {

    var ready by mutableStateOf(false)
        private set

    var problem by mutableStateOf<Int?>(null)
        private set

    var pictureOnly by mutableStateOf(true)
        private set

    private var browser: WebView? = null
    private var source: CastAudio.Source? = null
    private var playback: ArchivePlayback? = null
    private val timeout = Runnable { fail(R.string.cast_timeout) }
    private val characters by lazy { KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD) }

    val keyboard =
        RemoteTyping({ ready }) { (text, back), done ->
            val view = browser
            val events =
                if (text.isEmpty()) emptyArray() else characters.getEvents(text.toCharArray())
            if (view == null || events == null) done(TypingFailure(Guidance(R.string.typing_characters)))
            else {
                repeat(back) { press(KeyEvent.KEYCODE_DEL) }
                events.forEach { view.dispatchKeyEvent(it) }
                done(null)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setCancelable(false)
        reset()
    }

    fun reset() {
        release()
        problem = null
        notice(R.string.cast_ready_tv)
    }

    private fun notice(message: Int) {
        setContentView(
            TextView(context).apply {
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(177, 231, 190))
                setBackgroundColor(Color.rgb(16, 20, 19))
                textSize = 28f
                setText(message)
            }
        )
    }

    // TV layouts handle keyboard focus in JavaScript. Only the saved HTTPS page can supply audio.
    // The browser has no file access and never receives credentials from Lumo.
    @SuppressLint("SetJavaScriptEnabled")
    fun open(page: TvPage, audio: CastAudio? = null) {
        if (!isShowing || !display.isValid) return
        release()
        problem = null
        try {
            WebView.setWebContentsDebuggingEnabled(false)
            ServiceWorkerController.getInstance().serviceWorkerWebSettings.apply {
                allowFileAccess = false
                allowContentAccess = false
                blockNetworkLoads = true
            }
            val view = WebView(context)
            browser = view
            if (!PageAudio.mute(view)) return fail(R.string.cast_mute_failed)
            view.settings.apply {
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                javaScriptCanOpenWindowsAutomatically = false
                // Opening a Cast shortcut is the user's playback action. There is no touch
                // surface on the TV where the user could dismiss a site's autoplay overlay.
                mediaPlaybackRequiresUserGesture = false
                setSupportMultipleWindows(true)
                domStorageEnabled = true
                javaScriptEnabled = true
                useWideViewPort = true
                loadWithOverviewMode = true
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
            view.importantForAutofill = WebView.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            view.setBackgroundColor(Color.BLACK)
            view.webChromeClient =
                object : WebChromeClient() {
                    override fun onConsoleMessage(consoleMessage: ConsoleMessage) = true
                }
            view.setDownloadListener { _, _, _, _, _ -> problem = R.string.cast_download }
            if (audio != null) {
                source = PageAudio.attach(view, page, audio) {
                    if (browser === view) pictureOnly = true
                }
                pictureOnly = source == null
                if (page.webOrigin == ArchiveLink.PLAYER) {
                    playback = source?.let { ArchivePlayback(page, it) }
                }
            }
            view.webViewClient = PageClient(page, playback)
            setContentView(view)
            playback?.start(view)
            view.requestFocus()
            view.postDelayed(timeout, 30000L)
            view.loadUrl(page.address)
        } catch (_: RuntimeException) {
            fail(R.string.cast_browser_failed)
        }
    }

    fun key(action: String) {
        if (!ready) return
        tvPageKey(action)?.let { press(it, if (action == "shift-tab") KeyEvent.META_SHIFT_ON else 0) }
    }

    private fun press(code: Int, modifiers: Int = 0) {
        val view = browser ?: return
        val now = SystemClock.uptimeMillis()
        view.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, modifiers))
        view.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0, modifiers))
    }

    private fun release() {
        ready = false
        playback?.close()
        playback = null
        source?.close()
        source = null
        pictureOnly = true
        keyboard.clear()
        val view = browser ?: return
        browser = null
        view.removeCallbacks(timeout)
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
    }

    private fun fail(reason: Int) {
        release()
        problem = reason
        if (isShowing && display.isValid) notice(reason)
    }

    override fun onStop() {
        release()
        super.onStop()
    }

    private inner class PageClient(
        private val page: TvPage,
        private val movie: ArchivePlayback?,
    ) : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (view !== browser) return true
            if (!request.isForMainFrame) return request.url.scheme != "https"
            if (page.allowsNavigation(request.url.toString())) return false
            problem = R.string.cast_other_site
            return true
        }

        // This callback runs on WebView's request threads. Never access Views or Compose state
        // here.
        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest,
        ): WebResourceResponse? {
            val allowed =
                if (request.isForMainFrame) page.allowsNavigation(request.url.toString())
                else request.url.scheme in listOf("https", "data", "blob", "about")
            if (!allowed) return WebResourceResponse("text/plain", "UTF-8", null)
            return intercept(request) ?: movie?.intercept(request)
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (view !== browser) return
            movie?.reset()
            if (!page.allowsNavigation(url)) {
                view.stopLoading()
                fail(R.string.cast_other_site)
                return
            }
            ready = false
            keyboard.clear()
            problem = null
            view.removeCallbacks(timeout)
            view.postDelayed(timeout, 30000L)
        }

        override fun onPageCommitVisible(view: WebView, url: String) {
            if (view !== browser) return
            if (!page.allowsNavigation(url)) return fail(R.string.cast_other_site)
            view.removeCallbacks(timeout)
            view.requestFocus()
            ready = true
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError,
        ) {
            if (view === browser && request.isForMainFrame) fail(R.string.cast_load_failed)
        }

        override fun onReceivedHttpError(
            view: WebView,
            request: WebResourceRequest,
            errorResponse: WebResourceResponse,
        ) {
            if (view === browser && request.isForMainFrame) fail(R.string.cast_load_failed)
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            if (view === browser) fail(R.string.cast_browser_failed)
            return true
        }
    }
}
