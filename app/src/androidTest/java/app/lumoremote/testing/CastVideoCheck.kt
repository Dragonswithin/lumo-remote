/**
 * Verifies Android's real page renderer and H.264 encoder with and without a Cast audio track.
 * The instrumentation worker decodes both streams in memory. Only UI operations touch the main
 * thread. Shares the H.264 decoder and handset mute checks with the video rate and stall tests. No device
 * control or storage. A missed key, unmuted page or missing stream fails it.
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
import app.lumoremote.CastVideo
import app.lumoremote.CustomShortcut
import app.lumoremote.ShortcutList
import app.lumoremote.TvPage
import app.lumoremote.TvPageDisplay

/** Verify the bytes independently of the emulator host's graphics passthrough. */
internal fun CastVideo.softwareDecoder(): MediaCodec {
    val software = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.first {
        !it.isEncoder && it.isSoftwareOnly && MediaFormat.MIMETYPE_VIDEO_AVC in it.supportedTypes
    }
    val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height)
    format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
    val decoder = MediaCodec.createByCodecName(software.name)
    try {
        decoder.configure(format, null, null, 0)
        decoder.start()
        return decoder
    } catch (error: RuntimeException) {
        decoder.release()
        throw error
    }
}

/** Pair each center sample with its own decoded timestamp, even when output lags the latest input. */
internal fun CastVideo.decode(
    decoder: MediaCodec,
    bytes: ByteArray,
    pts: Long,
    waitUs: Long = 0,
    inspect: (luma: Int, ptsUs: Long) -> Unit,
) {
    val input = decoder.dequeueInputBuffer(100_000)
    check(input >= 0) { "Decoder could not accept video" }
    checkNotNull(decoder.getInputBuffer(input)).put(bytes)
    decoder.queueInputBuffer(input, 0, bytes.size, pts, 0)
    val info = MediaCodec.BufferInfo()
    while (true) {
        val index = decoder.dequeueOutputBuffer(info, waitUs)
        if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
        if (index < 0) return
        try {
            checkNotNull(decoder.getOutputImage(index)).use { image ->
                val crop = image.cropRect
                check(crop.width() == width && crop.height() == height) {
                    "Expected ${width}x$height throughout, received $crop"
                }
                val plane = image.planes[0]
                val offset = crop.centerY() * plane.rowStride + crop.centerX() * plane.pixelStride
                inspect(plane.buffer.get(offset).toInt() and 255, info.presentationTimeUs)
            }
        } finally {
            decoder.releaseOutputBuffer(index, false)
        }
    }
}

internal fun TvPageDisplay.checkMuted(withAudio: Boolean) {
    val view = findViewById<ViewGroup>(android.R.id.content)!!.getChildAt(0) as WebView
    check(WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO))
    check(WebViewCompat.isAudioMuted(view)) { "Page could play through the phone" }
    check(pictureOnly != withAudio) { "Unexpected Cast track state" }
}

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
        val decoder = CastVideo.HD.softwareDecoder()
        val audio = if (withAudio) CastAudioCheck() else null
        try {
            audio?.start()
            CastReceiverCheck(activity.applicationContext, audio).run(
                ::open,
                { track ->
                    ui {
                        check((track != null) == withAudio)
                        val link = CustomShortcut("site", "Example", "https://fixture.invalid/page", "cast")
                        tv.open(TvPage.from(ShortcutList(emptyList(), listOf(link)), link.id), track)
                        tv.checkMuted(withAudio)
                    }
                },
            ) { bytes, key, pts ->
                samples++
                if (key) keys++
                if (samples == 1) check(key && keys == 1)
                CastVideo.HD.decode(decoder, bytes, pts, 10_000) { luma, _ -> seen(luma) }
                if (changed) ui { tv.checkMuted(withAudio) }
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

    private fun seen(luma: Int) {
        decoded++
        if (!pressed && luma > 200) ui {
            if (tv.ready) {
                // Wait longer than the lost-feedback timeout without changing a pixel.
                activity.window.decorView.postDelayed({ if (tv.isShowing) tv.key("right") }, 9500L)
                pressed = true
            }
        }
        if (pressed && luma in 40..70) changed = true
    }
}
