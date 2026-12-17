/**
 * Encodes a private web display or Android's user-approved app projection as low-delay H.264.
 * A media worker drains bounded samples, checks for cancellation and releases surfaces on exit.
 * No files or network access. Display or codec failures end the session without changing sources.
 */
package app.lumoremote

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.os.Bundle
import android.view.Display
import android.view.Surface
import java.nio.ByteBuffer

internal class CastEncoder private constructor(
    private val screen: ((Display) -> Unit)?,
    private val create: (Surface) -> VirtualDisplay,
) {
    constructor(context: Context, screen: (Display) -> Unit) : this(screen, { surface ->
        val manager = checkNotNull(context.getSystemService(DisplayManager::class.java))
        val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        checkNotNull(manager.createVirtualDisplay("Lumo Remote", CAST_WIDTH, CAST_HEIGHT, 160, surface, flags))
    })

    constructor(projection: MediaProjection) : this(null, { surface ->
        // Android scales the selected app to fit the negotiated frame, including after rotation.
        checkNotNull(
            projection.createVirtualDisplay(
                "Lumo Remote", CAST_WIDTH, CAST_HEIGHT, 160,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null,
            )
        )
    })

    fun run(
        active: () -> Boolean,
        refresh: () -> Boolean,
        send: (ByteArray, Boolean, Long) -> Unit,
    ) {
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            codec.configure(format(), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            try {
                codec.start()
                if (!active()) return
                val output = create(surface)
                try {
                    if (screen != null) {
                        check(output.display.flags and Display.FLAG_PRIVATE != 0)
                        if (active()) screen(output.display)
                    }
                    drain(codec, active, refresh, send)
                } finally {
                    output.release()
                }
            } finally {
                surface.release()
            }
        } finally {
            codec.release()
        }
    }

    private fun format() =
        MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, CAST_WIDTH, CAST_HEIGHT).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
            setInteger(MediaFormat.KEY_BIT_RATE, CAST_RATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, CAST_FPS)
            setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, CAST_FPS.toFloat())
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

    private fun drain(
        codec: MediaCodec,
        active: () -> Boolean,
        refresh: () -> Boolean,
        send: (ByteArray, Boolean, Long) -> Unit,
    ) {
        val info = MediaCodec.BufferInfo()
        var parameters = byteArrayOf()
        var started = false
        var nextSync = 0L
        while (active()) {
            val now = System.nanoTime()
            if (refresh() && now >= nextSync) {
                codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
                nextSync = now + 250_000_000L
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
                if (!started && !key) continue
                buffer.bytes()
            } finally {
                codec.releaseOutputBuffer(index, false)
            }
            // Cast decodes Annex B access units directly. A late or recovering decoder must be
            // able to start at any IDR, even on phones which publish SPS/PPS only in the format.
            if (active()) send(if (key) parameters + sample else sample, key, info.presentationTimeUs)
            started = true
        }
    }

    private fun MediaFormat.bytes(key: String) = getByteBuffer(key)?.duplicate()?.bytes() ?: byteArrayOf()

    private fun ByteBuffer.bytes() = ByteArray(remaining()).also { get(it) }
}
