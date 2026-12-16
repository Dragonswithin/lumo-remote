/**
 * Mutes only the cast WebView before navigation. On the UI thread, a single saved HTTPS origin
 * can supply stereo PCM for its own Cast session. No replies, commands, recording or storage.
 * Missing audio support leaves a silent picture. A WebView that cannot be muted must not load.
 */
package app.lumoremote

import android.webkit.WebView
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

internal object PageAudio {
    fun mute(view: WebView): Boolean {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) return false
        WebViewCompat.setAudioMuted(view, true)
        return WebViewCompat.isAudioMuted(view)
    }

    fun attach(view: WebView, page: TvPage, track: CastAudio, failed: () -> Unit): CastAudio.Source? {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        ) return null

        val source = track.begin()
        val origins = setOf(page.webOrigin)
        val main = view.context.mainExecutor
        try {
            WebViewCompat.addWebMessageListener(view, "LumoPageAudio", origins) { sender, message, origin, top, _ ->
                if (sender === view && top && source.active() && page.allowsNavigation(origin.toString()) &&
                    message.type == WebMessageCompat.TYPE_ARRAY_BUFFER && message.ports.isNullOrEmpty()
                ) {
                    source.submit(message.arrayBuffer)
                }
            }
            WebViewCompat.addDocumentStartJavaScript(view, PAGE_AUDIO_SCRIPT, origins)
            RemoteWorker.CAST_AUDIO.executor.execute {
                try {
                    PageAudioEncoder(source).run()
                } catch (_: Exception) {
                    if (source.close()) main.execute(failed)
                }
            }
            return source
        } catch (_: RuntimeException) {
            source.close()
            return null
        }
    }
}
