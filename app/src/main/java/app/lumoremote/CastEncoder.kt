/**
 * Encodes a private web display or Android's user-approved app projection as low-delay H.264.
 * A media worker drains bounded samples, checks for cancellation and releases surfaces on exit.
 * It follows [CastFlow]: a new bit rate goes to the running encoder, while another picture rate takes a new
 * encoder behind the same display, resizing it only for a negotiated HD step. The control worker probes before an
 * offer. Try one frame of latency, retry without the hint if rejected, then try 720p on startup.
 * A stalled key-frame request gets a fresh surface on the same display. Other failures propagate.
 * No files or network access.
 */
package app.lumoremote

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Bundle
import android.view.Display
import android.view.Surface
import java.nio.ByteBuffer

/** Skip a broken codec entry without losing another encoder that could handle the same cast. */
internal fun castHardwareEncoders(): List<CastHardwareEncoder> =
    MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.mapNotNull { info ->
        try {
            val mime = MediaFormat.MIMETYPE_VIDEO_AVC
            if (!info.isEncoder || !info.isHardwareAccelerated || mime !in info.supportedTypes) return@mapNotNull null
            val capabilities = info.getCapabilitiesForType(mime)
            if (MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface !in capabilities.colorFormats)
                return@mapNotNull null
            CastHardwareEncoder(info.name) { capabilities.isFormatSupported(it.format(it.rate)) }
        } catch (_: RuntimeException) {
            null
        }
    }

internal class CastEncoder private constructor(
    private val flow: CastFlow,
    private val encoderName: String?,
    private val screen: ((Display) -> Unit)?,
    private val create: (CastVideo, Surface) -> VirtualDisplay?,
) {
    constructor(
        flow: CastFlow,
        context: Context,
        screen: (Display) -> Unit,
        encoderName: String?,
    ) : this(flow, encoderName, screen, { video, surface ->
        val manager = checkNotNull(context.getSystemService(DisplayManager::class.java))
        val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        manager.createVirtualDisplay("Lumo Remote", video.width, video.height, video.density, surface, flags)
    })

    constructor(
        flow: CastFlow,
        projection: MediaProjection,
        encoderName: String?,
    ) : this(flow, encoderName, null, { video, surface ->
        // Android scales the selected app to fit the negotiated frame, including after rotation.
        projection.createVirtualDisplay(
            "Lumo Remote", video.width, video.height, video.density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null,
        )
    })

    fun run(
        active: () -> Boolean,
        clock: CastVideoClock,
        refresh: () -> Boolean,
        send: (ByteArray, Boolean, Long) -> Unit,
    ) {
        var output: VirtualDisplay? = null
        var height = 0
        fun open(name: String?) = withCastLatencyHint(active) { hint -> CastCodec(flow, name, hint) }
        try {
            while (active()) {
                // Release the old codec before requesting another. The display outlives both.
                val codec = if (output == null) {
                    startCastEncoder(flow, encoderName, active, ::open)
                } else open(encoderName.takeUnless { flow.video == CastVideo.HD })
                codec.use { encoder ->
                    if (!active()) return
                    val existing = output
                    if (existing == null) {
                        val created = checkNotNull(create(encoder.video, encoder.surface))
                        output = created
                        if (screen != null) {
                            check(created.display.flags and Display.FLAG_PRIVATE != 0)
                            if (active()) screen(created.display)
                        }
                    } else {
                        val video = encoder.video
                        if (height != video.height) {
                            // Reuse the original projection and preserve the page's logical size.
                            existing.surface = null
                            existing.resize(video.width, video.height, video.density)
                        }
                        existing.surface = encoder.surface
                    }
                    height = encoder.video.height
                    encoder.drain(active, clock, refresh, send)
                }
            }
        } finally {
            output?.release()
        }
    }
}

private fun CastVideo.format(rate: Int, frameRate: Int = fps) =
    MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
        setInteger(MediaFormat.KEY_BIT_RATE, rate)
        setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
        setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, frameRate.toFloat())
        setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, CAST_REPEAT_US)
        setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
    }

/** One encoder and its surface for a single picture rate. Release partial allocations on startup failure. */
private class CastCodec(private val flow: CastFlow, encoderName: String?, hint: Boolean) : AutoCloseable {
    val video = flow.video
    private val fps = flow.fps
    private var input: Surface? = null
    val surface get() = checkNotNull(input)
    private var rate = flow.rate
    private val codec =
        if (encoderName == null) MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        else MediaCodec.createByCodecName(encoderName)

    init {
        try {
            val format = video.format(rate, fps)
            if (hint) format.setInteger(MediaFormat.KEY_LATENCY, 1)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            input = codec.createInputSurface()
            codec.start()
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    override fun close() {
        try {
            input?.release()
        } finally {
            codec.release()
        }
    }

    /** Reopening replaces the input surface, forcing a redraw even after still repeats run out. */
    fun drain(
        active: () -> Boolean,
        clock: CastVideoClock,
        refresh: () -> Boolean,
        send: (ByteArray, Boolean, Long) -> Unit,
    ) {
        val info = MediaCodec.BufferInfo()
        var parameters = byteArrayOf()
        val start = System.nanoTime()
        clock.starting(start)
        var nextSync = start + 250_000_000L
        while (active()) {
            val now = System.nanoTime()
            val sync = refresh()
            if (flow.video != video || flow.fps != fps) return
            if (clock.redraw(now)) return
            if (sync && now >= nextSync) {
                set(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)
                nextSync = now + 250_000_000L
            }
            if (flow.rate != rate) {
                rate = flow.rate
                set(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, rate)
            }
            val index = codec.dequeueOutputBuffer(info, 10_000)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = codec.outputFormat
                parameters = format.bytes("csd-0") + format.bytes("csd-1")
            }
            if (index < 0) continue
            val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
            val sample = try {
                check(info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM == 0)
                if (info.size == 0) continue
                require(info.size in 1..1_048_576)
                val buffer = checkNotNull(codec.getOutputBuffer(index))
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                    if (parameters.isEmpty()) parameters = buffer.bytes()
                    continue
                }
                buffer.bytes()
            } finally {
                codec.releaseOutputBuffer(index, false)
            }
            // Cast decodes Annex B access units directly. A late or recovering decoder must be
            // able to start at any IDR, even on phones which publish SPS/PPS only in the format.
            if (active()) send(if (key) parameters + sample else sample, key, info.presentationTimeUs)
        }
    }

    private fun set(name: String, value: Int) = codec.setParameters(Bundle().apply { putInt(name, value) })

    private fun MediaFormat.bytes(key: String) = getByteBuffer(key)?.duplicate()?.bytes() ?: byteArrayOf()

    private fun ByteBuffer.bytes() = ByteArray(remaining()).also { get(it) }
}
