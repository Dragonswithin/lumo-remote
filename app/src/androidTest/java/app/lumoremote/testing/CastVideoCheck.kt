/**
 * Verifies Android's real page renderer and H.264 encoder with and without a Cast audio track.
 * The instrumentation worker decodes both streams in memory. Only UI operations touch the main
 * thread. No device control or storage. A missed key, unmuted page or missing stream fails it.
 */
package app.lumoremote.testing

import android.app.Activity
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.view.Display
import android.view.ViewGroup
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.lumoremote.CAST_HEIGHT
import app.lumoremote.CAST_WIDTH
import app.lumoremote.CustomShortcut
import app.lumoremote.ShortcutList
import app.lumoremote.TvPage
import app.lumoremote.TvPageDisplay

internal class CastVideoCheck(
    private val activity: Activity,
    private val blockWorklets: Boolean,
    private val ui: (() -> Unit) -> Unit,
) {
    private lateinit var tv: TvPageDisplay
    private var pressed = false
    private var changed = false
    private var samples = 0
    private var decoded = 0
    private var keys = 0

    fun run(withAudio: Boolean): String {
        // Verify the bytes independently of the emulator host's graphics passthrough.
        val software = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.first {
            !it.isEncoder && it.isSoftwareOnly && MediaFormat.MIMETYPE_VIDEO_AVC in it.supportedTypes
        }
        val decoder = MediaCodec.createByCodecName(software.name)
        val audio = if (withAudio) CastAudioCheck() else null
        try {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, CAST_WIDTH, CAST_HEIGHT)
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            decoder.configure(format, null, null, 0)
            decoder.start()
            audio?.start()
            CastReceiverCheck(activity.applicationContext, audio).run(
                ::open,
                { track ->
                    ui {
                        check((track != null) == withAudio)
                        val link = CustomShortcut("site", "Example", "https://fixture.invalid/page", "cast")
                        tv.open(TvPage.from(ShortcutList(emptyList(), listOf(link)), link.id), track)
                        checkMuted(withAudio)
                    }
                },
            ) { bytes, key, pts ->
                samples++
                if (key) keys++
                if (samples == 1) check(key && keys == 1)
                val input = decoder.dequeueInputBuffer(100000)
                check(input >= 0) { "Decoder could not accept video" }
                checkNotNull(decoder.getInputBuffer(input)).put(bytes)
                decoder.queueInputBuffer(input, 0, bytes.size, pts, 0)
                receive(decoder)
                if (changed) ui { checkMuted(withAudio) }
                changed
            }
            check(changed) { "No remote-controlled video after $samples samples, $keys keys and $decoded images" }
            return audio?.verify() ?: "Video only"
        } finally {
            ui { if (::tv.isInitialized) tv.dismiss() }
            audio?.close()
            decoder.release()
        }
    }

    private fun checkMuted(withAudio: Boolean) {
        val view = tv.findViewById<ViewGroup>(android.R.id.content)!!.getChildAt(0) as WebView
        check(WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO))
        check(WebViewCompat.isAudioMuted(view)) { "Page could play through the phone" }
        check(tv.pictureOnly != withAudio) { "Unexpected Cast track state" }
    }

    private fun open(display: Display) {
        ui {
            check(display.displayId != activity.window.decorView.display.displayId)
            check(display.flags and Display.FLAG_PRIVATE != 0)
            tv = TvPageDisplay(activity, display) { request ->
                when (request.url.path) {
                    "/tone.wav" -> return@TvPageDisplay CastAudioCheck.wave(1000)
                    "/quiet.wav" -> return@TvPageDisplay CastAudioCheck.wave(1400)
                    "/embedded" -> return@TvPageDisplay CastAudioCheck.embeddedPlayer()
                }
                val html = """
                    <!doctype html><style>
                    html {background:#f0f0f0}
                    div {width:10px;height:10px;background:#00f}
                    @keyframes move {from{transform:translateX(0)}to{transform:translateX(100px)}}
                    </style><div></div>
                    <script>
                    document.addEventListener('keydown', e => {
                        if (e?.key === 'ArrowRight' && window.finished && window.frameFinished) {
                            document.documentElement.style.background='#303030';
                            document.querySelector("div").style.animation="move 1s infinite";
                        }
                    });
                    ${CastAudioCheck.SCRIPT}
                    </script>
                """.trimIndent()
                WebResourceResponse("text/html", "UTF-8", html.byteInputStream()).apply {
                    if (blockWorklets) {
                        responseHeaders = mapOf("Content-Security-Policy" to "script-src 'unsafe-inline'")
                    }
                }
            }
            tv.show()
        }
    }

    private fun receive(decoder: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        while (true) {
            val index = decoder.dequeueOutputBuffer(info, 10000)
            if (index < 0) return
            try {
                checkNotNull(decoder.getOutputImage(index)).use { image ->
                    decoded++
                    val plane = image.planes[0]
                    val offset = image.height / 2 * plane.rowStride + image.width / 2 * plane.pixelStride
                    val luma = plane.buffer.get(offset).toInt() and 255
                    if (!pressed && luma > 200) ui {
                        if (tv.ready) {
                            // Wait longer than the lost-feedback timeout without changing a pixel.
                            activity.window.decorView.postDelayed({ if (tv.isShowing) tv.key("right") }, 9500L)
                            pressed = true
                        }
                    }
                    if (pressed && luma in 40..70) changed = true
                }
            } finally {
                decoder.releaseOutputBuffer(index, false)
            }
        }
    }
}
